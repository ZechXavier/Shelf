#!/usr/bin/env python3
"""Recursively download missing Maven artifacts (jar/aar + pom) into local-repo.

Usage: python3 fetch_deps.py group:artifact:version [group:artifact:version ...]
A module counts as present if its main file exists in m2-repo or local-repo.
Downloads go to local-repo so Gradle (which reads metadata from the first repo
that has the module) finds pom + file together in one place.
"""
import os, subprocess, sys
import xml.etree.ElementTree as ET

M2 = os.path.expanduser("~/workspace/OmniCam-Muse-build/m2-repo")
LOCAL = os.path.expanduser("~/workspace/ios-applibrary-module/local-repo")
MC = "https://repo.maven.apache.org/maven2"
NS = {"m": "http://maven.apache.org/POM/4.0.0"}

def path_for(repo, g, a, v, fname):
    return os.path.join(repo, *g.split("."), a, v, fname)

def have_file(g, a, v, fname):
    return os.path.exists(path_for(M2, g, a, v, fname)) or os.path.exists(path_for(LOCAL, g, a, v, fname))

def dl(url, dest):
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    r = subprocess.run(["curl", "-sf", "--max-time", "120", "-o", dest, url],
                       capture_output=True, text=True)
    if r.returncode != 0:
        print(f"FAIL {url}")
        return False
    print(f"OK   {dest}")
    return True

def fetch_pom(g, a, v):
    """Return local pom path, downloading if needed."""
    pom = path_for(LOCAL, g, a, v, f"{a}-{v}.pom")
    if os.path.exists(pom):
        return pom
    if os.path.exists(path_for(M2, g, a, v, f"{a}-{v}.pom")):
        return path_for(M2, g, a, v, f"{a}-{v}.pom")
    if dl(f"{MC}/{g.replace('.', '/')}/{a}/{v}/{a}-{v}.pom", pom):
        return pom
    return None

def parse_deps(pom_path):
    try:
        root = ET.parse(pom_path).getroot()
    except Exception as e:
        print(f"WARN cannot parse {pom_path}: {e}")
        return []
    props = {}
    for p in root.findall("m:properties/*", NS):
        props[p.tag.split("}")[-1]] = (p.text or "").strip()
    # parent properties (one level) for version placeholders
    parent = root.find("m:parent", NS)
    if parent is not None:
        pg = (parent.findtext("m:groupId", namespaces=NS) or "").strip()
        pa = (parent.findtext("m:artifactId", namespaces=NS) or "").strip()
        pv = (parent.findtext("m:version", namespaces=NS) or "").strip()
        ppom = fetch_pom(pg, pa, pv)
        if ppom:
            try:
                proot = ET.parse(ppom).getroot()
                for p in proot.findall("m:properties/*", NS):
                    props.setdefault(p.tag.split("}")[-1], (p.text or "").strip())
            except Exception:
                pass
    def subst(s):
        if s is None:
            return None
        s = s.strip()
        while "${" in s:
            start = s.index("${") + 2
            end = s.index("}", start)
            key = s[start:end]
            s = s[:start-2] + props.get(key, s[start-2:end+1]) + s[end+1:]
            if key not in props:
                break
        return s
    deps = []
    dep_mgmt = {}
    for d in root.findall("m:dependencyManagement/m:dependencies/m:dependency", NS):
        dg = subst(d.findtext("m:groupId", namespaces=NS))
        da = subst(d.findtext("m:artifactId", namespaces=NS))
        dv = subst(d.findtext("m:version", namespaces=NS))
        if dg and da and dv:
            dep_mgmt[(dg, da)] = dv
    for d in root.findall("m:dependencies/m:dependency", NS):
        scope = (d.findtext("m:scope", namespaces=NS) or "compile").strip()
        optional = (d.findtext("m:optional", namespaces=NS) or "false").strip()
        if scope in ("test", "provided") or optional == "true":
            continue
        dg = subst(d.findtext("m:groupId", namespaces=NS))
        da = subst(d.findtext("m:artifactId", namespaces=NS))
        dv = subst(d.findtext("m:version", namespaces=NS)) or dep_mgmt.get((dg, da))
        typ = (d.findtext("m:type", namespaces=NS) or "jar").strip()
        if dg and da and dv:
            deps.append((dg, da, dv, typ))
    return deps

seen = set()
queue = []
for spec in sys.argv[1:]:
    g, a, v = spec.split(":")
    queue.append((g, a, v, "jar"))

while queue:
    g, a, v, typ = queue.pop(0)
    key = (g, a, v)
    if key in seen:
        continue
    seen.add(key)
    ext = "aar" if typ == "aar" else "jar"
    fname = f"{a}-{v}.{ext}"
    pom = fetch_pom(g, a, v)
    if pom is None:
        print(f"SKIP {g}:{a}:{v} (no pom)")
        continue
    if not have_file(g, a, v, fname):
        dl(f"{MC}/{g.replace('.', '/')}/{a}/{v}/{fname}", path_for(LOCAL, g, a, v, fname))
    for dg, da, dv, dtyp in parse_deps(pom):
        if (dg, da, dv) not in seen:
            queue.append((dg, da, dv, dtyp))
print("done, visited", len(seen))
