#!/usr/bin/env python3
"""Read one stopped Chengyin AudioTrace CSV locally. Never infer physical output or auto-play."""
import argparse
from collections import Counter
import csv
import json
import math
import re
import sys

COLUMNS = (
    "seq epoch_ms elapsed_us wall_observed_ms wall_shift_ms event segment_ms value source_hz source_bits "
    "channels wire_hz wire_bits transport dsp position_ms accepted_bytes played_frames buffer_ms "
    "feedback_active locked stale feedback_hz feedback_age_ms underruns lost_frames feedback_errors "
    "timeouts clips read_window_us decoder_peak_us ready_blocks write_peak_us accept_gap_peak_us "
    "zero_writes close_backlog overwritten source_sha versionCode schema_version write_count "
    "write_p50_us write_p95_us"
).split()
EVENTS = set((
    "START STOP SYNC POP INTERRUPTION USB_SELECT USB_STOP USB_INTERRUPT DETACH SEEK PAUSE RESUME "
    "FOCUS_LOSS FOCUS_DENIED FOCUS_GAIN SEGMENT OPEN FIRST_WRITE SAMPLE WRITE_GAP WRITE_BLOCKED "
    "STARVED REFILLED XRUN FEEDBACK_ERROR UNLOCK CLIP SLOW_READ DRAIN GAPLESS SWITCH HANDOFF_WRITE "
    "PREFETCH_MISS CONTROL_BUSY ERROR SYSTEM_PLAY SYSTEM_IDLE SYSTEM_BUFFERING SYSTEM_ERROR "
    "FLAC_ERROR FLAC_SEEK_FAILED FLAC_UNKNOWN_LENGTH DEVICE_LOST FLAC_WINDOW FLAC_PREFIX FLAC_UNVERIFIED_EOF"
).split())
FAULTS = set(("POP INTERRUPTION USB_INTERRUPT STARVED XRUN FEEDBACK_ERROR UNLOCK CLIP ERROR SYSTEM_ERROR "
              "FOCUS_DENIED WRITE_BLOCKED WRITE_GAP SLOW_READ PREFETCH_MISS CONTROL_BUSY "
              "FLAC_ERROR FLAC_SEEK_FAILED DEVICE_LOST FLAC_UNVERIFIED_EOF").split())
PEAKS = "underruns lost_frames feedback_errors timeouts clips write_peak_us accept_gap_peak_us close_backlog".split()
REQUIRED = "seq epoch_ms elapsed_us wall_observed_ms wall_shift_ms event overwritten source_sha versionCode schema_version".split()
FORMATS = "source_hz source_bits channels wire_hz wire_bits transport dsp".split()
MAX_ROWS = 18000


def number(field, value):
    if value == "":
        return None
    if field == "feedback_hz":
        v = float(value)
        if not math.isfinite(v):
            raise ValueError
        return v
    if not re.fullmatch(r"-?[0-9]{1,20}", value):
        raise ValueError
    return int(value)


def rows(stream):
    reader = csv.reader(stream, strict=True)
    if next(reader, None) != COLUMNS:
        raise ValueError("表头与 AudioTrace v1 不符，勿使用合并、改列或手工编辑的日志")
    for n, fields in enumerate(reader, 2):
        if n > MAX_ROWS + 1 or len(fields) != len(COLUMNS):
            raise ValueError(f"第 {n} 行超出容量或缺列")
        row = dict(zip(COLUMNS, fields))
        try:
            if (not all(row[k] for k in REQUIRED) or row["schema_version"] != "1"
                    or not re.fullmatch(r"[0-9a-f]{40}|unknown", row["source_sha"])
                    or row["event"] not in EVENTS or row["transport"] not in ("", "PCM", "DOP", "NATIVE")):
                raise ValueError
            for key, value in row.items():
                if key in ("source_sha", "event", "transport"):
                    row[key] = value or None
                elif key in ("dsp", "feedback_active", "locked", "stale"):
                    row[key] = {"": None, "true": True, "false": False}[value]
                else:
                    row[key] = number(key, value)
                    if row[key] is not None and row[key] < 0 and key not in ("wall_shift_ms", "value"):
                        raise ValueError
        except (KeyError, ValueError):
            raise ValueError(f"第 {n} 行格式、事件或版本不支持") from None
        yield row


