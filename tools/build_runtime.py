#!/usr/bin/env python3
"""
Packs Node.js for Android (with full ICU) into a zip that the app unpacks on first run.

Source: the official Termux package repository (aarch64). Termux builds Node.js against the
system ICU, so regular expressions with \\p{...}, Intl and other things modern tools need work.
The libraries are collected by following the ELF "NEEDED" entries starting at the node binary,
so only what node really loads ends up in the zip.

Usage: build_runtime.py <output.zip>
"""
import gzip
import lzma
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.request
import zipfile

BASE = "https://packages.termux.dev/apt/termux-main/"
INDEX = BASE + "dists/stable/main/binary-aarch64/Packages"
ROOT_PACKAGES = ["nodejs-lts", "nodejs"]  # first one found wins
PREFIX = "data/data/com.termux/files/usr"
# Provided by Android itself, never shipped.
SYSTEM_LIBS = {"libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so", "libstdc++.so", "libz.so"}
# Packages whose dependencies are irrelevant for running node.
SKIP = {"termux-tools", "termux-exec", "termux-core", "termux-am", "termux-licenses", "termux-keyring",
        "bash", "dash", "coreutils", "busybox", "apt", "dpkg", "ca-certificates", "command-not-found"}


def fetch(url, retries=4):
    last = None
    for attempt in range(retries):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "react-dist-builder-ci"})
            with urllib.request.urlopen(req, timeout=120) as resp:
                return resp.read()
        except Exception as exc:  # noqa: BLE001
            last = exc
            print(f"  fetch failed ({exc}), retry {attempt + 1}/{retries}", flush=True)
            time.sleep(3 * (attempt + 1))
    raise RuntimeError(f"cannot download {url}: {last}")


def load_index():
    for suffix, opener in ((".xz", lzma.decompress), (".gz", gzip.decompress), ("", lambda b: b)):
        try:
            data = opener(fetch(INDEX + suffix))
            print(f"Package index loaded from {INDEX + suffix}", flush=True)
            return data.decode("utf-8", "replace")
        except Exception as exc:  # noqa: BLE001
            print(f"index {suffix or 'plain'} not usable: {exc}", flush=True)
    raise RuntimeError("could not load the Termux package index")


def parse_index(text):
    pkgs = {}
    for block in re.split(r"\n\s*\n", text):
        fields, key = {}, None
        for line in block.splitlines():
            if line[:1] in (" ", "\t"):
                if key:
                    fields[key] += "\n" + line.strip()
            elif ":" in line:
                key, _, value = line.partition(":")
                fields[key] = value.strip()
        if "Package" in fields:
            pkgs[fields["Package"]] = fields
    return pkgs


def deps_of(pkgs, name):
    result = []
    for item in pkgs[name].get("Depends", "").split(","):
        for alt in item.split("|"):
            alt = re.sub(r"\(.*?\)", "", alt).strip()
            if alt and alt in pkgs:
                result.append(alt)
                break
    return result


def resolve(pkgs):
    root = next((p for p in ROOT_PACKAGES if p in pkgs), None)
    if root is None:
        raise RuntimeError("no nodejs package in the index")
    order, seen, queue = [], set(), [root]
    while queue:
        name = queue.pop(0)
        if name in seen or name in SKIP:
            continue
        seen.add(name)
        order.append(name)
        queue.extend(deps_of(pkgs, name))
    return root, order


def needed(path):
    out = subprocess.run(["readelf", "-d", path], capture_output=True, text=True, check=True).stdout
    return re.findall(r"Shared library: \[(.+?)\]", out)


def main():
    out_zip = sys.argv[1]
    work = tempfile.mkdtemp(prefix="termux-node-")
    stage = os.path.join(work, "stage")
    os.makedirs(stage)

    pkgs = parse_index(load_index())
    root, order = resolve(pkgs)
    print(f"Root package: {root} {pkgs[root].get('Version')}")
    print("Packages to fetch:", ", ".join(f"{n} {pkgs[n].get('Version')}" for n in order), flush=True)

    for name in order:
        filename = pkgs[name]["Filename"]
        deb = os.path.join(work, os.path.basename(filename))
        with open(deb, "wb") as fh:
            fh.write(fetch(BASE + filename))
        subprocess.run(["dpkg-deb", "-x", deb, stage], check=True)
        os.remove(deb)

    prefix = os.path.join(stage, PREFIX)
    node = os.path.join(prefix, "bin", "node")
    if not os.path.isfile(node):
        raise RuntimeError(f"{node} not found after extracting packages")

    # name (including symlink names) -> real file
    libmap = {}
    libdir = os.path.join(prefix, "lib")
    for entry in os.listdir(libdir):
        full = os.path.join(libdir, entry)
        if ".so" in entry and os.path.exists(full):
            libmap[entry] = os.path.realpath(full)

    rt = os.path.join(work, "rt")
    os.makedirs(os.path.join(rt, "bin"))
    os.makedirs(os.path.join(rt, "lib"))
    shutil.copy2(node, os.path.join(rt, "bin", "node"))

    unresolved, seen, queue = set(), set(), needed(node)
    while queue:
        lib = queue.pop()
        if lib in seen:
            continue
        seen.add(lib)
        real = libmap.get(lib)
        if real is None:
            unresolved.add(lib)
            continue
        shutil.copy2(real, os.path.join(rt, "lib", lib))
        queue.extend(needed(real))

    bad = sorted(l for l in unresolved if l not in SYSTEM_LIBS)
    print("Libraries bundled:", ", ".join(sorted(os.listdir(os.path.join(rt, "lib")))))
    print("Provided by Android:", ", ".join(sorted(unresolved - set(bad))) or "-")
    if bad:
        print("WARNING: not found anywhere:", ", ".join(bad))

    with open(os.path.join(rt, "VERSION"), "w") as fh:
        fh.write(f"{root} {pkgs[root].get('Version')}\n")

    os.makedirs(os.path.dirname(os.path.abspath(out_zip)), exist_ok=True)
    with zipfile.ZipFile(out_zip, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
        for folder, _, files in os.walk(rt):
            for f in files:
                full = os.path.join(folder, f)
                zf.write(full, os.path.relpath(full, rt))
    size = os.path.getsize(out_zip) / 1048576
    raw = sum(os.path.getsize(os.path.join(d, f)) for d, _, fs in os.walk(rt) for f in fs) / 1048576
    print(f"Wrote {out_zip}: {size:.1f} MB zipped, {raw:.1f} MB unpacked")
    shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    main()
