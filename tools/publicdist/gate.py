"""CHENGYIN offline distribution checks; never reads phone files or signing keys."""
import approved736
import argparse, contextlib, gzip, hashlib, io, json, os, re
import subprocess, sys, tarfile, tempfile, zipfile
from pathlib import Path, PurePosixPath

HERE = Path(__file__).resolve().parent
BLOCK = {
    "parametric_profiles.tsv.gz.bin": {"5040fa65e2644326c1445ad7e2fd04eb1ab274c45cfaab835199b4ec7fb29754","991aac8432df3a900cce702a34f623441c0c1384fc9db941b02b9052507f17e5","389edf5bb8276ba8363b124262d76bdeefc4ae118a273f642f0273d4ed5306c2","e8c91be6a584cba8f924bb6ac632752d2a984dd9c38b1dc8040418108eda0676"},
    "preset_library.tsv.gz.bin": {"70e38b544fcd9ebef036d05997aa28232ca4a4b9ce8a4e4972f6f0f6994af784","0cd75c664cc4f688e2330ab4bb2173037f6cbe57ea6bd650a4c724fc329f7c8e","0ab8bbcc8fc20825f4b66db4b67610bc4948408ec3ca2e9bc31d1b23f455b6e9","e4d9074748430a86e28faf3984b0a0fedb95ca93effdd6d1a5bf1ec3e5c55579"}
}
DENY = set.union(*BLOCK.values())
ASSETS = "app/src/main/assets/"
DATA=ASSETS+"headphones.json"
OMIT = {ASSETS+"eq/"+k for k in BLOCK}
RAW_LIMIT = 384 << 20
TOTAL_LIMIT = 1536 << 20
def need(ok,msg):
    if not ok: raise ValueError(msg)
def sha(data): return hashlib.sha256(data).hexdigest()
def trusted():
    return json.loads((HERE/"notices.json").read_text(encoding="utf8"))
def canonical(data): return data.replace(b"\r\n",b"\n")
def safe_name(name):
    parts = name.split("/")
    need(len(name) < 2048 and not any(p in ("",".","..") or ":" in p or "\\" in p or any(ord(c)<32 for c in p) for p in parts), "unsafe member: "+repr(name))
    return name
def names(z):
    seen=set()
    for e in z.infolist():
        n=safe_name(e.filename.rstrip("/"))
        need(n.casefold() not in seen, "duplicate member: "+n);seen.add(n.casefold())
        need(((e.external_attr>>16) & 0o170000) != 0o120000, "symbolic link: "+n)
        if not e.is_dir(): yield n,e
def scan(data, label, budget, depth=0):
    need(depth<=8 and len(data)<=RAW_LIMIT, "audit bounds: "+label)
    budget[0]-=len(data);need(budget[0]>=0,"archive expansion budget")
    need(PurePosixPath(label.split("!")[-1]).name.casefold() not in BLOCK and sha(data) not in DENY,"quarantined catalogue: "+label)
    if data[:2]==b"\x1f\x8b":
        with gzip.GzipFile(fileobj=io.BytesIO(data)) as f: raw=f.read(RAW_LIMIT+1)
        scan(raw,label+"!uncompressed",budget,depth+1)
    elif data[:4] in (b"PK\x03\x04",b"PK\x05\x06"):
        with zipfile.ZipFile(io.BytesIO(data)) as z:
            for n,e in names(z):
                need(e.file_size<=min(RAW_LIMIT,budget[0]), "member too large: "+n)
                scan(z.read(e),label+"!"+n,budget,depth+1)
    elif data[257:262]==b"ustar":
        with tarfile.open(fileobj=io.BytesIO(data),mode="r:") as t:
            for e in t:
                if not e.isfile(): continue
                n=safe_name(e.name);need(e.size<=min(RAW_LIMIT,budget[0]),"member too large: "+n)
                scan(t.extractfile(e).read(),label+"!"+n,budget,depth+1)
def asset_origin(rel):
    if rel.startswith("legal/"): return rel[6:]
    return ASSETS+rel
def source_secret(name):
    paths=name.casefold().split("/")
    return (bool({".git",".gradle",".idea","build","captures","__pycache__","private-qa"} & set(paths))
            or paths[-1].endswith((".apk",".aab",".jks",".keystore",".p12",".pem",".key",".apks"))
            or paths[-1] in {"keystore.properties","local.properties",".env","id_rsa"})