def analyze(stream, expected=None):
    identity, last, sample, pending = None, None, None, None
    events, ids, faults = Counter(), set(), Counter()
    rates, formats, detaches, system_errors = [], [], [], []
    peaks = dict.fromkeys(PEAKS)
    samples = 0
    for row in rows(stream):
        seq, t, event = row["seq"], row["elapsed_us"], row["event"]
        meta = (row["source_sha"], row["versionCode"], row["overwritten"])
        if identity is None:
            identity = meta
        if identity != meta or (expected and meta[0] != expected):
            raise ValueError("构建标识、覆盖计数或指定源码 SHA 不一致")
        # The ring assigns seq concurrently. Export is ordered by elapsed time, not seq.
        if seq in ids or (last is not None and t < last):
            raise ValueError("重复记录或单调时间倒退")
        if last is None:
            first_event = event
        last, last_event = t, event
        ids.add(seq)
        events[event] += 1
        if event in FAULTS:
            faults[event] += 1
        if event == "SYSTEM_ERROR":
            system_errors.append({"at_us": t, "code": row["value"]})
        if event == "OPEN":
            rates.append(row["value"])
        if pending and event in ("OPEN", "FIRST_WRITE", "RESUME", "SYSTEM_PLAY"):
            pending["next_activity"] = {"event": event, "after_us": t - pending["at_us"]}
            pending = None
        if event == "DETACH":
            pending = {"at_us": t, "last_sample_ms": sample[1] if sample else None,
                       "sample_age_us": t - sample[0] if sample else None, "next_activity": None}
            detaches.append(pending)
        if event in ("DETACH", "SEGMENT", "OPEN", "SEEK", "USB_STOP", "SWITCH", "GAPLESS", "SYSTEM_PLAY"):
            sample = None
        if row["position_ms"] is not None:
            sample = (t, row["position_ms"])
            samples += 1
        if row["wire_hz"] is not None:
            fmt = {k: row[k] for k in FORMATS}
            if not formats or any(formats[-1][k] != fmt[k] for k in FORMATS):
                formats.append({"at_us": t, **fmt})
        for key in PEAKS:
            if row[key] is not None:
                peaks[key] = max(row[key], peaks[key] or 0)
    if identity is None:
        raise ValueError("没有记录")
    sha, version, lost = identity
    if ids != set(range(lost, lost + len(ids))) or (lost and len(ids) != MAX_ROWS):
        raise ValueError("序号缺口、截断或覆盖计数错误")
    if events["STOP"] != 1 or events["START"] != (0 if lost else 1) or (not lost and first_event != "START"):
        raise ValueError("记录未停止、缺少起点或混入多份日志")
    # These counters usually repeat across samples. Do not sum them or impute absent values.
    incomplete = bool(lost or last_event != "STOP" or sha == "unknown")
    risks = bool(faults or any(peaks[k] for k in PEAKS[:5]))
    missing = [key for key in PEAKS[:5] if peaks[key] is None]
    status = ("REVIEW" if risks or detaches else "INSUFFICIENT" if incomplete or missing or not samples
              else "NO_ALERT_IN_SAMPLES")
    return {"schema": 1, "source_sha": sha, "version_code": version, "rows": len(ids),
            "overwritten": lost, "partial": incomplete, "last_elapsed_us": last, "samples": samples,
            "status": status, "events": dict(events), "alerts": dict(faults), "system_errors": system_errors,
            "open_rates_hz": rates, "format_changes": formats, "max_observed": peaks, "detaches": detaches,
            "resume_position_ms": None, "autoplay": None, "speaker_fallback": None, "physical_output": "NOT RUN"}


def render(r):
    def show(x):
        return "未知" if x is None else str(x)

    yield f"AudioTrace · 版本 {r['version_code']} / {r['source_sha']} · {r['status']}"
    yield f"事件 {r['rows']} 条，位置采样 {r['samples']} 条，已覆盖 {r['overwritten']} 条；证据不完整：{r['partial']}"
    yield "开流记录 (Hz)： " + (" → ".join(map(show, r["open_rates_hz"])) or "无")
    for f in r["format_changes"]:
        yield (f"  {f['at_us']/1000:g} ms · {show(f['transport'])} "
               f"源 {show(f['source_hz'])} Hz/{show(f['source_bits'])} bit → "
               f"输出 {show(f['wire_hz'])} Hz/{show(f['wire_bits'])} bit · DSP {show(f['dsp'])}")
    labels = ("欠载", "丢帧", "反馈错误", "超时", "削波", "写入 µs", "接收间隔 µs", "关闭积压")
    yield "观测峰值（非总和）： " + "，".join(
        f"{name}={show(r['max_observed'][k])}" for name, k in zip(labels, PEAKS))
    yield "需留意事件： " + (str(r["alerts"]) if r["alerts"] else "未记录")
    for error in r["system_errors"]:
        yield f"系统错误 {show(error['code'])} @ {error['at_us']/1000:g} ms"
    for d in r["detaches"]:
        activity = d["next_activity"]
        after = f"{activity['event']} (+{activity['after_us']/1000:g} ms)" if activity else "日志内未观察到"
        yield (f"断开 @ {d['at_us']/1000:g} ms，之前最近采样位置 {show(d['last_sample_ms'])} ms，"
               f"间隔 {show(d['sample_age_us'])} µs，后续活动：{after}")
    yield "仅汇总日志。恢复位置、是否自动播放或转扬声器、DAC 锁定、物理无损和爆音需要独立证据。"


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("trace")
    p.add_argument("--expect-sha", metavar="SHA")
    p.add_argument("--json", action="store_true")
    args = p.parse_args()
    if args.expect_sha and not re.fullmatch("[0-9a-f]{40}", args.expect_sha):
        p.error("需要 40 位源码 SHA")
    try:
        with open(args.trace, encoding="utf-8-sig", newline="") as stream:
            report = analyze(stream, args.expect_sha)
    except (csv.Error, UnicodeError, OSError):
        sys.exit("读取 CSV 失败，检查路径和 UTF-8 格式")
    except ValueError as err:
        sys.exit(str(err))
    print(json.dumps(report, ensure_ascii=False, indent=2) if args.json else "\n".join(render(report)))


if __name__ == "__main__":
    main()
