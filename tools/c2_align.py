"""Offline Chengyin / ATK-C alignment, Python 3.10+, standard library only."""
import argparse
import bisect
import csv
import datetime as dt
import json
import hashlib
import math
from pathlib import Path
import re
import statistics
import subprocess
import time


def number(value):
    n = float(str(value).strip().replace(",", "."))
    if not math.isfinite(n):
        raise ValueError("non-finite number")
    return n


def calibrate(args):
    # No root, no playback or clock writes. Each read includes both ADB trips.
    readings = []
    for _ in range(9):
        before = time.time_ns() / 1e6
        start = time.perf_counter_ns()
        result = subprocess.check_output(["adb", "-s", args.serial, "shell", "date", "+%s%3N"],
                                         timeout=5, text=True).strip()
        rtt = (time.perf_counter_ns() - start) / 1e6
        if not re.fullmatch(r"[0-9]{13}", result):
            raise ValueError("设备 date 未提供毫秒时间，请改用 --offset-ms")
        if abs(time.time_ns() / 1e6 - before - rtt) > 10:
            raise ValueError("校时时电脑时钟跳变，请重试")
        readings.append((rtt, before + rtt / 2 - int(result), int(result)))
    best = sorted(readings)[:3]
    estimate = statistics.median(x[1] for x in best)
    data = dict(phone_ms=next(t for _, off, t in best if off == estimate), pc_minus_phone_ms=estimate,
                min_rtt_ms=best[0][0], spread_ms=max(x[1] for x in best)-min(x[1] for x in best),
                samples=readings)
    with args.output.open("x", encoding="utf8") as f:
        json.dump(data, f, indent=2)
    print(f"电脑减手机 {estimate:+.3f} ms，最短 RTT {best[0][0]:.2f} ms，三次估计极差 {data['spread_ms']:.2f} ms")


def offset_model(args):
    if args.offset_ms is not None:
        print("警告：手动偏移未经校时，包含偏移为零的情况。")
        return lambda timestamp: args.offset_ms
    points = []
    for file in args.clock:
        row = json.loads(file.read_text(encoding="utf8"))
        points.append((number(row["phone_ms"]), number(row["pc_minus_phone_ms"])))
        if row["min_rtt_ms"] > 40 or row["spread_ms"] > 10:
            print("警告：校时延迟或离散程度偏大，请复核。")
    if len(points) == 1:
        return lambda timestamp: points[0][1]
    if len(points) != 2:
        raise ValueError("提供一份或两份校时 JSON")
    (t0, a), (t1, b) = sorted(points)
    if t1 <= t0 or abs(b - a) > max(50, (t1-t0) * .001):
        raise ValueError("两个校时点不一致，检查时钟跳变或分段处理")
    return lambda t: a + (b - a) * min(1, max(0, (t-t0)/(t1-t0)))


def stamp(value):
    return dt.datetime.fromisoformat(value.strip().replace("/", "-").replace("Z", "+00:00")).timestamp()*1000


