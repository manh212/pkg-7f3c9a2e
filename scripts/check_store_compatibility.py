import argparse
import hashlib
import json
from pathlib import Path
import re
import struct
import tempfile
import urllib.request
import zipfile

import check_plugin_host_abi as abi


HOST_PREFIXES = ("Lcom/google/android/accessibility/", "Lcom/google/android/libraries/accessibility/", "Lio/meridian/")


def class_hierarchy(data):
    count = struct.unpack_from(">H", data, 8)[0]
    pos, index, strings, classes = 10, 1, {}, {}
    sizes = {3: 4, 4: 4, 8: 2, 9: 4, 10: 4, 11: 4, 12: 4, 15: 3, 16: 2, 17: 4, 18: 4, 19: 2, 20: 2}
    while index < count:
        tag = data[pos]
        pos += 1
        if tag == 1:
            length = struct.unpack_from(">H", data, pos)[0]
            pos += 2
            strings[index] = data[pos:pos + length].decode("utf-8", errors="replace")
            pos += length
        elif tag == 7:
            classes[index] = struct.unpack_from(">H", data, pos)[0]
            pos += 2
        elif tag in (5, 6):
            pos += 8
            index += 1
        else:
            pos += sizes[tag]
        index += 1
    _, own, parent, number = struct.unpack_from(">HHHH", data, pos)
    interfaces = struct.unpack_from(">" + "H" * number, data, pos + 8)
    descriptor = lambda value: "L" + strings[classes[value]] + ";" if value else None
    return descriptor(own), (descriptor(parent), [descriptor(value) for value in interfaces])


def platform_index(path):
    classes, fields, methods = {}, set(), set()
    with zipfile.ZipFile(path) as archive:
        for name in archive.namelist():
            if not name.endswith(".class"):
                continue
            data = archive.read(name)
            owner, hierarchy = class_hierarchy(data)
            classes[owner] = hierarchy
            _, declared_fields, declared_methods = abi.parse_class_public_members(data)
            fields.update((owner, *item) for item in declared_fields)
            methods.update((owner, *item) for item in declared_methods)
    return classes, fields, methods


def archive_index(path):
    classes, fields, methods, types, field_refs, method_refs, callers = {}, set(), set(), set(), set(), set(), {}
    with zipfile.ZipFile(path) as archive:
        names = [name for name in archive.namelist() if re.fullmatch(r"classes(?:\d+)?\.dex", name)]
        for name in names:
            dc, df, dm, dt, dfr, dmr, call_refs = abi.parse_dex(archive.read(name), with_references=True)
            callers.update(call_refs)
            classes.update(dc)
            fields.update(df)
            methods.update(dm)
            types.update(dt)
            field_refs.update(dfr)
            method_refs.update(dmr)
    return (classes, fields, methods), (types, field_refs, method_refs, callers), len(names)


def resolves(member, classes, declared):
    owner, name, signature = member
    pending, visited = [owner], set()
    while pending:
        current = pending.pop()
        if current in visited:
            continue
        visited.add(current)
        if (current, name, signature) in declared:
            return True
        if current == "Ljava/lang/invoke/MethodHandle;" and name in ("invoke", "invokeExact"):
            if (current, name, "([Ljava/lang/Object;)Ljava/lang/Object;") in declared:
                return True
        if name == "<init>":
            continue
        parent, interfaces = classes.get(current, (None, []))
        if parent:
            pending.append(parent)
        pending.extend(interfaces)
    return False


def shadowed_base_conflicts(plugin_classes, shadowed, callers, active):
    duplicates = plugin_classes.keys() & shadowed
    if not duplicates:
        return []
    conflicts = set()
    for caller in active:
        if caller not in callers:
            continue
        types, fields, methods = callers[caller]
        members = fields | methods
        receivers = {owner for owner, _, _ in members if owner in plugin_classes and owner not in shadowed}
        if not receivers:
            continue
        used = {name.lstrip("[") for name in types}
        for owner, _, signature in members:
            used.add(owner)
            used.update(re.findall(r"L[^;]+;", signature))
        for duplicate in used & duplicates:
            current, visited = duplicate, set()
            while current in plugin_classes and current not in visited:
                visited.add(current)
                current = plugin_classes[current][0]
                if current in receivers:
                    conflicts.add(f"shadowed class {duplicate} loses plugin superclass {current} used by {caller}")
                    break
    return sorted(conflicts)


