import argparse
import hashlib
from http.client import IncompleteRead
import json
import os
from pathlib import Path
import re
import ssl
import shutil
import subprocess
import sys
import tempfile
import textwrap
import time
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode, urlsplit
from urllib.request import Request, build_opener, HTTPRedirectHandler, HTTPSHandler, ProxyHandler
from zipfile import ZipFile, ZIP_STORED

BASE = "https://103.161.173.225/api/v1/publish"
BRANCHES = ("refs/heads/main", "refs/heads/beta")
CERT = "7fde506fa8d1652fb21f1bc8f9fd98666f7a92187636340f4b95672d4068f3f8"
NAME = re.compile(r"[A-Za-z0-9._-]{1,160}")
COMMIT_SHA = re.compile(r"[a-f0-9]{40}")
PROMOTION_REF = "refs/tags/meridian-beta-promotion/"
NO_PROMOTION_REF = "refs/tags/meridian-beta-no-promotion/"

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
    if os.environ.get("GITHUB_REF") not in BRANCHES or os.environ.get("GITHUB_EVENT_NAME") == "schedule":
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
        channel = "host_beta" if os.environ.get("GITHUB_REF") == "refs/heads/beta" else "host"
        result = read_json("/state")[channel]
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
    if os.environ.get("GITHUB_EVENT_NAME") == "schedule":
        raise ValueError("Scheduled validation does not access VPS publication")
    if os.environ.get("GITHUB_REF") not in BRANCHES:
        raise ValueError("VPS publication requires main or beta")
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

def matches(path,expected,size=None):
    return (path.is_file() and not path.is_symlink()
            and (size is None or path.stat().st_size==size)
            and digest(path)==expected)

def cached_copy(source,target):
    with tempfile.NamedTemporaryFile(dir=target.parent,delete=False) as tmp:
        path=Path(tmp.name)
        try:
            with source.open("rb") as data:
                shutil.copyfileobj(data,tmp,1024*1024)
            tmp.close()
            path.replace(target)
        finally:
            path.unlink(missing_ok=True)

def download(name,directory,expected=None,size=None):
    if not NAME.fullmatch(name) or name in (".",".."):
        raise ValueError("Invalid file name")
    directory.mkdir(parents=True,exist_ok=True)
    target=directory/name
    if name=="catalog.json":
        target.write_bytes(canonical(read_json("/catalog")))
        return target
    identity=None
    if expected is None and name.endswith(".mpk"):
        items=[e for e in read_json("/catalog")["plugins"].values() if e["fileName"]==name]
        if len(items)!=1:
            raise ValueError("Package is not in current catalog")
        expected,size=items[0]["sha256"],items[0]["bytes"]
    elif expected is None and name in ("meridian.apk","meridian-host-stubs.jar","meridian-plugin-compatibility.zip"):
        host=read_json("/state")["host"]
        if host is None:
            raise HTTPError(BASE+"/state",404,"No published host",{},None)
        if name=="meridian.apk":
            expected=host["apk_sha256"]
        else:
            identity=host["apk_sha256"]
    if expected is not None and not re.fullmatch(r"[a-f0-9]{64}",expected):
        raise ValueError("Invalid file digest")
    if size is not None and (type(size) is not int or not 0<size<=700*1024**2):
        raise ValueError("Invalid file size")
    stamp=directory/("."+name+".vps.json")
    if identity is not None:
        try:
            previous=json.loads(stamp.read_text())
            if previous["host"]==identity and matches(target,previous["sha256"]):
                return target
        except (OSError,ValueError,KeyError):
            pass
    cache=None
    if expected is not None:
        if matches(target,expected,size):
            return target
        cache_root=os.environ.get("MERIDIAN_VPS_CACHE_DIR")
        if cache_root:
            root=Path(cache_root)
            root.mkdir(parents=True,exist_ok=True)
            cache=root/expected
            if matches(cache,expected,size):
                cached_copy(cache,target)
                print("Verified content cache hit:",name)
                return target
    for attempt in range(3):
        try:
            return receive(name,directory,target,expected,size,identity,cache,stamp)
        except (IncompleteRead,ConnectionError,TimeoutError,URLError) as error:
            if isinstance(error,HTTPError) and error.code not in (408,429,500,502,503,504):
                raise
            if isinstance(getattr(error,"reason",None),ssl.SSLError):
                raise
            print(f"{name}: {type(error).__name__}, attempt {attempt+1}/3",file=sys.stderr)
            if attempt==2:
                raise
            time.sleep(2**attempt)

