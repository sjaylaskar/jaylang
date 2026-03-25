#!/usr/bin/env python3
# Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.

from __future__ import annotations

import io
import struct
import sys
import zipfile
from pathlib import Path

OLD_SLASH = b"jdk/internal/org/objectweb/asm/"
NEW_SLASH = b"org/objectweb/asm/"
OLD_DOT = b"jdk.internal.org.objectweb.asm."
NEW_DOT = b"org.objectweb.asm."
PREFIX = "classes/jdk/internal/org/objectweb/asm/"


def rewrite_class_bytes(data: bytes) -> bytes:
    stream = io.BytesIO(data)
    out = io.BytesIO()

    magic = stream.read(4)
    if magic != b"\xca\xfe\xba\xbe":
        raise ValueError("Not a class file")
    out.write(magic)
    out.write(stream.read(4))  # minor + major

    cp_count = struct.unpack(">H", stream.read(2))[0]
    out.write(struct.pack(">H", cp_count))

    index = 1
    while index < cp_count:
        tag = stream.read(1)
        if not tag:
            raise ValueError("Unexpected EOF in constant pool")
        out.write(tag)
        t = tag[0]
        if t == 1:  # Utf8
            length = struct.unpack(">H", stream.read(2))[0]
            value = stream.read(length)
            value = value.replace(OLD_SLASH, NEW_SLASH).replace(OLD_DOT, NEW_DOT)
            out.write(struct.pack(">H", len(value)))
            out.write(value)
        elif t in {3, 4}:
            out.write(stream.read(4))
        elif t in {5, 6}:
            out.write(stream.read(8))
            index += 1
        elif t in {7, 8, 16, 19, 20}:
            out.write(stream.read(2))
        elif t in {9, 10, 11, 12, 17, 18}:
            out.write(stream.read(4))
        elif t == 15:
            out.write(stream.read(3))
        else:
            raise ValueError(f"Unsupported constant pool tag: {t}")
        index += 1

    out.write(stream.read())
    return out.getvalue()


def main() -> int:
    if len(sys.argv) != 3:
        print("Usage: repackage_jdk_asm.py <java.base.jmod> <output-jar>", file=sys.stderr)
        return 2

    source_jmod = Path(sys.argv[1])
    output_jar = Path(sys.argv[2])
    output_jar.parent.mkdir(parents=True, exist_ok=True)

    with zipfile.ZipFile(source_jmod) as src, zipfile.ZipFile(output_jar, "w", compression=zipfile.ZIP_DEFLATED) as dst:
        count = 0
        for name in sorted(src.namelist()):
            if not name.startswith(PREFIX) or not name.endswith(".class"):
                continue
            payload = src.read(name)
            rewritten = rewrite_class_bytes(payload)
            relative = name[len("classes/") :]
            rewritten_name = relative.replace("jdk/internal/org/objectweb/asm/", "org/objectweb/asm/")
            dst.writestr(rewritten_name, rewritten)
            count += 1
        if count == 0:
            raise SystemExit("No ASM classes found in java.base.jmod")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