def missing_references(host, platform, plugin, references, child_first=(), child_only=(), contract=None, statistics=None, roots=None):
    preferred = {owner for owner in plugin[0] if owner.startswith(child_first + child_only)}
    hidden = {owner for owner in host[0] if owner.startswith(child_only)} | preferred
    host = ({owner: hierarchy for owner, hierarchy in host[0].items() if owner not in hidden},
            {item for item in host[1] if item[0] not in hidden},
            {item for item in host[2] if item[0] not in hidden})
    classes = {**plugin[0], **host[0], **platform[0]}
    shadowed = set(host[0]) | set(platform[0])
    fields = platform[1] | {item for item in plugin[1] if item[0] not in shadowed} | {item for item in host[1] if item[0] not in platform[0]}
    methods = platform[2] | {item for item in plugin[2] if item[0] not in shadowed} | {item for item in host[2] if item[0] not in platform[0]}
    types, field_refs, method_refs = references[:3]
    active = set(plugin[0]) - set(host[0]) - set(platform[0])
    available = len(active)
    if roots is not None and len(references) == 4:
        loadable = active
        pending = list(active.intersection(roots))
        active = set()
        while pending:
            owner = pending.pop()
            if owner in active:
                continue
            active.add(owner)
            refs = references[3].get(owner, (set(), set(), set()))
            related = set(refs[0]) | {item[0] for item in refs[1] | refs[2]}
            for _, _, signature in refs[1] | refs[2]:
                related.update(re.findall(r"L[^;]+;", signature))
            parent, interfaces = plugin[0][owner]
            related.update(interfaces)
            if parent:
                related.add(parent)
            pending.extend(value.lstrip("[") for value in related
                           if value.lstrip("[") in loadable and value.lstrip("[") not in active)
    if statistics is not None:
        statistics.update(loaded_plugin_classes=len(active), unreferenced_plugin_classes=available - len(active))
    if len(references) == 4:
        types, field_refs, method_refs = set(), set(), set()
        for owner, items in references[3].items():
            if owner in active:
                types.update(items[0])
                field_refs.update(items[1])
                method_refs.update(items[2])
    types = set(types)
    for _, _, signature in field_refs | method_refs:
        types.update(re.findall(r"L[^;]+;", signature))
    if contract is not None:
        def shared(owner):
            owner = owner.lstrip("[")
            pending, seen = [owner], set()
            while pending:
                current = pending.pop()
                if current in seen:
                    continue
                seen.add(current)
                if current in contract or current in host[0] or current.startswith(HOST_PREFIXES):
                    return True
                parent, interfaces = plugin[0].get(current, (None, []))
                if parent:
                    pending.append(parent)
                pending.extend(interfaces)
            return False
        original_fields, original_methods = len(field_refs), len(method_refs)
        field_refs = {item for item in field_refs if shared(item[0])}
        method_refs = {item for item in method_refs if shared(item[0])}
        types = {item for item in types if shared(item)}
        if statistics is not None:
            statistics.update(checked_fields=len(field_refs), checked_methods=len(method_refs),
                              external_fields=original_fields - len(field_refs),
                              external_methods=original_methods - len(method_refs))
    required = {value.lstrip("[") for value in types if value.lstrip("[").startswith(HOST_PREFIXES)
                or (contract is not None and value.lstrip("[") in contract)}
    required.update(owner for owner, _, _ in field_refs | method_refs)
    for owner in active:
        parent, interfaces = plugin[0][owner]
        if parent and (contract is None or shared(parent)):
            required.add(parent)
        required.update(value for value in interfaces if contract is None or shared(value))
    missing = shadowed_base_conflicts(plugin[0], shadowed, references[3], active) if len(references) == 4 else []
    for owner in sorted(required):
        if owner.startswith("["):
            continue
        if owner not in classes:
            missing.append("class " + owner)
    for kind, items, declared in (("field", field_refs, fields), ("method", method_refs, methods)):
        for member in sorted(items):
            owner, name, signature = member
            if owner.startswith("["):
                if name == "clone" and signature.startswith("()"):
                    continue
                member = ("Ljava/lang/Object;", name, signature)
            if not resolves(member, classes, declared):
                missing.append(f"{kind} {owner}->{name}{signature}")
    return missing



