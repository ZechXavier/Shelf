"""Verify audited ColorOS palette/search resources in known Launcher APKs offline."""
import argparse
import hashlib
import re
import subprocess
from pathlib import Path

FIRMWARE = {
    170030012: "af89139f18857f5c9e130cd492f08dc1a3e26b131aec74490432b2c590ac972e",
    170050004: "e666e1756cb683ebe5fbb5cdf2b297610f13f4d2cfe2e72412ae38462e848870",
}
PACKAGE = "com.android.launcher"
PALETTE = {
    "coui_color_surface": {"": "#ffffffff", "night": "#ff1e1e1e"},
    "launcher_all_apps_icon_text_color": {"": "#ff000000", "night": "#ffffffff"},
}
GLYPH = "coui_search_view_icon_normal"
GLYPH_PATH_SHA256 = {
    False: "6400c5f00ae379ca145e40e43f709e45a4b6a41113d7bbcf872f12b2af96d01c",
    True: "4a0394ea5cbb5a3d146297da3418866989f5161f2f584f2e32cf57a1fb382db1",
}


def resource_block(dump, resource_type, name):
    marker = re.compile(rf"\s*resource (0x[0-9a-f]+) {resource_type}/{re.escape(name)}\s*$")
    lines = dump.splitlines()
    found = [i for i, line in enumerate(lines) if marker.fullmatch(line)]
    if len(found) != 1:
        raise ValueError(f"missing or duplicate {resource_type}/{name}")
    start = found[0]
    end = next((i for i in range(start + 1, len(lines)) if "resource 0x" in lines[i]), len(lines))
    return lines[start], lines[start + 1:end]


def check_colors(dump):
    actual = {}
    for name in PALETTE:
        header, body = resource_block(dump, "color", name)
        values = {}
        for line in body:
            if not line.strip():
                continue
            match = re.fullmatch(r"\s*\(([^)]*)\)\s+(#[0-9a-fA-F]{8})\s*", line)
            if not match or match[1] in values:
                raise ValueError(f"unexpected color configuration: {name}")
            values[match[1]] = match[2].lower()
        actual[name] = values
    if actual != PALETTE:
        raise ValueError(f"ColorOS color roles or opacity changed: {actual}")
    return {name: resource_block(dump, "color", name)[0].split()[1] for name in PALETTE}


def check_attr(dump):
    header, body = resource_block(dump, "attr", "couiColorSecondNeutral")
    if body != ["      () (attr) type=reference|color"]:
        raise ValueError("COUI neutral ink role type changed")
    return header.split()[1]


def check_drawable_resource(dump):
    header, body = resource_block(dump, "drawable", GLYPH)
    expected = {
        "() (file) res/drawable/coui_search_view_icon_normal.xml type=XML",
        "(night) (file) res/drawable-night-v8/coui_search_view_icon_normal.xml type=XML",
    }
    actual = {line.strip() for line in body if line.strip()}
    if actual != expected:
        raise ValueError("COUI search drawable variants changed")
    return header.split()[1]


def check_vector(tree, attr_id, night):
    elements = re.findall(r"^\s*E:\s+(\S+)", tree, re.M)
    if elements != ["vector", "path"]:
        raise ValueError("COUI glyph element tree changed")
    attributes = [(len(m[1]), m[2], m[3]) for m in
                  re.finditer(r"^(\s*)A: http://schemas\.android\.com/apk/res/android:(\w+)\([^)]*\)=([^\n]*)$", tree, re.M)]
    by_level = {0: {}, 1: {}}
    for indent, name, raw in attributes:
        level = 0 if indent < 8 else 1
        if name in by_level[level]:
            raise ValueError(f"duplicate vector attribute: {name}")
        by_level[level][name] = raw
    expected_root = {"height", "width", "viewportWidth", "viewportHeight"}
    if night:
        expected_root.add("name")
    expected_path = {"fillColor", "pathData", "fillType"}
    if night:
        expected_path.add("strokeWidth")
    if set(by_level[0]) != expected_root or set(by_level[1]) != expected_path:
        raise ValueError("COUI glyph attributes changed")
    root = by_level[0]
    path = by_level[1]
    if night and root["name"] != '"vector" (Raw: "vector")':
        raise ValueError("night glyph vector name changed")
    for name in ("height", "width"):
        if root[name] != "20.000000dp":
            raise ValueError("COUI glyph dp dimensions changed")
    if root["viewportWidth"] != "20" or root["viewportHeight"] != "20":
        raise ValueError("COUI glyph viewport changed")
    if path["fillColor"] != f"?{attr_id}" or path["fillType"] != "1":
        raise ValueError("COUI glyph tint role or fill rule changed")
    path_data = re.match(r'"([^"]*)"', path["pathData"])
    if not path_data or hashlib.sha256(path_data[1].encode()).hexdigest() != GLYPH_PATH_SHA256[night]:
        raise ValueError("COUI glyph path geometry changed")
    if night and path["strokeWidth"] != "1":
        raise ValueError("night glyph stroke width changed")


def dump(aapt2, apk, *args):
    return subprocess.check_output([aapt2, "dump", *args, str(apk)], text=True)


def verify(apk, aapt2):
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    version = int(re.search(r"^package:.* versionCode='(\d+)'", dump(aapt2, apk, "badging"), re.M)[1])
    if FIRMWARE.get(version) != digest:
        raise ValueError(f"unrecognized Launcher artifact v{version} sha256={digest}")
    package = re.search(r"^package: name='([^']+)'", dump(aapt2, apk, "badging"), re.M)[1]
    if package != PACKAGE:
        raise ValueError("not a ColorOS Launcher package")
    resources = dump(aapt2, apk, "resources")
    colors = check_colors(resources)
    attr = check_attr(resources)
    drawable = check_drawable_resource(resources)
    for night, path in ((False, "res/drawable/coui_search_view_icon_normal.xml"),
                        (True, "res/drawable-night-v8/coui_search_view_icon_normal.xml")):
        check_vector(dump(aapt2, apk, "xmltree", "--file", path), attr, night)
    return version, digest, colors, attr, drawable


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--aapt2", default="aapt2")
    args = parser.parse_args()
    version, digest, colors, attr, glyph = verify(args.apk, args.aapt2)
    print(f"OK: {PACKAGE} v{version} sha256={digest}")
    print(f"colors: surface={colors['coui_color_surface']} iconText={colors['launcher_all_apps_icon_text_color']}")
    print(f"search: drawable={glyph} ink={attr}; day/night 20dp vectors, fill role/rule and geometry match the audited contract")
    print("Static APK resource verification only; runtime theme resolution and screenshots are not covered.")


if __name__ == "__main__":
    main()
