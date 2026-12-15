#!/usr/bin/env python3
"""Check every checksum that NEW adds to BASE against the bytes the public repositories serve.

BASE and NEW are gradle/verification-metadata.xml files. Every checksum NEW has that BASE lacks
(sha256, sha512, sha1 or md5, also-trust values included) is checked by downloading its file from
Google's Maven repository, Maven Central or the Gradle Plugin Portal and hashing the bytes. A
Kotlin Multiplatform file whose name differs from its URL is found through the `.module` file's
`files[].url`. Each file is downloaded once, whatever the number of checksums it has.

--additions-only also refuses NEW unless it differs from BASE only by added checksums: both parse,
everything outside <components> (configuration, trusted and ignored keys) is identical, and no
checksum, artifact or component of BASE is missing or changed in NEW.

--offline does the structural part only and downloads nothing.

The first line printed is "new=<checksums> files=<files>". Exit status: 0 when every new checksum
matched (or, with --offline, the structure is accepted), 1 when any checksum did not match or its
file was not found, 2 when the files do not parse or --additions-only refuses NEW.

Standard library only; run it with `python3 -I`.
"""

import argparse
import concurrent.futures as cf
import hashlib
import json
import re
import sys
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET

NS = "https://schema.gradle.org/dependency-verification"
Q = "{%s}" % NS
HASHES = {"sha256": "sha256", "sha512": "sha512", "sha1": "sha1", "md5": "md5"}
REPOS = (
    "https://dl.google.com/dl/android/maven2",
    "https://repo1.maven.org/maven2",
    "https://plugins.gradle.org/m2",
)
SAFE = re.compile(r"^[A-Za-z0-9_.+-]+$")
MODULE_LIMIT = 4_000_000


class Refused(Exception):
    pass


def local(tag):
    return tag[len(Q):] if tag.startswith(Q) else tag


def parse(path):
    try:
        root = ET.parse(path).getroot()
    except (ET.ParseError, OSError) as error:
        raise Refused(f"{path}: not readable XML ({error})")
    if root.tag != Q + "verification-metadata":
        raise Refused(f"{path}: the root is not a Gradle <verification-metadata>")
    return root


def entries(root, path):
    """Every checksum as (group, name, version, artifact, algorithm, value, kind)."""
    found = set()
    components = root.findall(Q + "components")
    if len(components) > 1:
        raise Refused(f"{path}: more than one <components>")
    for component in (components[0] if components else []):
        if local(component.tag) != "component":
            raise Refused(f"{path}: unexpected <{local(component.tag)}> in <components>")
        coords = tuple(component.get(k) or "" for k in ("group", "name", "version"))
        if set(component.attrib) - {"group", "name", "version"}:
            raise Refused(f"{path}: unexpected attributes on component {':'.join(coords)}")
        for artifact in component:
            if local(artifact.tag) != "artifact" or set(artifact.attrib) != {"name"}:
                raise Refused(f"{path}: unexpected <{local(artifact.tag)}> in component {':'.join(coords)}")
            for checksum in artifact:
                algo = local(checksum.tag)
                if algo not in HASHES or set(checksum.attrib) - {"value", "origin", "reason"}:
                    raise Refused(f"{path}: unexpected <{algo}> in {artifact.get('name')}")
                found.add((*coords, artifact.get("name"), algo, checksum.get("value", ""), "value"))
                for extra in checksum:
                    if local(extra.tag) != "also-trust" or set(extra.attrib) != {"value"}:
                        raise Refused(f"{path}: unexpected <{local(extra.tag)}> in {artifact.get('name')}")
                    found.add((*coords, artifact.get("name"), algo, extra.get("value", ""), "also-trust"))
    return found


def outside_components(root):
    copy = ET.fromstring(ET.tostring(root))
    for components in copy.findall(Q + "components"):
        copy.remove(components)
    return ET.canonicalize(ET.tostring(copy, encoding="unicode"), strip_text=True)


