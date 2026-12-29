"""SIMULATED offline regression. Never connects to adb or USB."""
import csv
import datetime as dt
import json
from pathlib import Path
import subprocess
import sys
import tempfile

tool = Path(__file__).with_name("c2_align.py")
samples = tool.parent.parent / "docs" / "companion"


def run(*args):
    return subprocess.check_output([sys.executable, "-X", "utf8", tool, "merge", *args], encoding="utf8")


with tempfile.TemporaryDirectory() as folder:
    root = Path(folder)
    out = root / "SIMULATED-out.csv"
    run(samples/"SIMULATED-phone.csv", samples/"SIMULATED-c2.csv", out, "--unit", "unix_ms",
        "--offset-ms", "25", "--window-ms", "20")
    with out.open(encoding="utf-8-sig") as f:
        rows = list(csv.DictReader(f))
    assert sum(r["match"]=="NEAREST" for r in rows) == 7
    assert next(r for r in rows if r["event"] == "POP")["match"] == "MISSING"
    assert all(r["simulation_marker"]=="SIMULATED" for r in rows)
    assert json.loads(out.with_suffix(".csv.json").read_text())["coverage"] == .875
    date = "2026-01-01T00:00:00+00:00"
    base = int(dt.datetime.fromisoformat(date).timestamp()*1000) + 86399000
    phone, c2 = root/"SIMULATED-phone.csv", root/"SIMULATED-c2.csv"
    phone.write_text("seq,epoch_ms,elapsed_us,wall_shift_ms,event,segment_ms\n" +
                     f"0,{base},0,0,=unsafe,\n1,{base+1000},1000000,0,SYNC,\n")
    c2.write_text("time,V,A\n23:59:59,5,0\n00:00:00,4.9,0\n")
    opts = ["--unit","hms","--start",date]
    log = run(phone,c2,root/"zero.csv",*opts,"--offset-ms","0")
    assert "未校时" in log or "未经校时" in log
    assert "2/2" in log and "'=unsafe" in (root/"zero.csv").read_text(encoding="utf-8-sig")
    for i in range(2):
        (root/f"{i}.json").write_text(json.dumps(dict(phone_ms=base+i*1000,
            pc_minus_phone_ms=i, min_rtt_ms=2, spread_ms=0)))
    log = run(phone,c2,root/"dual.csv",*opts,"--clock",root/"0.json","--clock",root/"1.json")
    assert "2/2" in log
    print("SIMULATED PASS companion, coverage, midnight, manual zero, formula, dual clock")
