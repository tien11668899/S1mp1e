"""Compile every program of the S1mp1e Real pack with the real OpenGL driver (glslcheck.exe), before Iris sees it.

Resolves #include the way Iris does (absolute paths from shaders/, relative ones from the including file), adds the
macros Iris defines, can flip options to check their variants, and maps the driver's line numbers back to
file:line.   python -I check.py <out dir> [OPTION=value | -TOGGLE | +TOGGLE] ...
"""
import os
import re
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
SHADERS = os.path.normpath(os.path.join(HERE, "..", "S1mp1e-Real", "shaders"))
EXE = os.path.join(HERE, "glslcheck.exe")

STAGES = ["NONE", "SKY", "SUNSET", "CUSTOM_SKY", "SUN", "MOON", "STARS", "VOID", "TERRAIN_SOLID",
          "TERRAIN_CUTOUT_MIPPED", "TERRAIN_CUTOUT", "ENTITIES", "BLOCK_ENTITIES", "DESTROY", "OUTLINE", "DEBUG",
          "HAND_SOLID", "TERRAIN_TRANSLUCENT", "TRIPWIRE", "PARTICLES", "CLOUDS", "RAIN_SNOW", "WORLD_BORDER",
          "HAND_TRANSLUCENT"]
IRIS_DEFINES = ["#define MC_VERSION 12111", "#define MC_GL_VERSION 460", "#define MC_GLSL_VERSION 460",
                "#define IS_IRIS"] + [f"#define MC_RENDER_STAGE_{s} {i}" for i, s in enumerate(STAGES)]


def apply_overrides(text, overrides):
    for name, value in overrides.items():
        if value == "+":
            text = re.sub(rf"^(\s*)//\s*#define {name}", rf"#define {name}", text, flags=re.M)
        elif value is None:
            text = re.sub(rf"^(\s*)#define {name}\b", rf"\1// #define {name}", text, flags=re.M)
        else:
            text = re.sub(rf"^(\s*#define {name}) \S+", rf"\g<1> {value}", text, flags=re.M)
            text = re.sub(rf"^(\s*const \w+ {name}\s*=\s*)[^;]+;", rf"\g<1>{value};", text, flags=re.M)
    return text


def resolve(path, overrides, stack=()):
    """-> list of (line text, source file relative to shaders/, 1-based line)"""
    with open(path, encoding="utf-8") as f:
        text = apply_overrides(f.read(), overrides)
    rel = os.path.relpath(path, SHADERS).replace("\\", "/")
    out = []
    for i, line in enumerate(text.split("\n"), 1):
        m = re.match(r'\s*#include\s+"([^"]+)"', line)
        if m:
            inc = m.group(1)
            target = os.path.join(SHADERS, inc.lstrip("/")) if inc.startswith("/") else \
                os.path.join(os.path.dirname(path), inc)
            target = os.path.normpath(target)
            if target in stack:
                raise SystemExit(f"include loop at {rel}:{i}")
            out += resolve(target, overrides, stack + (target,))
        else:
            out.append((line, rel, i))
    return out


def build(path, overrides):
    lines = resolve(path, overrides)
    for k, (text, _, _) in enumerate(lines):
        if text.startswith("#version"):
            extra = [(d, "<iris>", 0) for d in IRIS_DEFINES]
            return lines[:k + 1] + extra + lines[k + 1:]
    raise SystemExit(f"no #version in {path}")


def programs():
    for folder in ["", "world-1", "world1"]:
        base = os.path.join(SHADERS, folder)
        for name in sorted(os.listdir(base)):
            if name.endswith(".vsh") and os.path.exists(os.path.join(base, name[:-4] + ".fsh")):
                yield (folder + "/" if folder else "") + name[:-4], os.path.join(base, name), \
                    os.path.join(base, name[:-4] + ".fsh")


def main():
    out_dir = sys.argv[1]
    overrides = {}
    for arg in sys.argv[2:]:
        if arg.startswith("-"):
            overrides[arg[1:]] = None
        elif arg.startswith("+"):
            overrides[arg[1:]] = "+"
        else:
            k, v = arg.split("=", 1)
            overrides[k] = v
    os.makedirs(out_dir, exist_ok=True)
    maps = {}
    entries = []
    for label, vsh, fsh in programs():
        files = []
        for stage, src in (("vsh", vsh), ("fsh", fsh)):
            lines = build(src, overrides)
            dst = os.path.join(out_dir, label.replace("/", "__") + "." + stage + ".glsl")
            with open(dst, "w", encoding="utf-8", newline="\n") as f:
                f.write("\n".join(t for t, _, _ in lines) + "\n")
            maps[os.path.normcase(os.path.abspath(dst))] = lines
            files.append(dst)
        entries.append(f"{label}|{files[0]}|{files[1]}")
    listing = os.path.join(out_dir, "programs.txt")
    with open(listing, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(entries) + "\n")
    res = subprocess.run([EXE, listing], capture_output=True, text=True)
    current = None
    for line in (res.stdout + res.stderr).splitlines():
        m = re.match(r"\[(\S+) (vsh|fsh)\] \w+ \((.+)\)$", line)
        if m:
            current = maps.get(os.path.normcase(os.path.abspath(m.group(3))))
            print(f"[{m.group(1)} {m.group(2)}]")
            continue

        def where(mm):
            n = int(mm.group(1))
            if current and 0 < n <= len(current):
                _, f, ln = current[n - 1]
                return f"{f}:{ln}"
            return mm.group(0)
        print(re.sub(r"\b0\((\d+)\)", where, line))
    return res.returncode


if __name__ == "__main__":
    sys.exit(main())