def fetch(url, keep, tries=3):
    """(digests by algorithm, the body when keep and small) or None when the URL is not there.
    A network error is retried; after the last try it propagates, and the file counts as ERROR."""
    for attempt in range(tries):
        try:
            return fetch_once(url, keep)
        except urllib.error.HTTPError as error:
            if error.code < 500 or attempt == tries - 1:
                raise
        except OSError:
            if attempt == tries - 1:
                raise
        time.sleep(5 * (attempt + 1))


def fetch_once(url, keep):
    request = urllib.request.Request(url, headers={"User-Agent": "verify-new-checksums"})
    try:
        with urllib.request.urlopen(request, timeout=180) as response:
            digests = {algo: hashlib.new(name) for algo, name in HASHES.items()}
            body = bytearray()
            for chunk in iter(lambda: response.read(1 << 16), b""):
                for digest in digests.values():
                    digest.update(chunk)
                if keep and len(body) <= MODULE_LIMIT:
                    body += chunk
            return {algo: d.hexdigest() for algo, d in digests.items()}, bytes(body)
    except urllib.error.HTTPError as error:
        if error.code in (403, 404, 410):
            return None
        raise


def matches(digests, wanted):
    return all(digests[algo] == value for algo, value in wanted)


def check(item):
    try:
        return locate(item)
    except (OSError, ValueError) as error:  # network trouble: never counted as a match
        return f"ERROR({type(error).__name__})", "-", item


def locate(item):
    (group, name, version, artifact), wanted = item
    if not all(SAFE.match(part) and ".." not in part for part in (group, name, version, artifact)):
        return "UNSAFE", "-", item
    seen = False
    for repo in REPOS:
        base = f"{repo}/{group.replace('.', '/')}/{name}/{version}"
        direct = fetch(f"{base}/{artifact}", False)
        if direct:
            seen = True
            if matches(direct[0], wanted):
                return "OK", "direct", item
            continue
        module = fetch(f"{base}/{name}-{version}.module", True)
        if not module:
            continue
        try:
            variants = json.loads(module[1]).get("variants", [])
        except ValueError:
            continue
        for variant in variants:
            for file in variant.get("files", []):
                url = file.get("url", "")
                if file.get("name") != artifact or not SAFE.match(url) or ".." in url:
                    continue
                found = fetch(f"{base}/{url}", False)
                if found:
                    seen = True
                    if matches(found[0], wanted):
                        return "OK", "via .module", item
    return ("MISMATCH" if seen else "NOTFOUND"), "-", item


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("base")
    parser.add_argument("new")
    parser.add_argument("--additions-only", action="store_true")
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--jobs", type=int, default=8)
    args = parser.parse_args()
    try:
        base_root, new_root = parse(args.base), parse(args.new)
        base, new = entries(base_root, args.base), entries(new_root, args.new)
        added = new - base
        if args.additions_only:
            if outside_components(base_root) != outside_components(new_root):
                raise Refused("something outside <components> changed (configuration, trusted or ignored keys)")
            removed = sorted(base - new)
            if removed:
                shown = "; ".join(f"{e[0]}:{e[1]}:{e[2]} {e[3]} {e[4]}" for e in removed[:5])
                raise Refused(f"{len(removed)} checksum(s) removed or changed, e.g. {shown}")
    except Refused as refusal:
        print("new=? files=?")
        print(f"REFUSED {refusal}")
        return 2
    files = {}
    for group, name, version, artifact, algo, value, _ in added:
        files.setdefault((group, name, version, artifact), set()).add((algo, value))
    print(f"new={len(added)} files={len(files)}")
    if args.offline or not files:
        return 0
    with cf.ThreadPoolExecutor(max(1, args.jobs)) as pool:
        results = list(pool.map(check, sorted(files.items())))
    counts = {}
    for status, how, _ in results:
        key = status if how == "-" else f"{status} {how}"
        counts[key] = counts.get(key, 0) + 1
    print("result: " + ", ".join(f"{k}={v}" for k, v in sorted(counts.items())))
    for status, _, ((group, name, version, artifact), _) in results:
        if status != "OK":
            print(f"{status} {group}:{name}:{version} {artifact}")
    return 0 if all(status == "OK" for status, _, _ in results) else 1


if __name__ == "__main__":
    sys.exit(main())
