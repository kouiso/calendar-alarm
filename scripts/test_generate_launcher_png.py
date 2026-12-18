#!/usr/bin/env python3
# generate-launcher-png.py の試験。ファイル名に - があるので importlib で読む
# 走らせ方: python3 scripts/test_generate_launcher_png.py
import importlib.util
import os
import struct
import sys
import unittest
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("gen", os.path.join(HERE, "generate-launcher-png.py"))
gen = importlib.util.module_from_spec(spec)
spec.loader.exec_module(gen)


def make_rgba_png(width, height, pixels):
    """8ビット RGBA・フィルタ 0・インターレースなしの PNG を作る。pixels は行ごとの (r,g,b,a) の並び"""

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    rows = b""
    for row in pixels:
        rows += b"\x00" + b"".join(struct.pack("BBBB", *px) for px in row)
    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", ihdr)
        + chunk(b"IDAT", zlib.compress(rows))
        + chunk(b"IEND", b"")
    )


VECTOR_TWO_PATHS = """<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">
    <group android:scaleX="0.7" android:scaleY="0.7" android:translateX="19" android:translateY="19">
        <path android:strokeColor="#ECEEF3" android:strokeWidth="7" android:pathData="M30,26h40z"/>
        <path android:fillColor="#FFB870" android:pathData="M44.5,56a5.5,5.5 0 1 0 11,0z"/>
    </group>
</vector>
"""

VECTOR_CLIP = """<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">
    <group android:scaleX="0.7" android:scaleY="0.7" android:translateX="19" android:translateY="19">
        <group>
            <clip-path android:pathData="M0,0h100v42h-100z"/>
            <path android:fillColor="#FFB870" android:pathData="M20,74L80,74Z"/>
        </group>
    </group>
</vector>
"""

VECTOR_UNKNOWN = """<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">
    <gradient android:startColor="#000000" android:endColor="#FFFFFF"/>
    <path android:fillColor="#FFB870" android:pathData="M0,0z"/>
</vector>
"""


class ParseVectorTest(unittest.TestCase):
    def test_parse_reads_stroke_and_fill(self):
        vec = gen.parse_vector(VECTOR_TWO_PATHS)
        self.assertEqual(2, len(vec["items"]))
        self.assertEqual("#ECEEF3", vec["items"][0]["stroke"])
        self.assertIsNone(vec["items"][0]["fill"])
        self.assertEqual("#FFB870", vec["items"][1]["fill"])
        self.assertIsNone(vec["items"][1]["stroke"])

    def test_parse_reads_group_transform(self):
        vec = gen.parse_vector(VECTOR_TWO_PATHS)
        self.assertEqual(0.7, vec["group"]["sx"])
        self.assertEqual(19, vec["group"]["tx"])

    def test_parse_reads_clip_path(self):
        vec = gen.parse_vector(VECTOR_CLIP)
        clipped = [i for i in vec["items"] if i["clip"] is not None]
        self.assertEqual(1, len(clipped))
        self.assertEqual("M0,0h100v42h-100z", clipped[0]["clip"])

    def test_parse_rejects_unknown_element(self):
        with self.assertRaises(ValueError):
            gen.parse_vector(VECTOR_UNKNOWN)


class VectorToSvgTest(unittest.TestCase):
    def test_svg_has_background_and_viewbox(self):
        vec = gen.parse_vector(VECTOR_TWO_PATHS)
        svg = gen.vector_to_svg(vec, "#12151C", (18, 18, 72, 72), None)
        self.assertIn('viewBox="18 18 72 72"', svg)
        self.assertIn('fill="#12151C"', svg)
        self.assertIn("<rect", svg)


class StripAlphaTest(unittest.TestCase):
    def test_strip_alpha_makes_rgb(self):
        pixels = [
            [(255, 0, 0, 255), (0, 255, 0, 255)],
            [(0, 0, 255, 255), (255, 255, 0, 255)],
        ]
        out = gen.strip_alpha(make_rgba_png(2, 2, pixels))
        # IHDR の色の型が 2 (RGB)
        ihdr = out[16:29]
        self.assertEqual(2, ihdr[9])
        # 画素の RGB が元と同じ
        pos = 8
        idat = b""
        while pos < len(out):
            length = struct.unpack(">I", out[pos : pos + 4])[0]
            kind = out[pos + 4 : pos + 8]
            if kind == b"IDAT":
                idat += out[pos + 8 : pos + 8 + length]
            pos += 12 + length
        raw = zlib.decompress(idat)
        self.assertEqual(b"\x00" + bytes([255, 0, 0, 0, 255, 0]) + b"\x00" + bytes([0, 0, 255, 255, 255, 0]), raw)

    def test_strip_alpha_rejects_transparent_pixel(self):
        pixels = [
            [(255, 0, 0, 255), (0, 255, 0, 0)],
            [(0, 0, 255, 255), (255, 255, 0, 255)],
        ]
        with self.assertRaises(ValueError):
            gen.strip_alpha(make_rgba_png(2, 2, pixels))


if __name__ == "__main__":
    unittest.main()
