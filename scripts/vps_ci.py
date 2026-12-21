import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import ssl
import sys
import tempfile
import time
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode, urlsplit
from urllib.request import Request, build_opener, HTTPRedirectHandler, HTTPSHandler, ProxyHandler
from zipfile import ZipFile, ZIP_STORED

BASE = "https://103.161.173.225/api/v1/publish"
BRANCH = "refs/heads/kich-hoat"
CERT = "7fde506fa8d1652fb21f1bc8f9fd98666f7a92187636340f4b95672d4068f3f8"
NAME = re.compile(r"[A-Za-z0-9._-]{1,160}")

class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None

OPENER = build_opener(ProxyHandler({}), NoRedirect(), HTTPSHandler(context=ssl.create_default_context()))

def canonical(obj):
    return json.dumps(obj,ensure_ascii=False,sort_keys=True,separators=(",",":"),allow_nan=False).encode()

def digest(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f,"sha256").hexdigest()

def ready():
    if os.environ.get("GITHUB_REF") != BRANCH:
        return False
    try:
        with OPENER.open(BASE+"/ready",timeout=15) as response:
            ok=response.status==200 and json.loads(response.read(1024))=={"ready":True,"format":1}
            if not ok:
                print("VPS readiness: unexpected response.",file=sys.stderr)
            return ok
    except HTTPError as error:
        print(f"VPS readiness: HTTP {error.code}; check gateway, receiver and Store import.",file=sys.stderr)
    except URLError as error:
        print(f"VPS readiness: {type(error.reason).__name__}; check public HTTPS connectivity.",file=sys.stderr)
    except (OSError, ValueError) as error:
        print(f"VPS readiness: {type(error).__name__}.",file=sys.stderr)
    return False

def baseline():
    try:
        result=read_json("/state")["host"]
        if result is None:
            return ""
        commit=result["source_commit"]
        version=result["version"]
        if re.fullmatch(r"[a-f0-9]{40}",commit) and type(version) is int and version>0:
            return f"Development build {version} ({commit})"
    except (OSError,ValueError,KeyError):
        pass
    return ""

def token():
    if os.environ.get("GITHUB_REF")!=BRANCH:
        raise ValueError("VPS publication requires kich-hoat")
    endpoint=os.environ["ACTIONS_ID_TOKEN_REQUEST_URL"]
    if urlsplit(endpoint).scheme!="https":
        raise ValueError("OIDC issuer endpoint")
    query="&" if "?" in endpoint else "?"
    request=Request(endpoint+query+urlencode({"audience":BASE}),headers={"Authorization":"Bearer "+os.environ["ACTIONS_ID_TOKEN_REQUEST_TOKEN"]})
    with OPENER.open(request,timeout=20) as response:
        return json.loads(response.read(32768))["value"]

def request(path,body=None,length=None):
    headers={"Authorization":"Bearer "+token(),"Accept":"application/json" if body is not None or path in ("/state","/catalog") else "application/octet-stream"}
    if body is not None:
        headers.update({"Content-Type":"application/zip","Content-Length":str(length)})
    return OPENER.open(Request(BASE+path,headers=headers,data=body,method="POST" if body is not None else "GET"),timeout=660 if body is not None else 120)

def read_json(path):
    with request(path) as r:
        data=r.read(2*1024**2+1)
    if len(data)>2*1024**2:
        raise ValueError("JSON too large")
    return json.loads(data)

def download(name,directory):
    if not NAME.fullmatch(name) or name in (".",".."):
        raise ValueError("Invalid file name")
    directory.mkdir(parents=True,exist_ok=True)
    target=directory/name
    if name=="catalog.json":
        target.write_bytes(canonical(read_json("/catalog")))
        return target
    with tempfile.NamedTemporaryFile(dir=directory,delete=False) as tmp:
        path=Path(tmp.name)
        try:
            with request("/file/"+name) as r:
                n=0
                while chunk:=r.read(1024*1024):
                    n+=len(chunk)
                    if n>700*1024**2: raise ValueError("File too large")
                    tmp.write(chunk)
                if int(r.headers["Content-Length"])!=n: raise ValueError("Incomplete file")
            tmp.close()
            path.replace(target)
        finally:
            path.unlink(missing_ok=True)
    return target