def readings(args):
    # Indexes are 1-based to match spreadsheet column numbers. Never guess units.
    origin = stamp(args.start) if args.start else None
    with args.c2.open("r", encoding=args.encoding, newline="") as f:
        for _ in range(args.skip):
            next(f)
        delim = {"tab":"\t", "comma":",", "semicolon":";"}[args.delimiter]
        reader = csv.reader(f, delimiter=delim)
        indexes = [args.time_col-1, args.voltage_col-1, args.current_col-1]
        if min(indexes) < 0 or len(set(indexes)) != 3:
            raise ValueError("列号必须为三个不同的正整数")
        last = None
        day = 0
        previous = None
        for line, row in enumerate(reader, args.skip+1):
            if not any(v.strip() for v in row):
                continue
            try:
                when, volts, amps = (row[i].strip() for i in indexes)
                if args.unit == "iso":
                    t = stamp(when)
                elif args.unit in ("unix_s", "unix_ms"):
                    t = number(when) * (1000 if args.unit == "unix_s" else 1)
                else:
                    if origin is None:
                        raise ValueError("相对时间必须指定 --start 表示上位机零点")
                    if args.unit == "hms":
                        h, m, s = when.split(":")
                        hours, minutes, seconds = int(h), int(m), number(s)
                        if hours < 0 or not 0 <= minutes < 60 or not 0 <= seconds < 60:
                            raise ValueError("时分秒超出范围")
                        value = hours*3600 + minutes*60 + seconds
                        if previous is not None and 23*3600 <= previous < 86400 and value < 3600:
                            day += 1
                            print(f"跨日：第 {line} 行进入下一天")
                        previous = value
                        t = origin + (day * 86400 + value)*1000
                    else:
                        t = origin + number(when)*{"s":1000, "ms":1, "us":.001}[args.unit]
                v = number(volts) / (1000 if args.mv else 1)
                i = number(amps) / (1000 if args.ma else 1)
                if not math.isfinite(t) or (last is not None and t < last):
                    raise ValueError("时间倒序或无效，检查跨日、列号及设备重启")
            except (ValueError, IndexError, OverflowError) as e:
                raise ValueError(f"C2 数据第 {line} 行无法解析，{e}") from e
            last = t
            yield t, v, i


def safe(value):
    if value.lstrip().startswith(("=", "+", "-", "@")):
        try:
            number(value)
        except ValueError:
            return "'" + value
    return value


def digest(path):
    result = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            result.update(block)
    return result.hexdigest()


def merge(args):
    manifest = args.output.with_suffix(args.output.suffix + ".json")
    if manifest.exists():
        raise ValueError("清单已存在")
    simulated = args.simulated or any("SIMULATED" in p.name.upper() for p in (args.phone, args.c2))
    adjust = offset_model(args)
    if args.skip < 0 or not (0 < args.tolerance_ms <= args.window_ms <= 5000):
        raise ValueError("请设置 0 < 匹配容差 ≤ 统计半窗 ≤ 5000 ms，跳过行数不得为负")
    with args.phone.open(encoding="utf-8-sig", newline="") as f:
        reader = csv.DictReader(f)
        columns = reader.fieldnames or []
        if not {"epoch_ms","event","elapsed_us","wall_shift_ms","seq"} <= set(columns):
            raise ValueError("请选择澄音导出的原始诊断 CSV")
        if len(columns) != len(set(columns)) or any(safe(c) != c for c in columns):
            raise ValueError("重复或无效的列名")
        rows = []
        for row in reader:
            if len(rows) >= 18000 or None in row or None in row.values():
                raise ValueError("手机 CSV 列数或容量异常")
            rows.append(row)
    if not rows or len(rows) > 18000:
        raise ValueError("手机记录为空或超过单次录制容量")
    rows.sort(key=lambda row: number(row["elapsed_us"]))
    if max(abs(number(r["wall_shift_ms"])) for r in rows) > 50:
        print("警告：手机墙钟与单调时间相差超过 50 ms，请核对校时点并分段分析。")
    start = number(rows[0]["epoch_ms"]) - number(rows[0]["elapsed_us"]) // 1000
    times = [start + number(r["elapsed_us"]) / 1000 for r in rows]
    times = [t + adjust(t) for t in times]
    if any(b < a for a,b in zip(times,times[1:])):
        raise ValueError("校准后时间倒序")
    # Stream C2 rows. Memory usage depends on phone rows, not the C2 recording length.
    near = [None]*len(rows)
    stats = [[0, math.inf, -math.inf, -math.inf] for _ in rows]
    first = last = None
    for t, v, i in readings(args):
        if first is None:
            first = t
        last = t
        lo = bisect.bisect_left(times, t - args.window_ms)
        hi = bisect.bisect_right(times, t + args.window_ms)
        for k in range(lo, hi):
            delta = t - times[k]
            if abs(delta) <= args.tolerance_ms and (near[k] is None or abs(delta) < abs(near[k][0])):
                near[k] = (delta, v, i)
            group = stats[k]
            group[0] += 1
            group[1] = min(group[1], v)
            group[2] = max(group[2], v)
            group[3] = max(group[3], i)
    if first is None or not any(near):
        raise ValueError("没有时间匹配。检查上位机起点、时区、单位及校准偏移，未写入输出。")
    coverage = sum(p is not None for p in near) / len(rows)
    if coverage < .95:
        print(f"警告：匹配覆盖率 {coverage:.2%}，缺失 {1-coverage:.2%}，请核对采集区间")
    if simulated:
        print("SIMULATED · 模拟数据，禁止作为硬件证据")
    with args.output.open("x",encoding="utf-8-sig",newline="") as f:
        writer = csv.writer(f)
        writer.writerow(columns+["pc_epoch_ms","match","c2_delta_ms","v_V","i_A","p_calc_W",
                                 "window_half_ms","samples","min_V","max_V","max_A","edge_window","simulation_marker"])
        for row, t, point, group in zip(rows, times, near, stats):
            matched = ["MISSING","","","",""]
            if point is not None:
                delta,v,i = point
                matched = ["NEAREST",round(delta,3),v,i,round(v*i,8)]
            edge = t - args.window_ms < first or t + args.window_ms > last
            writer.writerow([safe(row[k]) for k in columns]+[round(t,3)]+matched+[args.window_ms]+
                            (group if group[0] else [0,"","",""])+[edge, "SIMULATED" if simulated else ""])
    metadata = dict(tool="c2_align", version=2, simulated=simulated, coverage=coverage,
                    generated_utc=dt.datetime.now(dt.timezone.utc).isoformat(),
                    inputs_sha256=[digest(p) for p in (args.phone, args.c2, *(args.clock or []))],
                    output_sha256=digest(args.output), clock_count=len(args.clock or []),
                    parameters={k:v for k,v in vars(args).items() if k not in ("phone","c2","clock","output")})
    with manifest.open("x", encoding="utf8") as f:
        json.dump(metadata, f, indent=2)
    print(f"已匹配 {sum(p is not None for p in near)}/{len(rows)} 行；未匹配不插值。")
    print("电压和事件的时间相关性不能单独证明故障原因。")


