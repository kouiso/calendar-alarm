#!/usr/bin/env python3
# ランチャーアイコンの PNG (mipmap-*dpi) を、アダプティブアイコンの前景 drawable と背景色から作り直す。
# 端末 (API 26+) はアダプティブアイコンを使う。PNG はアダプティブを描けない配布サービスの一覧表示 (テスト配信など) 向け。
# 前景か背景色を変えたら: python3 scripts/generate-launcher-png.py androidApp/src/main/res  (rsvg-convert が要る)
# 使い方: generate-launcher-png.py <androidApp/src/main/res> [--play <出力 png>] [--ios <出力 png>] [--feature-graphic <出力 png>]
import os
import re
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET
import zlib

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"


def _attr(el, name, default=None):
    v = el.get(f"{ANDROID_NS}{name}")
    return v if v is not None else default


def _color(el, name):
    v = _attr(el, name)
    if v is None:
        return None
    if re.fullmatch(r"#[0-9A-Fa-f]{6}", v):
        return v.upper()
    # @android:color/white のような参照は白だけ読む。それ以外は読めないので止める
    if v == "@android:color/white":
        return "#FFFFFF"
    raise ValueError(f"読めない色: {name}={v}")


def _read_path(el, clip):
    fill = _color(el, "fillColor")
    stroke = _color(el, "strokeColor")
    if fill is None and stroke is None:
        raise ValueError("fillColor も strokeColor も無い path がある")
    return {
        "d": _attr(el, "pathData"),
        "fill": fill,
        "stroke": stroke,
        "stroke_width": float(_attr(el, "strokeWidth", "0")),
        "linecap": _attr(el, "strokeLineCap", "butt"),
        "fill_rule": _attr(el, "fillType", "nonzero"),
        "clip": clip,
    }


def parse_vector(xml_text: str) -> dict:
    """vector drawable を読む。戻り値: {"viewport": (w, h), "group": {"sx","sy","tx","ty"}, "items": [...]}
    items の1つ: {"d": pathData, "fill": "#RRGGBB"|None, "stroke": "#RRGGBB"|None, "stroke_width": float,
                  "linecap": "butt"|"round", "fill_rule": "nonzero"|"evenodd", "clip": pathData|None}
    <group> の入れ子は2段まで（外側が置き方、内側が clip-path つき）。それ以外の要素があれば ValueError"""
    root = ET.fromstring(xml_text)
    if root.tag != "vector":
        raise ValueError(f"vector ではない: {root.tag}")
    viewport = (float(_attr(root, "viewportWidth")), float(_attr(root, "viewportHeight")))
    group = {"sx": 1.0, "sy": 1.0, "tx": 0.0, "ty": 0.0}
    items = []

    for child in root:
        if child.tag == "path":
            items.append(_read_path(child, None))
        elif child.tag == "group":
            group = {
                "sx": float(_attr(child, "scaleX", "1")),
                "sy": float(_attr(child, "scaleY", "1")),
                "tx": float(_attr(child, "translateX", "0")),
                "ty": float(_attr(child, "translateY", "0")),
            }
            for inner in child:
                if inner.tag == "path":
                    items.append(_read_path(inner, None))
                elif inner.tag == "group":
                    clip = None
                    paths = []
                    for leaf in inner:
                        if leaf.tag == "clip-path":
                            clip = _attr(leaf, "pathData")
                        elif leaf.tag == "path":
                            paths.append(leaf)
                        else:
                            raise ValueError(f"読めない要素: {leaf.tag}")
                    for p in paths:
                        items.append(_read_path(p, clip))
                else:
                    raise ValueError(f"読めない要素: {inner.tag}")
        else:
            raise ValueError(f"読めない要素: {child.tag}")
    return {"viewport": viewport, "group": group, "items": items}