def verify(path, mode):
    need(mode in ("apk","aab","source"),"unknown archive type")
    legal=trusted(); required=set(legal)|{DATA}; have=set(); budget=[TOTAL_LIMIT]; count=0; marker=False
    with zipfile.ZipFile(path) as z:
        for n,e in names(z):
            need(e.file_size<=min(RAW_LIMIT,budget[0]),"member too large: "+n)
            data=z.read(e);scan(data,n,budget);count+=1
            if mode=="source":
                need(not source_secret(n),"non-public source member: "+n)
                orig=n if n in required else None
                if re.match(r"app/src/[^/]+/assets/",n): need(n in required, "unreviewed source asset: "+n)
                if n=="settings.gradle.kts":marker=True
            else:
                if n==("AndroidManifest.xml" if mode=="apk" else "base/manifest/AndroidManifest.xml"):marker=True
                parts=n.split("/"); i=0 if mode=="apk" else 1
                orig=None
                if len(parts)>i+1 and parts[i]=="assets":
                    need(mode!="aab" or parts[0]=="base","unreviewed feature asset: "+n)
                    rel="/".join(parts[i+1:])
                    orig=asset_origin(rel)
                    expected=(orig[len(ASSETS):] if orig.startswith(ASSETS) else "legal/"+orig)
                    need(orig in required and rel==expected, "unreviewed packaged asset: "+n)
            if orig:
                if orig==DATA: approved736.check(data)
                else: need(sha(canonical(data))==legal[orig],"altered notice: "+n)
                have.add(orig)
    need(marker,"wrong artifact kind: "+mode);need(have==required,"missing notices or required data: "+str(sorted(required-have)))
    return dict(status="PASS",kind=mode,members=count,notices=len(legal),approved_eq_profiles=736,sha256=sha(Path(path).read_bytes()))
def staging(root):
    root=Path(root);legal=trusted();raw=root/ASSETS
    for rel,h in legal.items():
        p=root/rel;need(not p.is_symlink() and p.is_file() and sha(canonical(p.read_bytes()))==h,"missing/changed notice: "+rel)
    approved736.check((root/DATA).read_bytes())
    for p in raw.rglob("*"):
        rel=p.relative_to(root).as_posix()
        need(not p.is_symlink(),"symlink under assets: "+rel)
        if p.is_file():
            need(rel in legal or rel in OMIT or rel==DATA,"unreviewed raw asset: "+rel)
    return dict(status="PASS",kind="source-input-notices",quarantined=sum((root/x).is_file() for x in OMIT))
def source(root,out,rev):
    root=Path(root);out=Path(out)
    need(not out.exists(),"refuse to overwrite existing output")
    def git(*args): return subprocess.check_output(["git","-C",str(root),*args])
    rev=git("rev-parse","--verify",rev+"^{commit}").decode().strip()
    need(re.fullmatch(r"[0-9a-f]{40,64}",rev),"invalid revision")
    entries=git("ls-tree","-rz","--full-tree",rev).split(b"\0")
    out.parent.mkdir(parents=True,exist_ok=True)
    fd,temp=tempfile.mkstemp(dir=out.parent,suffix=".tmp");os.close(fd)
    try:
        with zipfile.ZipFile(temp,"w",zipfile.ZIP_DEFLATED,compresslevel=6) as z:
            for entry in filter(None,entries):
                attrs,p=entry.split(b"\t",1);mode,kind,oid=attrs.split()
                name=safe_name(p.decode("utf8"))
                # No .git, history, working-tree dirt, test evidence, private data or credentials.
                if name in OMIT or name.startswith(("qa/preview9/","docs/rc5/","docs/history/","docs/preview/")):continue
                need(not source_secret(name),"refuse suspicious tracked file: "+name)
                need(kind==b"blob" and mode in (b"100644",b"100755"),"unsupported member: "+name)
                info=zipfile.ZipInfo(name);info.external_attr=int(mode,8)<<16;info.create_system=3
                z.writestr(info,git("cat-file","blob",oid.decode()),compress_type=zipfile.ZIP_DEFLATED)
        result=verify(temp,"source"); result.update(source_commit=rev)
        # Never replace a release or previous evidence, even if another process won the race.
        with open(temp,"rb") as src, out.open("xb") as dest:
            import shutil
            shutil.copyfileobj(src,dest)
        return result
    finally:
        with contextlib.suppress(FileNotFoundError): os.unlink(temp)
def main():
    p=argparse.ArgumentParser();s=p.add_subparsers(dest="cmd",required=True)
    a=s.add_parser("check");a.add_argument("kind",choices=["source","apk","aab"]);a.add_argument("archive")
    a=s.add_parser("inputs");a.add_argument("root")
    a=s.add_parser("source");a.add_argument("root");a.add_argument("output");a.add_argument("--rev",default="HEAD")
    a=p.parse_args()
    try:
        print(json.dumps(verify(a.archive,a.kind) if a.cmd=="check" else staging(a.root) if a.cmd=="inputs" else source(a.root,a.output,a.rev),ensure_ascii=True));return 0
    except Exception as e:
        print(json.dumps({"status":"FAIL","error":str(e)},ensure_ascii=True));return 1
if __name__=="__main__": sys.exit(main())
