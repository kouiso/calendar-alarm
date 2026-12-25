"""APK の中の 64 bit の .so が 16 KB ページで読める並びか (#220)。

使い方: elf-align.py <APK>。合わない .so の名前を出して 1 で終わる。
WHY: zipalign は zip の中の置き場所だけを見て、.so の中の区切り (PT_LOAD) は見ない。
"""
import struct
import sys
import zipfile

PAGE = 16 * 1024
PT_LOAD = 1


def load_alignments(data: bytes) -> list[int]:
    if data[:6] != b"\x7fELF\x02\x01":
        raise ValueError("not a 64-bit little-endian ELF")
    (offset,) = struct.unpack_from("<Q", data, 0x20)
    size, count = struct.unpack_from("<HH", data, 0x36)
    headers = [offset + size * i for i in range(count)]
    return [struct.unpack_from("<Q", data, h + 0x30)[0] for h in headers if struct.unpack_from("<I", data, h)[0] == PT_LOAD]


def main() -> int:
    bad = 0
    with zipfile.ZipFile(sys.argv[1]) as apk:
        for name in apk.namelist():
            if not (name.startswith(("lib/arm64-v8a/", "lib/x86_64/")) and name.endswith(".so")):
                continue
            try:
                alignments = load_alignments(apk.read(name))
            except (ValueError, struct.error) as error:
                print(f"{name}: {error}")
                bad += 1
                continue
            if not alignments or any(a < PAGE or a % PAGE for a in alignments):
                print(f"{name}: LOAD alignment {alignments}")
                bad += 1
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
