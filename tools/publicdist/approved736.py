"""Verify every published PEQ setting, file path and upstream blob identity; no raw measurements.
Offline: python -B tools/publicdist/approved736.py app/src/main/assets/headphones.json
Re-query official Git trees and one original PEQ: append --upstream. No local data is transmitted."""
import argparse,hashlib,json,sys
from pathlib import Path
from urllib.parse import quote
from urllib.request import Request,urlopen

REV="7ae0f56d53074872b028649617a22bbb4232feb7"
TREE="1bc9aa922646121b09b1fc92035d9b161304a7bb"
PROOF="2dc5d43159cfb50d2e9ce273da4c84512bb228d9c97391bafbc5f83a204ce818"
FILE="cd21aa88bb65a3886670e76fe56065d17d71425f03e794bc65703b33a32dd524"
CATEGORIES={"头戴":"over-ear","入耳":"in-ear","平头/真无线":"earbud"}
def demand(ok,msg):
    if not ok: raise ValueError(msg)
def fingerprint(rows):
    return hashlib.sha256("".join(k+"\t"+rows[k]+"\n" for k in sorted(rows)).encode()).hexdigest()
def check(b,upstream=False):
    demand(hashlib.sha256(b).hexdigest()==FILE,"dataset: unreviewed file bytes")
    a=json.loads(b)["headphones"];rows={};proof_sample=None;ids=set()
    for x in a:
        n=x["name"];path=CATEGORIES[x["category"]]+"/"+n+"/"+n+" ParametricEQ.txt"
        demand(path not in rows and x["id"] not in ids,"duplicate profile")
        ids.add(x["id"]);p=x["preamp"]
        demand(p==float("%.1f"%p),"lossy preamp formatting")
        lines=["Preamp: %.1f dB"%p]
        for i,v in enumerate(x["bands"],1):
            f,g,q=v["f"],v["g"],v["q"]
            demand(f==float("%.0f"%f) and g==float("%.1f"%g) and q==float("%.2f"%q),"lossy coefficient formatting")
            lines.append("Filter %d: ON %s Fc %.0f Hz Gain %.1f dB Q %.2f"%(i,v["type"],f,g,q))
        raw=("\n".join(lines)+"\n").encode()
        rows[path]=hashlib.sha1(b"blob "+str(len(raw)).encode()+b"\0"+raw).hexdigest()
        if proof_sample is None:proof_sample=(path,raw)
    demand(len(rows)==736 and fingerprint(rows)==PROOF,"upstream membership or setting mismatch")
    if upstream:
        api="https://api.github.com/repos/jaakkopasanen/AutoEq/git/trees/"
        def fetch(url):
            with urlopen(Request(url,headers={"User-Agent":"CHENGYIN-public-provenance"}),timeout=45) as r:return r.read()
        ref=REV
        for name in ("results","oratory1990"):
            tree=json.loads(fetch(api+ref));demand(not tree.get("truncated"),"truncated tree")
            ref=next(e["sha"] for e in tree["tree"] if e["path"]==name and e["type"]=="tree")
        demand(ref==TREE,"unexpected upstream tree")
        tree=json.loads(fetch(api+TREE+"?recursive=1"));demand(not tree.get("truncated"),"truncated source members")
        expected={x["path"]:x["sha"] for x in tree["tree"] if x["type"]=="blob" and x["path"].endswith(" ParametricEQ.txt")}
        demand(expected==rows,"upstream rows do not match")
        name,raw=proof_sample
        demand(fetch("https://raw.githubusercontent.com/jaakkopasanen/AutoEq/"+REV+"/results/oratory1990/"+quote(name))==raw,"raw-file mismatch")
    return {"status":"PASS","profiles":len(rows),"commit":REV,"tree":TREE,"member_manifest_sha256":fingerprint(rows),"file_sha256":FILE,"used_live_upstream":upstream}
if __name__=="__main__":
    p=argparse.ArgumentParser();p.add_argument("file",type=Path);p.add_argument("--upstream",action="store_true");a=p.parse_args()
    print(json.dumps(check(a.file.read_bytes(),a.upstream)))
