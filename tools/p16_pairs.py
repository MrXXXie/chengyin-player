"""Paired foreground measurements on one dedicated API 36 emulator per size.

Use one unmodified QA APK + rebuilt test APK per revision. Neither package is
uninstalled or cleared. Preserve every attempt, including instrumentation errors.
"""
import argparse
from hashlib import sha256
import json
from pathlib import Path
import random
import re
import subprocess
import sys

from probe_reliability import PACKAGE


def plan(rows, extra):
    rng = random.Random(160048 + rows)
    pairs = 6 if rows in (10000, 30000, 50000) else 2
    groups = [(pairs, ["home", "library"])]
    if extra:
        groups.append((2, ["cost"]))
        if rows == 10000:
            groups.append((3, ["home-memory", "library-memory", "home-complete", "home-routes"]))
    for count, suites in groups:
        orders = ["AB", "BA"] * ((count + 1) // 2)
        rng.shuffle(orders)
        for i, order in enumerate(orders[:count], 1):
            # The two arms see the same route order in each pair.
            routes = rng.sample(suites, len(suites))
            for arm in order:
                yield i, arm, routes


def require(ok, message):
    if not ok:
        raise SystemExit(message)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("serial")
    p.add_argument("rows", type=int, choices=(1000, 10000, 30000, 50000, 100000))
    p.add_argument("output", type=Path)
    p.add_argument("--baseline", nargs=2, required=True, metavar=("APK_DIR", "SHA"))
    p.add_argument("--candidate", nargs=2, required=True, metavar=("APK_DIR", "SHA"))
    p.add_argument("--extra", action="store_true")
    a = p.parse_args()
    require(re.fullmatch("emulator-[0-9]+", a.serial), "Not an emulator serial")

    def adb(*parts):
        return subprocess.check_output(["adb", "-s", a.serial, *parts], text=True).strip()

    def sh(*parts):
        return adb("shell", *parts)

    def device():
        require(adb("emu", "avd", "name").splitlines()[0] == "CyReliabilityQA"
                and sh("getprop", "ro.kernel.qemu") == "1"
                and sh("getprop", "ro.build.version.sdk") == "36"
                and sh("getprop", "ro.product.cpu.abi") == "arm64-v8a",
                "Only a dedicated CyReliabilityQA AVD is supported")
        return [sh("settings", "get", "global", k + "_scale") for k in
                ("window_animation", "transition_animation", "animator_duration")] + [
                    sh("settings", "get", "secure", "default_input_method"),
                    sh("wm", "size"), sh("wm", "density")]

    settings = device()
    require(not sh("pm", "list", "packages", PACKAGE), "Use a fresh disposable emulator")
    a.output.mkdir(parents=True, exist_ok=False)
    builds = {"A": a.baseline, "B": a.candidate}
    files = {"qa.apk": PACKAGE, "probe.apk": PACKAGE + ".test"}
    digests = {}
    for arm, (folder, rev) in builds.items():
        require(re.fullmatch("[0-9a-f]{40}", rev), "Need full source revision")
        digests[arm] = {f: sha256((Path(folder) / f).read_bytes()).hexdigest() for f in files}
    manifest = {"rows": a.rows, "settings": settings, "sha256": digests, "attempts": []}
    index = a.output / "index.json"
    for pair, arm, routes in plan(a.rows, a.extra):
        require(device() == settings, "Environment changed")
        folder, rev = builds[arm]
        for name, package in files.items():
            require("Success" in adb("install", "--no-incremental", "-r", str(Path(folder) / name)),
                    "APK installation failed")
            path = sh("pm", "path", package).removeprefix("package:")
            require(path.startswith("/data/app/") and sh("sha256sum", path).split()[0] == digests[arm][name],
                    "Installed APK differs from local input")
        sh("pm", "grant", PACKAGE, "android.permission.POST_NOTIFICATIONS")
        for route in routes:
            key = f"{pair}-{arm}-{route}"
            out = a.output / (key + ".json")
            item = {"key": key, "status": "STARTED", "revision": rev}
            manifest["attempts"].append(item)
            index.write_text(json.dumps(manifest, indent=2))
            with (a.output / (key + ".log")).open("x") as log:
                result = subprocess.run([sys.executable, "-Bu", Path(__file__).with_name("probe_reliability.py"),
                                         a.serial, "--output", out, "--suite", route, "--rows", str(a.rows),
                                         "--rounds", "1"], stdout=log, stderr=subprocess.STDOUT)
            if result.returncode:
                item.update(status="FAIL", code=result.returncode)
            else:
                stats = json.loads(out.read_text())
                require(stats["source"] == rev and len(stats["rounds"]) == 1, "Unexpected probe build")
                item["status"] = "PASS"
            index.write_text(json.dumps(manifest, indent=2))
            print(a.rows, key, item["status"], flush=True)
            if result.returncode:
                require(device() == settings, "Environment changed after error")
    require(all(x["status"] == "PASS" for x in manifest["attempts"]), "Failed attempts; see logs")


if __name__ == "__main__":
    main()
