#!/usr/bin/env python3
"""Wraps one PNG (<= 256x256) into a single-image .ico (PNG-embedded). Stdlib only.
   python3 -I install/windows/png2ico.py in.png out.ico"""
import struct
import sys

data = open(sys.argv[1], "rb").read()
if data[:8] != b"\x89PNG\r\n\x1a\n":
    sys.exit("not a PNG")
w, h = struct.unpack(">II", data[16:24])
if w > 256 or h > 256:
    sys.exit("PNG larger than 256x256")
head = struct.pack("<HHH", 0, 1, 1)
entry = struct.pack("<BBBBHHII", w % 256, h % 256, 0, 0, 1, 32, len(data), 6 + 16)
open(sys.argv[2], "wb").write(head + entry + data)
