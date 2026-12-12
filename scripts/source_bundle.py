#!/usr/bin/env python3
"""Export a deterministic source ZIP from a clean Git tree; runtime data stays out."""
import argparse
import hashlib
import io
import json
import subprocess
import xml.etree.ElementTree as ET
from collections import Counter
from pathlib import Path, PurePosixPath
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[1]
ALLOWED = {
    ".gitattributes", ".gitignore", ".mvn/wrapper/maven-wrapper.properties",
    "LICENSE", "README.md", "HowToSetUp.md", "Update.md", "BUILD.md",
    "mvnw", "mvnw.cmd", "pom.xml", "scripts/check_runtime.py",
    "scripts/runtime-files.sha256", "scripts/source_bundle.py",
    "LocalArknights_rootlocation/login.html", "LocalArknights_rootlocation/register.html",
    "LocalArknights_rootlocation/user-center.html",
    "src/main/resources/application.properties", "src/main/resources/log4j2.xml",
    "src/test/resources/isolated-runtime/config.json", "src/test/resources/log4j2-test.xml",
}


def git(*args, **kwargs):
    return subprocess.check_output(["git", "-C", str(ROOT), *args], **kwargs)


def selected(name):
    return name in ALLOWED or (name.startswith(("src/main/java/", "src/test/java/"))
                               and name.endswith(".java"))


def category(name):
    if "/logs/" in "/" + name or name.endswith((".log", ".err")):
        return "logs"
    if name.endswith(".jar"):
        return "prebuilt_jar"
    if name in {"config.json", "LocalArknights_rootlocation/config.json"}:
        return "runtime_config"
    if name.startswith("LocalArknights_rootlocation/data/"):
        return "runtime_data"
    if name.startswith("images/"):
        return "images"
    if name == "api_paths_raw.txt":
        return "raw_api_inventory"
    raise ValueError(f"Review this new path before packaging: {name}")


def collect(tree):
    paths, omitted = {}, Counter()
    for row in git("ls-tree", "-rz", tree).split(b"\0"):
        if not row:
            continue
        header, path = row.decode("utf-8").split("\t", 1)
        mode, kind, obj = header.split()
        if not selected(path):
            omitted[category(path)] += 1
            continue
        if (mode not in ("100644", "100755") or kind != "blob" or ".." in PurePosixPath(path).parts
                or "\\" in path or ":" in path):
            raise ValueError(f"Unexpected source entry: {path}")
        paths[path] = (int(mode, 8), obj)
    if ALLOWED.difference(paths):
        raise ValueError(f"Missing source files: {sorted(ALLOWED.difference(paths))}")

    # Read only the source blobs. No line-ending conversions or untracked local files.
    queries = "".join(obj + "\n" for _, obj in paths.values()).encode("ascii")
    stream = io.BytesIO(git("cat-file", "--batch", input=queries))
    files = {}
    for name, (mode, obj) in paths.items():
        oid, kind, size = stream.readline().decode("ascii").split()
        content = stream.read(int(size))
        if oid != obj or kind != "blob" or len(content) != int(size) or stream.read(1) != b"\n":
            raise ValueError(f"Error reading Git blob: {name}")
        if b"\0" in content:
            raise ValueError(f"Unexpected binary: {name}")
        content.decode("utf-8")
        files[name] = (mode, content)
    return files, omitted


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output_dir", type=Path, help="Output directory, preferably outside the worktree")
    args = parser.parse_args()
    if git("status", "--porcelain", "-z", "--untracked-files=normal"):
        raise SystemExit("Commit or move your local changes before exporting the source tree.")
    tree = git("rev-parse", "HEAD^{tree}").decode("ascii").strip()
    files, omitted = collect(tree)
    version = ET.fromstring(files["pom.xml"][1]).findtext("{*}version")
    if not version or any(c not in "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789.-_" for c in version):
        raise ValueError("Unsafe or missing project version")
    stem = f"Arknights_Server-{version}-source"
    manifest = {"git_tree": tree, "version": version, "omitted": dict(omitted),
                "sha256": {name: hashlib.sha256(content).hexdigest() for name, (_, content) in files.items()}}
    files["SOURCE_MANIFEST.json"] = (0o100644, (json.dumps(manifest, indent=2, sort_keys=True) + "\n").encode())
    args.output_dir.mkdir(exist_ok=True, parents=True)
    result = args.output_dir / (stem + ".zip")
    with ZipFile(result, "x") as archive:
        for name, (mode, data) in sorted(files.items()):
            entry = ZipInfo(stem + "/" + name, date_time=(1980, 1, 1, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = mode << 16
            archive.writestr(entry, data, compress_type=ZIP_DEFLATED, compresslevel=9)
    with ZipFile(result) as archive:
        if archive.testzip() is not None or len(archive.infolist()) != len(files):
            raise ValueError("Bad archive")
        for name, (_, data) in files.items():
            if archive.read(stem + "/" + name) != data:
                raise ValueError(f"Verification failed: {name}")
    print(f"{len(files)-1} source/build files plus manifest; excluded by category: {dict(omitted)}")
    print(hashlib.sha256(result.read_bytes()).hexdigest(), result)


if __name__ == "__main__":
    main()