def missing_interface_implementations(host_classes, host_abstract_methods, plugin_classes, plugin_concrete_classes, concrete_methods, active_classes=None):
    """Detect concrete plugin classes implementing host interfaces without matching method descriptors (AbstractMethodError)."""
    all_classes = {**plugin_classes, **host_classes}
    host_ifaces_methods = {}
    for owner, name, signature in host_abstract_methods:
        if owner.startswith(HOST_PREFIXES):
            host_ifaces_methods.setdefault(owner, set()).add((name, signature))
    if not host_ifaces_methods:
        return []
    candidates = plugin_concrete_classes if active_classes is None else (plugin_concrete_classes & set(active_classes))
    missing = []
    for cls in sorted(candidates):
        # Collect all transitive host interfaces implemented by cls
        ifaces, seen, pending = set(), set(), [cls]
        while pending:
            cur = pending.pop()
            if cur in seen:
                continue
            seen.add(cur)
            parent, direct_ifaces = all_classes.get(cur, (None, []))
            if parent:
                pending.append(parent)
            for iface in direct_ifaces:
                ifaces.add(iface)
                pending.append(iface)
        host_ifaces = sorted(i for i in ifaces if i in host_ifaces_methods)
        if not host_ifaces:
            continue
        # Collect concrete methods on cls and its superclass chain
        implemented = set()
        cur = cls
        chain_seen = set()
        while cur and cur not in chain_seen:
            chain_seen.add(cur)
            for name, sig in concrete_methods.get(cur, ()):
                implemented.add((name, sig))
            cur = all_classes.get(cur, (None, []))[0]
        for iface in host_ifaces:
            for name, sig in sorted(host_ifaces_methods[iface]):
                if (name, sig) not in implemented:
                    missing.append(f"unimplemented {cls} missing {iface}->{name}{sig}")
    return missing


def file_hash(path):
    with path.open("rb") as data:
        return hashlib.file_digest(data, "sha256").hexdigest()


def loader_prefixes(plugin_id):
    child_first = ()
    if plugin_id == "meridian_radio":
        child_first += ("Landroidx/media3/",)
    if plugin_id in ("guided_photo", "offline_translation"):
        child_first += ("Lcom/google/mlkit/", "Lcom/google/android/gms/", "Lcom/google/firebase/",
                        "Lcom/google/android/datatransport/", "Landroidx/activity/",
                        "Landroidx/collection/", "Landroidx/core/graphics/drawable/")
    if plugin_id in ("guided_photo", "object_finder"):
        child_first += ("Lcom/google/protobuf/",)
    if plugin_id == "local_llm":
        child_first += ("Lkotlinx/coroutines/",)
    child_only = ("Lcom/google/android/libraries/assistant/soda/",) if plugin_id == "offline_dictation" else ()
    return child_first, child_only


def verify_package(path, host, platform, host_api, checksum=None, contract=None, seeds=None):
    if checksum and file_hash(path) != checksum:
        raise ValueError(f"Package checksum mismatch: {path.name}")
    with zipfile.ZipFile(path) as archive:
        manifest = json.loads(archive.read("manifest.json"))
    if int(manifest.get("minHostApi", 1)) > host_api:
        raise ValueError(f"{manifest['id']} requires a newer host API")
    plugin, references, dex_count = archive_index(path)
    if seeds is not None:
        seeds.update(dependency_seeds(plugin, references))
    if manifest.get("dex") and dex_count == 0:
        raise ValueError(f"{manifest['id']} has no declared DEX")
    child_first, child_only = loader_prefixes(manifest["id"])
    entries = [manifest.get(key) for key in ("entryClass", "menuProviderClass", "diagnosticsClass")]
    entries.extend(item.get("actionClass") for item in manifest.get("commands", []))
    prefixes = list(HOST_PREFIXES)
    prefixes.extend("L" + value.rsplit(".", 1)[0].replace(".", "/") + "/" for value in entries if value and "." in value)
    prefixes.extend("L" + value.replace(".", "/") for value in manifest.get("packagePrefixes", []) if value)
    if manifest["id"] == "braille_keyboard":
        prefixes.append("Lcom/Braille/")
    roots = {owner for owner in plugin[0] if owner.startswith(tuple(prefixes))}
    statistics = {}
    missing = missing_references(host, platform, plugin, references, child_first, child_only, contract, statistics,
                                 roots if roots else None)
    return {"id": manifest["id"], "version": manifest["versionCode"],
            "min_host_api": int(manifest.get("minHostApi", 1)), "dex_files": dex_count,
            "dex_pool_fields": len(references[1]), "dex_pool_methods": len(references[2]),
            "scope": "host_contract_and_shared_apk_symbols", **statistics, "missing": missing}


