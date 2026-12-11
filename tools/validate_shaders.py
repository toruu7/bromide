#!/usr/bin/env python3
# Extract GLSL sources from Kotlin files and validate them with glslangValidator.
# Usage: validate_shaders.py <kotlin-file>...
# Every Kotlin `val NAME = <raw string starting with #version>` becomes NAME.vert or NAME.frag.
# Exits non-zero if any shader fails to compile.
import os
import re
import subprocess
import sys
import tempfile

PATTERN = re.compile(r'val\s+([A-Z0-9_]+)\s*=\s*"""(#version.*?)"""', re.S)


def main(paths):
    failed = 0
    count = 0
    with tempfile.TemporaryDirectory() as tmp:
        for path in paths:
            with open(path, encoding="utf-8") as f:
                src = f.read()
            for m in PATTERN.finditer(src):
                name, body = m.group(1), m.group(2)
                if "${" in body:
                    print(f"skip {name}: contains Kotlin string templates")
                    continue
                line = src.count("\n", 0, m.start(2)) + 1
                ext = "vert" if name.endswith("VERT") else "frag"
                out = os.path.join(tmp, f"{name}.{ext}")
                with open(out, "w", encoding="utf-8") as f:
                    f.write(body)
                count += 1
                r = subprocess.run(["glslangValidator", out], capture_output=True, text=True)
                if r.returncode != 0:
                    failed += 1
                    for l in (r.stdout + r.stderr).splitlines():
                        mm = re.match(r"ERROR: .*?:(\d+): (.*)", l)
                        if mm:
                            print(f"::error file={path},line={line + int(mm.group(1)) - 1}::{name}: {mm.group(2)}")
                        elif l.strip():
                            print(l)
                else:
                    print(f"ok {name}")
    print(f"{count} shaders checked, {failed} failed")
    return 1 if failed or count == 0 else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