def receive(name,directory,target,expected,size,identity,cache,stamp):
    with tempfile.NamedTemporaryFile(dir=directory,delete=False) as tmp:
        path=Path(tmp.name)
        try:
            with request("/file/"+name) as r:
                n=0
                while chunk:=r.read(1024*1024):
                    n+=len(chunk)
                    if n>700*1024**2: raise ValueError("File too large")
                    tmp.write(chunk)
                length=int(r.headers["Content-Length"])
                if n<length:
                    print(f"{name}: received {n}/{length} bytes",file=sys.stderr)
                    raise IncompleteRead(b"",length-n)
                if n!=length:
                    raise ValueError(f"{name}: unexpected length")
            tmp.close()
            if expected is not None and not matches(path,expected,size):
                raise ValueError(f"{name}: downloaded file hash or size mismatch")
            if identity is not None:
                current=read_json("/state")["host"]
                if not current or current["apk_sha256"]!=identity:
                    raise ValueError("Published host changed during SDK download")
            path.replace(target)
            if cache is not None:
                cached_copy(target,cache)
            if identity is not None:
                stamp.write_bytes(canonical({"host":identity,"sha256":digest(target)}))
        finally:
            path.unlink(missing_ok=True)
    return target

def catalog_snapshot(directory):
    cat=download("catalog.json",directory)
    doc=json.loads(cat.read_bytes())
    (directory/"catalog-sha256.txt").write_text(hashlib.sha256(canonical(doc)).hexdigest())
    return doc

def catalog_packages(directory,host_api):
    doc=catalog_snapshot(directory)
    for entry in doc["plugins"].values():
        if int(entry.get("minHostApi",1))<=host_api:
            download(entry["fileName"],directory,entry["sha256"],entry["bytes"])

def already_published(doc):
    try:
        if doc["role"]=="host":
            host=read_json("/state")["host"]
            apk=next(f for f in doc["files"] if f["name"]=="meridian.apk")
            return bool(host and host["source_commit"]==doc["source_commit"]
                        and host["version"]==doc["version"] and host["api"]==doc["host_api"]
                        and host["apk_sha256"]==apk["sha256"])
        if doc["role"]=="host_beta":
            beta=read_json("/state").get("host_beta")
            apk=next(f for f in doc["files"] if f["name"]=="meridian-beta.apk")
            return bool(beta and beta["source_commit"]==doc["source_commit"]
                        and beta["version"]==doc["version"] and beta["api"]==doc["host_api"]
                        and beta["apk_sha256"]==apk["sha256"])
        catalog=read_json("/catalog")["plugins"]
        return all(catalog.get(pid)==entry for pid,entry in doc["plugins"].items())
    except (OSError,ValueError,KeyError,StopIteration):
        return False

def batch(role,files,metadata):
    files={name:Path(path) for name,path in files.items()}
    doc={"format":1,"role":role,"source_commit":os.environ["GITHUB_SHA"],
         "files":[{"name":name,"size":path.stat().st_size,"sha256":digest(path)} for name,path in sorted(files.items())],**metadata}
    if already_published(doc):
        print("VPS verified current publication already matches this batch.")
        return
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
                try:
                    detail=json.loads(error.read(4096)).get("detail") if error.code==409 else None
                except ValueError:
                    detail=None
                if error.code in (401,403):
                    raise
                if already_published(doc):
                    print("VPS verified current publication after an interrupted upload.")
                    return
                if ((error.code!=409 or detail!="Đang nhận một gói khác")
                        and error.code not in (429,500,502,503,504)) or attempt==11:
                    raise
                print("Retrying upload without rebuilding:",error.code,flush=True)
                time.sleep(min(60,20+attempt*5))
            except (OSError, ValueError) as error:
                if already_published(doc):
                    print("VPS verified current publication after an interrupted upload.")
                    return
                if attempt>=3:
                    raise
                print("Retrying interrupted upload without rebuilding:",type(error).__name__,flush=True)
                time.sleep(20+attempt*10)
    if result["source_commit"]!=os.environ["GITHUB_SHA"]:
        raise ValueError("Unexpected receipt")
    print("VPS publication verified:",", ".join(result["published"]))