def canonical(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode("utf-8")


def sha(value):
    return hashlib.sha256(value).hexdigest()


def class_key(name):
    return sha(name.encode("utf-8"))


def dependency_seeds(plugin, references):
    names = {"Ljava/lang/Object;", *plugin[0], *references[0]}
    members = set(plugin[1]) | set(plugin[2]) | set(references[1]) | set(references[2])
    if len(references) == 4:
        for caller, (types, fields, methods) in references[3].items():
            names.add(caller)
            names.update(types)
            members.update(fields)
            members.update(methods)
    for parent, interfaces in plugin[0].values():
        if parent:
            names.add(parent)
        names.update(interfaces)
    for owner, _, signature in members:
        names.add(owner)
        names.update(re.findall(r"L[^;]+;", signature))
    return {class_key(name.lstrip("[")) for name in names if name.lstrip("[").startswith("L")}


class HostSurface:
    def __init__(self, host, platform, contract):
        fields, methods = {}, {}
        for owner, name, signature in host[1]:
            fields.setdefault(owner, []).append((name, signature))
        for owner, name, signature in host[2]:
            methods.setdefault(owner, []).append((name, signature))
        self.host = {}
        self.parents = {}
        self.contract = {class_key(name) for name in contract}
        for owner, hierarchy in host[0].items():
            self.host[class_key(owner)] = sha(canonical([
                hierarchy, sorted(fields.get(owner, [])), sorted(methods.get(owner, []))
            ]))
        for index in (host[0], platform[0]):
            for owner, (parent, interfaces) in index.items():
                relatives = ([parent] if parent else []) + list(interfaces)
                self.parents.setdefault(class_key(owner), set()).update(class_key(x) for x in relatives)
        for owner in set(fields) | set(methods):
            key = class_key(owner)
            if key not in self.host:
                self.host[key] = sha(canonical([None, sorted(fields.get(owner, [])), sorted(methods.get(owner, []))]))

    def fingerprint(self, seeds):
        visited, pending = set(), list(seeds)
        while pending:
            key = pending.pop()
            if key in visited:
                continue
            visited.add(key)
            pending.extend(self.parents.get(key, ()))
        return sha(canonical([[key, self.host.get(key), key in self.contract] for key in sorted(visited)]))


def validator_hash():
    root = Path(__file__).resolve().parent
    names = ("check_store_compatibility.py", "check_plugin_host_abi.py", "dex_references.py", "export_plugin_host_stubs.py")
    return sha(canonical([(name, file_hash(root / name)) for name in names]))


def package_key(identifier, release):
    checksum, size, version = release["sha256"], release["bytes"], release["versionCode"]
    min_api = release.get("minHostApi", 1)
    if (not isinstance(checksum, str) or not re.fullmatch(r"[a-f0-9]{64}", checksum)
            or type(size) is not int or not 0 < size <= 700*1024**2
            or type(version) is not int or version < 1 or type(min_api) is not int or min_api < 1):
        raise ValueError("Invalid package catalog metadata")
    return {"id": identifier, "version": version, "min_host_api": min_api, "sha256": checksum, "bytes": size}


def read_proof(directory, key, validator, platform_hash, surface):
    if directory is None:
        return None
    path = directory / (key["sha256"] + ".json")
    try:
        if path.is_symlink() or path.stat().st_size > 16*1024**2:
            return None
        proof = json.loads(path.read_text())
        if (proof["format"] != 1 or proof["package"] != key or proof["validator"] != validator
                or proof["platform"] != platform_hash):
            return None
        seeds = proof["seeds"]
        if (not isinstance(seeds, list) or not seeds or len(seeds) > 200000
                or any(not isinstance(x, str) or not re.fullmatch(r"[a-f0-9]{64}", x) for x in seeds)):
            return None
        if proof["surface"] != surface.fingerprint(seeds):
            return None
        result = proof["result"]
        if (result["id"] != key["id"] or result["version"] != key["version"]
                or result["min_host_api"] != key["min_host_api"] or result["missing"] != []):
            return None
        return {**result, "compatibility_cache": "reused"}
    except (OSError, ValueError, KeyError, TypeError):
        return None


def write_proof(directory, key, validator, platform_hash, surface, seeds, result):
    if directory is None or result["missing"]:
        return
    directory.mkdir(parents=True, exist_ok=True)
    proof = {"format": 1, "package": key, "validator": validator, "platform": platform_hash,
             "seeds": sorted(seeds), "surface": surface.fingerprint(seeds), "result": result}
    data = canonical(proof)
    if len(data) > 16*1024**2:
        return
    target = directory / (key["sha256"] + ".json")
    with tempfile.NamedTemporaryFile(dir=directory, delete=False) as file:
        path = Path(file.name)
        try:
            file.write(data)
            file.close()
            path.replace(target)
        finally:
            path.unlink(missing_ok=True)


def fetch(url, path):
    import time
    import urllib.error
    request = urllib.request.Request(url, headers={"User-Agent": "Meridian-Compatibility-CI"})
    for attempt in range(3):
        try:
            with urllib.request.urlopen(request, timeout=120) as response, path.open("wb") as output:
                while chunk := response.read(1024 * 1024):
                    output.write(chunk)
            return
        except urllib.error.HTTPError as err:
            if err.code in (404, 429, 500, 502, 503, 504) and attempt < 2:
                time.sleep(3 * (attempt + 1))
                continue
            raise
        except urllib.error.URLError:
            if attempt < 2:
                time.sleep(3 * (attempt + 1))
                continue
            raise


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--android-jar", type=Path, required=True)
    parser.add_argument("--host-api", type=int, required=True)
    parser.add_argument("--stubs", type=Path, required=True)
    parser.add_argument("--catalog", type=Path)
    parser.add_argument("--package-base")
    parser.add_argument("--vps", action="store_true")
    parser.add_argument("--proof-cache", type=Path)
    parser.add_argument("--packages", type=Path, nargs="*", default=[])
    parser.add_argument("--report", type=Path, required=True)
    args = parser.parse_args()
    if not args.catalog and not args.packages:
        parser.error("A catalog or built packages are required")
    host, _, _ = archive_index(args.apk)
    platform = platform_index(args.android_jar)
    with zipfile.ZipFile(args.stubs) as archive:
        contract = {"L" + name[:-6] + ";" for name in archive.namelist() if name.endswith(".class")}
    surface = HostSurface(host, platform, contract) if args.proof_cache else None
    validator = validator_hash() if args.proof_cache else None
    platform_hash = file_hash(args.android_jar) if args.proof_cache else None
    results, excluded, failures = [], [], []
    try:
        with tempfile.TemporaryDirectory(prefix="meridian-compat-") as temp:
            if args.catalog:
                catalog = json.loads(args.catalog.read_text())
                if catalog.get("schema") != 2 or not (args.package_base or args.vps):
                    raise ValueError("A schema-2 catalog and package base are required")
                for identifier, release in catalog["plugins"].items():
                    if int(release.get("minHostApi", 1)) > args.host_api:
                        excluded.append({"id": identifier, "reason": "requires_newer_host"})
                        continue
                    name = release.get("fileName", f"{identifier}-{release['versionCode']}.mpk")
                    if not re.fullmatch(r"[A-Za-z0-9._-]+\.mpk", name):
                        raise ValueError("Invalid package filename")
                    key = package_key(identifier, release)
                    result = read_proof(args.proof_cache, key, validator, platform_hash, surface)
                    if result is None:
                        path = Path(temp) / name
                        if args.vps:
                            from vps_ci import download
                            download(name, Path(temp), key["sha256"], key["bytes"])
                        else:
                            fetch(args.package_base.rstrip("/") + "/" + name, path)
                        if path.stat().st_size != key["bytes"]:
                            raise ValueError("Package size mismatch")
                        seeds = set()
                        result = verify_package(path, host, platform, args.host_api, key["sha256"], contract, seeds)
                        if (result["id"] != identifier or result["version"] != key["version"]
                                or result["min_host_api"] != key["min_host_api"]):
                            raise ValueError("Catalog and package identity mismatch")
                        write_proof(args.proof_cache, key, validator, platform_hash, surface, seeds, result)
                        result["compatibility_cache"] = "verified"
                        path.unlink()
                    results.append(result)
                    print(f"{identifier}: {len(result['missing'])} incompatible references ({result['compatibility_cache']})", flush=True)
            for path in args.packages:
                results.append(verify_package(path, host, platform, args.host_api, contract=contract))
            if not results:
                raise ValueError("No compatible packages were verified")
    except Exception as error:
        failures.append(str(error))
    args.report.write_text(json.dumps({"apk_sha256": file_hash(args.apk),
                                      "packages": results, "excluded": excluded, "failures": failures}, indent=2))
    broken = [result for result in results if result["missing"]]
    if failures or broken:
        for result in broken:
            print(result["id"] + ":\n" + "\n".join(result["missing"][:80]))
        raise SystemExit("Store compatibility check failed: " + "; ".join(failures))
    print(f"Verified {len(results)} packages against the packaged APK; "
          f"{sum(r.get('compatibility_cache') == 'reused' for r in results)} reused compatible results")


if __name__ == "__main__":
    main()
