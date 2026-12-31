"""Check packaged names and content, since aapt may unpack .gz assets."""
import gzip
from pathlib import Path
import sys
import zipfile

root = Path(__file__).resolve().parents[1] / "app/src/main/assets/eq"
with zipfile.ZipFile(sys.argv[1]) as apk:
    for name, expected in (("parametric_profiles.tsv.gz.bin", 8850),
                           ("preset_library.tsv.gz.bin", 20659)):
        data = apk.read("assets/eq/" + name)
        if data != (root / name).read_bytes():
            raise SystemExit("Mismatched asset " + name)
        count = len(gzip.decompress(data).splitlines()) - 1
        if count != expected:
            raise SystemExit("Unexpected count " + name)
        print(name, count)
    if apk.testzip() is not None:
        raise SystemExit("Corrupt APK")
print("Packaged EQ assets OK")