def validated_version_name(name,beta=False):
    pattern=r"[0-9]+(?:\.[0-9]+)+"+(r"-dev\.[0-9]+" if beta else "")
    if not isinstance(name,str) or len(name)>64 or not re.fullmatch(pattern,name):
        raise ValueError("Invalid APK version name")
    return name

def collect_release_notes(root=None, names=None):
    root = root or Path(__file__).resolve().parents[1] / "release-notes"
    notes = []
    size = 0
    paths = root.glob("*.txt") if names is None else (root / name for name in names)
    for path in sorted(paths):
        if not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,79}", path.stem) or path.is_symlink():
            raise ValueError("Invalid release note filename")
        text = path.read_text(encoding="utf-8").strip()
        if not 0 < len(text) <= 20000 or any(ord(ch) < 32 and ch not in "\n\t" for ch in text):
            raise ValueError("Invalid release note text")
        size += len(text.encode("utf-8"))
        if len(notes) >= 1000 or size > 500000:
            raise ValueError("Release note limit exceeded")
        notes.append({"id": path.stem, "text": text})
    return notes

def filter_commit_summaries(subjects):
    ignored_prefixes = ("merge ", "document ", "align ", "test ", "fix test", "update test")
    ignored_terms = ("fixture", "robolectric", "ci retry", "settings_key_contract", "release-notes")
    result = []
    seen = set()
    for raw in subjects:
        text = " ".join(str(raw).split()).strip()
        if not text:
            continue
        low = text.lower()
        if low.startswith(ignored_prefixes) or any(term in low for term in ignored_terms):
            continue
        if len(text) > 400:
            text = text[:397].rstrip() + "..."
        if text not in seen:
            seen.add(text)
            result.append(text)
        if len(result) >= 100:
            break
    return result

def collect_commit_summaries(previous_commit=None, repo_root=None):
    cwd = repo_root or Path(__file__).resolve().parents[1]
    rev_args = ["-n", "15", "HEAD"]
    if isinstance(previous_commit, str) and re.fullmatch(r"[a-f0-9]{40}", previous_commit):
        check = subprocess.run(
            ["git", "cat-file", "-e", f"{previous_commit}^{{commit}}"],
            cwd=cwd, capture_output=True, text=True, check=False,
        )
        if check.returncode == 0:
            rev_args = [f"{previous_commit}..HEAD"]
    proc = subprocess.run(
        ["git", "log", "--no-merges", "--pretty=format:%s", *rev_args],
        cwd=cwd, capture_output=True, text=True, check=False,
    )
    if proc.returncode != 0:
        return []
    return filter_commit_summaries(proc.stdout.splitlines())

def pack_commit_details(messages):
    result = []
    for subject, body in messages:
        subject = " ".join(subject.split())
        body = " ".join(body.split())
        if not subject:
            continue
        text = "Title: " + subject
        if body:
            text += "\nDescription: " + body
        result.extend(textwrap.wrap(text, width=500, break_on_hyphens=False))
    if len(result) > 200:
        print("Release notes: commit details exceed the VPS limit; using new written notes only.", file=sys.stderr)
        return []
    return result


def git_output(root, *args):
    return subprocess.check_output(["git", *args], cwd=root, text=True, stderr=subprocess.PIPE).strip()


def is_git_ancestor(root, ancestor, descendant):
    check = subprocess.run(
        ["git", "merge-base", "--is-ancestor", ancestor, descendant],
        cwd=root, capture_output=True, check=False,
    )
    if check.returncode not in (0, 1):
        raise subprocess.CalledProcessError(check.returncode, check.args)
    return check.returncode == 0


def beta_promotion_candidate(before, after, beta_ref, repo_root=None):
    root = repo_root or Path(__file__).resolve().parents[1]
    if not COMMIT_SHA.fullmatch(before) or not COMMIT_SHA.fullmatch(after):
        return None
    if not is_git_ancestor(root, before, after):
        return None
    main_history = set(git_output(root, "rev-list", after).splitlines())
    candidate = next((sha for sha in git_output(root, "rev-list", "--first-parent", beta_ref).splitlines()
                      if sha in main_history), None)
    if candidate and not is_git_ancestor(root, candidate, before):
        return candidate
    return None