def vector_to_svg(vec: dict, background: str, view_box: tuple, clip) -> str:
    """SVG の文字を返す。background は "#RRGGBB"。clip は None または "circle"（中心 54,54 半径 36）"""
    x, y, w, h = view_box
    g = vec["group"]
    vw, vh = vec["viewport"]
    defs = ""
    outer_open = ""
    outer_close = ""
    if clip == "circle":
        defs = '<defs><clipPath id="m"><circle cx="54" cy="54" r="36"/></clipPath></defs>'
        outer_open = '<g clip-path="url(#m)">'
        outer_close = "</g>"
    parts = []
    inner_clips = []
    for i, item in enumerate(vec["items"]):
        attrs = []
        if item["fill"] is not None:
            attrs.append(f'fill="{item["fill"]}"')
            if item["fill_rule"] == "evenodd":
                attrs.append('fill-rule="evenodd"')
        else:
            attrs.append('fill="none"')
        if item["stroke"] is not None:
            attrs.append(f'stroke="{item["stroke"]}"')
            attrs.append(f'stroke-width="{item["stroke_width"]:g}"')
            if item["linecap"] != "butt":
                attrs.append(f'stroke-linecap="{item["linecap"]}"')
        path = f'<path d="{item["d"]}" {" ".join(attrs)}/>'
        if item["clip"] is not None:
            cid = f"c{i}"
            inner_clips.append(f'<clipPath id="{cid}"><path d="{item["clip"]}"/></clipPath>')
            path = f'<g clip-path="url(#{cid})">{path}</g>'
        parts.append(path)
    if inner_clips:
        defs = defs.replace("</defs>", "".join(inner_clips) + "</defs>") if defs else f'<defs>{"".join(inner_clips)}</defs>'
    transform = f"translate({g['tx']:g},{g['ty']:g}) scale({g['sx']:g},{g['sy']:g})"
    return (
        f'<svg xmlns="http://www.w3.org/2000/svg" width="{w}" height="{h}" viewBox="{x:g} {y:g} {w:g} {h:g}">'
        f"{defs}{outer_open}"
        f'<rect width="{vw:g}" height="{vh:g}" fill="{background}"/>'
        f'<g transform="{transform}">{"".join(parts)}</g>'
        f"{outer_close}</svg>"
    )


def _paeth(a, b, c):
    p = a + b - c
    pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
    if pa <= pb and pa <= pc:
        return a
    if pb <= pc:
        return b
    return c


def strip_alpha(png: bytes) -> bytes:
    """8 ビット RGBA・インターレースなしの PNG を、8 ビット RGB の PNG に書き直す。
    それ以外の形式は ValueError。アルファが 255 でない画素が1つでもあれば ValueError。
    IDAT を zlib で戻した後、行ごとのフィルタ（0 None・1 Sub・2 Up・3 Average・4 Paeth）を全部戻してから
    アルファを外す。書き出しは全行フィルタ 0 でよい。標準のライブラリ（zlib・struct）だけで書き、Pillow を足さない"""
    if png[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError("PNG ではない")
    pos = 8
    ihdr = None
    idat = b""
    trailing = []
    while pos < len(png):
        length = struct.unpack(">I", png[pos : pos + 4])[0]
        kind = png[pos + 4 : pos + 8]
        data = png[pos + 8 : pos + 8 + length]
        if kind == b"IHDR":
            ihdr = data
        elif kind == b"IDAT":
            idat += data
        elif kind not in (b"IEND",):
            trailing.append((kind, data))
        pos += 12 + length
    if ihdr is None:
        raise ValueError("IHDR が無い")
    width, height, depth, color, compression, filtering, interlace = struct.unpack(">IIBBBBB", ihdr)
    if depth != 8 or color != 6 or interlace != 0:
        raise ValueError(f"8ビット RGBA・インターレースなし以外は読めない: depth={depth} color={color} interlace={interlace}")
    bpp = 4
    stride = width * bpp
    raw = zlib.decompress(idat)
    rows = []
    prev = bytearray(stride)
    off = 0
    for _ in range(height):
        ftype = raw[off]
        line = bytearray(raw[off + 1 : off + 1 + stride])
        off += 1 + stride
        if ftype == 1:  # Sub
            for i in range(bpp, stride):
                line[i] = (line[i] + line[i - bpp]) & 0xFF
        elif ftype == 2:  # Up
            for i in range(stride):
                line[i] = (line[i] + prev[i]) & 0xFF
        elif ftype == 3:  # Average
            for i in range(stride):
                left = line[i - bpp] if i >= bpp else 0
                line[i] = (line[i] + (left + prev[i]) // 2) & 0xFF
        elif ftype == 4:  # Paeth
            for i in range(stride):
                left = line[i - bpp] if i >= bpp else 0
                up_left = prev[i - bpp] if i >= bpp else 0
                line[i] = (line[i] + _paeth(left, prev[i], up_left)) & 0xFF
        elif ftype != 0:
            raise ValueError(f"未知のフィルタ: {ftype}")
        rows.append(bytes(line))
        prev = line
    out_rows = b""
    for line in rows:
        rgb = bytearray()
        for i in range(0, stride, 4):
            if line[i + 3] != 255:
                raise ValueError("透明な画素がある。背景を敷き忘れている")
            rgb += line[i : i + 3]
        out_rows += b"\x00" + bytes(rgb)

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)

    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
        + chunk(b"IDAT", zlib.compress(out_rows))
        + chunk(b"IEND", b"")
    )