def main():
    app = argparse.ArgumentParser(description="澄音 × C2 Pro 电气数据对时")
    sub = app.add_subparsers(dest="action", required=True)
    c = sub.add_parser("clock", help="只读 ADB 校时")
    c.add_argument("serial")
    c.add_argument("output",type=Path)
    m = sub.add_parser("merge", help="手机 CSV + C2 CSV/TSV")
    for key in ("phone","c2","output"):
        m.add_argument(key,type=Path)
    calibration = m.add_mutually_exclusive_group(required=True)
    calibration.add_argument("--clock",type=Path,action="append")
    calibration.add_argument("--offset-ms",type=number)
    m.add_argument("--unit",choices=["iso","unix_s","unix_ms","s","ms","us","hms"],required=True)
    m.add_argument("--start",help="C2 相对零点，ISO 日期时间带时区")
    m.add_argument("--delimiter",choices=["comma","tab","semicolon"],default="comma")
    m.add_argument("--encoding",default="utf-8-sig")
    m.add_argument("--skip",type=int,default=1)
    for index,column in enumerate(("time","voltage","current"),1):
        m.add_argument("--"+column+"-col",type=int,default=index)
    m.add_argument("--simulated",action="store_true",help="显式标注模拟输入")
    m.add_argument("--mv",action="store_true")
    m.add_argument("--ma",action="store_true")
    m.add_argument("--tolerance-ms",type=number,default=10)
    m.add_argument("--window-ms",type=number,default=250)
    args = app.parse_args()
    try:
        if args.action == "clock":
            calibrate(args)
        else:
            merge(args)
    except (OSError, ValueError, KeyError, csv.Error, subprocess.SubprocessError, StopIteration) as exc:
        app.error(str(exc) or "未找到数据行")


if __name__ == "__main__":
    main()