def record_beta_promotion(before, after, beta_ref, repo_root=None):
    root = repo_root or Path(__file__).resolve().parents[1]
    if not COMMIT_SHA.fullmatch(before) or not COMMIT_SHA.fullmatch(after) or before == "0" * 40:
        raise ValueError("Invalid main push commits")
    promotion = PROMOTION_REF + after
    no_promotion = NO_PROMOTION_REF + after
    if git_output(root, "ls-remote", "--refs", "origin", promotion, no_promotion):
        print("Release notes: main push already observed.")
        return
    candidate = beta_promotion_candidate(before, after, beta_ref, root)
    target, ref = (candidate, promotion) if candidate else (before, no_promotion)
    git_output(root, "push", "origin", target + ":" + ref)
    if candidate:
        print(f"Release notes: observed beta promotion {candidate} in main {after}.")
    else:
        print(f"Release notes: main push {after} did not promote new beta commits.")


def latest_beta_promotion(stable_commit, repo_root=None):
    root = repo_root or Path(__file__).resolve().parents[1]
    try:
        refs = git_output(root, "for-each-ref", "--format=%(refname) %(objectname)", PROMOTION_REF)
        if not refs:
            return None
        records = {}
        for line in refs.splitlines():
            ref, target = line.split(" ", 1)
            main_commit = ref.removeprefix(PROMOTION_REF)
            if COMMIT_SHA.fullmatch(main_commit) and COMMIT_SHA.fullmatch(target):
                records[main_commit] = target
        for main_commit in git_output(root, "rev-list", "--topo-order", stable_commit).splitlines():
            target = records.get(main_commit)
            if target and is_git_ancestor(root, target, main_commit):
                return target
    except (OSError, ValueError, subprocess.CalledProcessError):
        print("Release notes: beta promotion records unavailable; using verified stable history.", file=sys.stderr)
    return None


def collect_stable_release_inputs(previous_commit, repo_root=None):
    cwd = repo_root or Path(__file__).resolve().parents[1]
    if not isinstance(previous_commit, str) or not re.fullmatch(r"[a-f0-9]{40}", previous_commit):
        print("Release notes: no verified stable publication baseline; no historical content sent.", file=sys.stderr)
        return [], []
    check = subprocess.run(
        ["git", "merge-base", "--is-ancestor", previous_commit, "HEAD"],
        cwd=cwd, capture_output=True, text=True, check=False,
    )
    if check.returncode != 0:
        print("Release notes: stable publication baseline is not an ancestor; no historical content sent.", file=sys.stderr)
        return [], []
    previous_beta = latest_beta_promotion(previous_commit, cwd)
    current_beta = latest_beta_promotion("HEAD", cwd)
    if previous_beta:
        print(f"Release notes: last published beta promotion {previous_beta}.")
    if current_beta and current_beta != previous_beta:
        print(f"Release notes: beta promotion in this release {current_beta}.")
    rev = ["HEAD", "^" + previous_commit]
    if previous_beta:
        rev.append("^" + previous_beta)
    changes = subprocess.run(
        ["git", "diff", "--name-only", "--no-renames", "--diff-filter=A", "-z", previous_commit, "HEAD", "--", "release-notes/"],
        cwd=cwd, capture_output=True, text=True, check=False,
    )
    if changes.returncode != 0:
        print("Release notes: cannot determine new note files; no historical content sent.", file=sys.stderr)
        return [], []
    names = []
    for raw in changes.stdout.split("\0"):
        path = Path(raw)
        if path.parent == Path("release-notes") and path.suffix == ".txt":
            names.append(path.name)
    notes = collect_release_notes(cwd / "release-notes", names=names)
    log = subprocess.run(
        ["git", "log", "--reverse", "--topo-order", "--no-merges", "-z", "--format=%s%x00%b", *rev],
        cwd=cwd, capture_output=True, text=True, check=False,
    )
    if log.returncode != 0:
        print("Release notes: cannot read new commit details; using new written notes only.", file=sys.stderr)
        return notes, []
    fields = log.stdout.split("\0")
    if fields[-1] == "":
        fields.pop()
    if len(fields) % 2:
        print("Release notes: invalid commit details; using new written notes only.", file=sys.stderr)
        return notes, []
    summaries = pack_commit_details(zip(fields[::2], fields[1::2]))
    return notes, summaries