def render_png(svg: str, size: int) -> bytes:
    """rsvg-convert を呼ぶ。無ければ SystemExit"""
    try:
        proc = subprocess.run(
            ["rsvg-convert", "-w", str(size), "-h", str(size)],
            input=svg.encode(),
            capture_output=True,
            check=True,
        )
    except FileNotFoundError:
        raise SystemExit("rsvg-convert が要る: apt-get install librsvg2-bin / brew install librsvg")
    return proc.stdout


def main(argv: list) -> int:
    """使い方: generate-launcher-png.py <androidApp/src/main/res> [--play <出力 png>] [--ios <出力 png>] [--feature-graphic <出力 png>]"""
    if not argv:
        print("使い方: generate-launcher-png.py <androidApp/src/main/res> [--play <出力 png>] [--ios <出力 png>] [--feature-graphic <出力 png>]", file=sys.stderr)
        return 2
    res = argv[0]
    play_out = None
    ios_out = None
    feature_out = None
    rest = argv[1:]
    while rest:
        flag = rest.pop(0)
        if flag == "--play":
            play_out = rest.pop(0)
        elif flag == "--ios":
            ios_out = rest.pop(0)
        elif flag == "--feature-graphic":
            feature_out = rest.pop(0)
        else:
            print(f"知らない引数: {flag}", file=sys.stderr)
            return 2
    fg = open(f"{res}/drawable/ic_launcher_foreground.xml", encoding="utf-8").read()
    bg = re.search(
        r'name="ic_launcher_background">(#[0-9A-Fa-f]{6})<',
        open(f"{res}/values/ic_launcher_background.xml", encoding="utf-8").read(),
    ).group(1)
    vec = parse_vector(fg)
    view_box = (18, 18, 72, 72)
    for dens, px in (("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)):
        d = f"{res}/mipmap-{dens}"
        os.makedirs(d, exist_ok=True)
        for name, clip in (("ic_launcher", None), ("ic_launcher_round", "circle")):
            svg = vector_to_svg(vec, bg, view_box, clip)
            with open(f"{d}/{name}.png", "wb") as f:
                f.write(render_png(svg, px))
    if play_out:
        os.makedirs(os.path.dirname(play_out), exist_ok=True)
        with open(play_out, "wb") as f:
            f.write(render_png(vector_to_svg(vec, bg, view_box, None), 512))
    if ios_out:
        os.makedirs(os.path.dirname(ios_out), exist_ok=True)
        # App Store はアルファを受け付けないので外す。不透明な絵は rsvg-convert が初めから RGB で出すので、
        # その時はアルファが存在せず要件を満たしている（strip_alpha は RGBA の入力だけを読む）
        png = render_png(vector_to_svg(vec, bg, view_box, None), 1024)
        if png[25] == 6:
            png = strip_alpha(png)
        with open(ios_out, "wb") as f:
            f.write(png)
    if feature_out:
        os.makedirs(os.path.dirname(feature_out), exist_ok=True)
        # Play の掲載に要る feature graphic (#209)。暗い地の左にロゴ、右にアプリ名。
        # 文字は板の英字の書体 Outfit。端末に Outfit が無いと違う見た目になるので入れてから作る
        parts = []
        for item in vec["items"]:
            attrs = []
            if item["fill"] is not None:
                attrs.append(f'fill="{item["fill"]}"')
            else:
                attrs.append('fill="none"')
            if item["stroke"] is not None:
                attrs.append(f'stroke="{item["stroke"]}"')
                attrs.append(f'stroke-width="{item["stroke_width"]:g}"')
                if item["linecap"] != "butt":
                    attrs.append(f'stroke-linecap="{item["linecap"]}"')
            parts.append(f'<path d="{item["d"]}" {" ".join(attrs)}/>')
        svg = (
            '<svg xmlns="http://www.w3.org/2000/svg" width="1024" height="500" viewBox="0 0 1024 500">'
            f'<rect width="1024" height="500" fill="{bg}"/>'
            # 100 単位の絵を高さ 300 にする。左の余白 80、上下は (500-300)/2 = 100
            f'<g transform="translate(80,100) scale(3)">{"".join(parts)}</g>'
            '<text x="440" y="272" font-family="Outfit" font-size="72" fill="#ECEEF3">Calendar Alarm</text>'
            "</svg>"
        )
        # render_png は正方形しか出せないので、SVG の大きさのまま書き出す
        try:
            proc = subprocess.run(["rsvg-convert"], input=svg.encode(), capture_output=True, check=True)
        except FileNotFoundError:
            raise SystemExit("rsvg-convert が要る: apt-get install librsvg2-bin / brew install librsvg")
        with open(feature_out, "wb") as f:
            f.write(proc.stdout)
    print(f"bg={bg} items={len(vec['items'])}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
