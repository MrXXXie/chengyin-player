"""Compare QA APK composition. Check native payloads and DEX references to Material icons."""
import argparse
from collections import Counter
from hashlib import sha256
import json
from pathlib import Path
from struct import unpack_from
from zipfile import ZipFile


def icon_types(data):
    # DEX type_ids include referenced external classes, not only definitions.
    # Only read ASCII class descriptors in this namespace; do not decode MUTF-8.
    def u32(pos):
        return unpack_from("<I", data, pos)[0]

    strings, count, types = u32(60), u32(64), u32(68)
    classes, defs = u32(96), u32(100)
    defined = {u32(defs + 32 * i) for i in range(classes)}
    for i in range(count):
        offset = u32(strings + 4 * u32(types + 4 * i))
        while data[offset] >= 128:
            offset += 1
        start = offset + 1
        if data.startswith(b"Landroidx/compose/material/icons/", start):
            yield data[start:data.index(b";", start)], i in defined


def analyze(path):
    total = path.stat().st_size
    sizes = Counter()
    refs, definitions, native = set(), set(), {}
    with ZipFile(path) as apk:
        for item in apk.infolist():
            name = item.filename
            if name.endswith(".dex"):
                group = "dex"
                for key, defined in icon_types(apk.read(item)):
                    refs.add(key)
                    if defined:
                        definitions.add(key)
            elif name.startswith("lib/"):
                group = "native"
                native[name] = sha256(apk.read(item)).hexdigest()
            elif name.startswith("assets/"):
                group = "assets"
            elif name.startswith("res/") or name == "resources.arsc":
                group = "resources"
            else:
                group = "other"
            sizes[group] += item.compress_size
    sizes["zip_alignment_signature"] = total - sum(sizes.values())
    if not native or not definitions or refs - definitions:
        raise ValueError(f"Missing native payloads or icons: {sorted(refs - definitions)[:8]}")
    return (dict(total=total, bytes=sizes, sha256=sha256(path.read_bytes()).hexdigest(),
                 icons=len(definitions)), definitions, native)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path)
    parser.add_argument("after", type=Path)
    a = parser.parse_args()
    before, old, libs = analyze(a.before)
    after, new, current = analyze(a.after)
    removed = old - new
    if libs != current:
        raise ValueError("Native payload changed; compare before making audio claims")
    families = Counter(k.split(b"/")[-2].decode("ascii") for k in removed)
    if new - old or set(families) != {"filled", "outlined", "sharp", "twotone", "extended"}:
        raise ValueError("Unexpected icon delta")
    print(json.dumps(dict(before=before, after=after, removed_types=families,
                          identical_native=libs), indent=2))


if __name__ == "__main__":
    main()