def previous_published_commit(beta=False):
    try:
        channel = "host_beta" if beta else "host"
        entry = read_json("/state").get(channel)
        if not isinstance(entry, dict):
            return None
        commit = entry.get("source_commit")
        if isinstance(commit, str) and re.fullmatch(r"[a-f0-9]{40}", commit):
            return commit
    except (OSError, ValueError, KeyError):
        return None
    return None

def build_auto_beta_note(sha, summaries):
    if not summaries:
        return None
    short = re.sub(r"[^a-z0-9]", "", (sha or "beta").lower())[:12] or "beta"
    return {"id": f"auto-{short}", "text": "\n".join(f"- {s}" for s in summaries[:15])}

def publish_host(directory,version,version_name):
    apk=directory/"meridian-phone-debug.apk"
    files={"meridian.apk":apk}
    for name in ("meridian-spatial-relink.zip","meridian-codec-sources.zip","spatial-sources.sha256","meridian-host-stubs.jar","meridian-plugin-compatibility.zip"):
        files[name]=directory/name
    with ZipFile(files["meridian-plugin-compatibility.zip"]) as z:
        contract=json.loads(z.read("contract.json"))
    if contract["apk_sha256"]!=digest(apk) or contract["source_commit"]!=os.environ["GITHUB_SHA"]:
        raise ValueError("APK and SDK mismatch")
    notes, summaries = collect_stable_release_inputs(previous_published_commit(beta=False))
    batch("host",files,{"version":version,"version_name":validated_version_name(version_name),"host_api":int(contract["host_api"]),
                      "apk_certificate_sha256":CERT,"catalog_sha256":(directory/"catalog-sha256.txt").read_text().strip(),
                      "release_notes":notes,"commit_summaries":summaries})

def publish_host_beta(apk,version,host_api,version_name):
    notes=collect_release_notes()
    summaries=collect_commit_summaries(previous_published_commit(beta=True))
    auto_note=build_auto_beta_note(os.environ.get("GITHUB_SHA","beta"),summaries)
    if auto_note and all(item["id"]!=auto_note["id"] for item in notes):
        notes.append(auto_note)
    batch("host_beta",{"meridian-beta.apk":apk},{"version":version,"version_name":validated_version_name(version_name,True),"host_api":host_api,"apk_certificate_sha256":CERT,"release_notes":notes})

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
    observe=sub.add_parser("observe-beta-promotion");observe.add_argument("before");observe.add_argument("after");observe.add_argument("beta_ref")
    g=sub.add_parser("get");g.add_argument("name");g.add_argument("directory",type=Path)
    cs=sub.add_parser("catalog-snapshot");cs.add_argument("directory",type=Path)
    g=sub.add_parser("catalog-packages");g.add_argument("directory",type=Path);g.add_argument("host_api",type=int)
    h=sub.add_parser("host");h.add_argument("directory",type=Path);h.add_argument("version",type=int);h.add_argument("version_name")
    hb=sub.add_parser("host-beta");hb.add_argument("apk",type=Path);hb.add_argument("version",type=int);hb.add_argument("host_api",type=int);hb.add_argument("version_name")
    d=sub.add_parser("data");d.add_argument("catalog",type=Path);d.add_argument("report",type=Path);d.add_argument("packages",type=Path,nargs="*")
    a=p.parse_args()
    try:
        if a.action=="ready": print("true" if ready() else "false")
        elif a.action=="baseline": print(baseline())
        elif a.action=="observe-beta-promotion": record_beta_promotion(a.before,a.after,a.beta_ref)
        elif a.action=="get": download(a.name,a.directory)
        elif a.action=="catalog-snapshot": catalog_snapshot(a.directory)
        elif a.action=="catalog-packages": catalog_packages(a.directory,a.host_api)
        elif a.action=="host": publish_host(a.directory,a.version,a.version_name)
        elif a.action=="host-beta": publish_host_beta(a.apk,a.version,a.host_api,a.version_name)
        elif a.action=="data": publish_data(a.catalog,a.report,a.packages)
    except HTTPError as error:
        raise SystemExit(f"VPS rejected request: HTTP {error.code}") from None

if __name__=="__main__":
    main()