def catalog_packages(directory,host_api):
    cat=download("catalog.json",directory)
    doc=json.loads(cat.read_bytes())
    for entry in doc["plugins"].values():
        if int(entry.get("minHostApi",1))<=host_api:
            p=download(entry["fileName"],directory)
            if p.stat().st_size!=entry["bytes"] or digest(p)!=entry["sha256"]:
                raise ValueError("Catalog file hash mismatch")
    (directory/"catalog-sha256.txt").write_text(hashlib.sha256(canonical(doc)).hexdigest())

def batch(role,files,metadata):
    files={name:Path(path) for name,path in files.items()}
    doc={"format":1,"role":role,"source_commit":os.environ["GITHUB_SHA"],
         "files":[{"name":name,"size":path.stat().st_size,"sha256":digest(path)} for name,path in sorted(files.items())],**metadata}
    with tempfile.TemporaryDirectory() as tmp:
        out=Path(tmp)/"publication.zip"
        with ZipFile(out,"w",compression=ZIP_STORED) as z:
            z.writestr("publication.json",canonical(doc))
            for name,path in sorted(files.items()):
                z.write(path,name)
        for attempt in range(12):
            try:
                with out.open("rb") as source,request("/batch",source,out.stat().st_size) as response:
                    result=json.loads(response.read(65536))
                break
            except HTTPError as error:
                detail=json.loads(error.read(4096)).get("detail") if error.code==409 else None
                if detail!="Đang nhận một gói khác" or attempt==11:
                    raise
                time.sleep(20)
    if result["source_commit"]!=os.environ["GITHUB_SHA"]:
        raise ValueError("Unexpected receipt")
    print("VPS publication verified:",", ".join(result["published"]))

def publish_host(directory,version):
    apk=directory/"meridian-phone-debug.apk"
    files={"meridian.apk":apk}
    for name in ("meridian-spatial-relink.zip","meridian-codec-sources.zip","spatial-sources.sha256","meridian-host-stubs.jar","meridian-plugin-compatibility.zip"):
        files[name]=directory/name
    with ZipFile(files["meridian-plugin-compatibility.zip"]) as z:
        contract=json.loads(z.read("contract.json"))
    if contract["apk_sha256"]!=digest(apk) or contract["source_commit"]!=os.environ["GITHUB_SHA"]:
        raise ValueError("APK and SDK mismatch")
    batch("host",files,{"version":version,"host_api":int(contract["host_api"]),
                      "apk_certificate_sha256":CERT,"catalog_sha256":(directory/"catalog-sha256.txt").read_text().strip()})

def publish_data(catalog,report,packages):
    if not packages:
        print("No changed packages.")
        return
    entries=json.loads(catalog.read_text())["plugins"]
    verified=json.loads(report.read_text())
    files={p.name:p for p in packages}
    selected={pid:entry for pid,entry in entries.items() if entry.get("fileName") in files}
    if len(selected)!=len(files):
        raise ValueError("Catalog delta does not match packages")
    checks={(r["id"],r["version"]) for r in verified["packages"] if not r.get("missing")}
    if verified.get("failures") or any((pid,entry["versionCode"]) not in checks for pid,entry in selected.items()):
        raise ValueError("Packages not verified against host")
    batch("data",files,{"host_apk_sha256":verified["apk_sha256"],"plugins":selected})

def main():
    p=argparse.ArgumentParser()
    sub=p.add_subparsers(dest="action",required=True)
    sub.add_parser("ready")
    sub.add_parser("baseline")
    g=sub.add_parser("get");g.add_argument("name");g.add_argument("directory",type=Path)
    g=sub.add_parser("catalog-packages");g.add_argument("directory",type=Path);g.add_argument("host_api",type=int)
    h=sub.add_parser("host");h.add_argument("directory",type=Path);h.add_argument("version",type=int)
    d=sub.add_parser("data");d.add_argument("catalog",type=Path);d.add_argument("report",type=Path);d.add_argument("packages",type=Path,nargs="*")
    a=p.parse_args()
    try:
        if a.action=="ready": print("true" if ready() else "false")
        elif a.action=="baseline": print(baseline())
        elif a.action=="get": download(a.name,a.directory)
        elif a.action=="catalog-packages": catalog_packages(a.directory,a.host_api)
        elif a.action=="host": publish_host(a.directory,a.version)
        elif a.action=="data": publish_data(a.catalog,a.report,a.packages)
    except HTTPError as error:
        raise SystemExit(f"VPS rejected request: HTTP {error.code}") from None

if __name__=="__main__":
    main()
