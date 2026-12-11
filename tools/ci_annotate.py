#!/usr/bin/env python3
# Turns compiler errors in a Gradle build log into GitHub Actions error annotations, so a failed
# build can be diagnosed from the check run alone. Usage: ci_annotate.py <build.log> <repo-root>
import os
import re
import sys

KOTLIN = re.compile(r"^e: (?:file://)?(/\S+?\.kts?):(\d+):(\d+) (.*)$")
NATIVE = re.compile(r"^(/\S+?\.(?:c|cc|cpp|h|hpp)):(\d+):(\d+): (?:fatal )?error: (.*)$")
JAVA = re.compile(r"^(/\S+?\.java):(\d+): error: (.*)$")


def esc(s):
    return s.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def main(log_path, root):
    root = os.path.abspath(root) + os.sep
    seen = set()
    emitted = 0
    went_wrong = []
    capture = 0
    with open(log_path, encoding="utf-8", errors="replace") as f:
        for raw in f:
            line = raw.rstrip("\n")
            m = KOTLIN.match(line) or NATIVE.match(line)
            if m:
                path, ln, col, msg = m.group(1), m.group(2), m.group(3), m.group(4)
            else:
                m = JAVA.match(line)
                if m:
                    path, ln, col, msg = m.group(1), m.group(2), "1", m.group(3)
            if m:
                rel = path[len(root):] if path.startswith(root) else path
                key = (rel, ln, msg)
                if key not in seen:
                    seen.add(key)
                    print(f"::error file={rel},line={ln},col={col}::{esc(msg)}")
                    emitted += 1
                continue
            if line.startswith("* What went wrong:"):
                capture = 6
                continue
            if capture > 0:
                if line.startswith("* Try:"):
                    capture = 0
                elif line.strip():
                    went_wrong.append(line.strip())
                    capture -= 1
    if went_wrong:
        print(f"::error title=Gradle failure::{esc(' | '.join(went_wrong)[:900])}")
    print(f"{emitted} compiler errors annotated")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else ".")
