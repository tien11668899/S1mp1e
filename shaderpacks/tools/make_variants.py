"""S1mp1e Real 光影包的除錯與剖析變體：每個變體是整包的複本，只關掉或改掉一個部分。
和完整版比幀時間，差距就是那個部分的成本；D-* 是把某個中間結果直接畫出來看的除錯版。
變體寫在遊戲的 shaderpacks 資料夾裡，和正式的包並排；--clean 把它們刪掉。

    python -I make_variants.py <shaderpacks 資料夾> [--clean]
"""
import os
import re
import shutil
import sys

SRC = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "S1mp1e-Real"))

# 名稱 -> set：選項改成的值；off：關掉的開關；defines：額外加的 define；remove：刪掉的主世界程式
VARIANTS = {
    "D-bounce": {"set": {"DEBUG_VIEW": "1"}},
    "P-nolookup": {"defines": ["PROF_NO_SHADOW_LOOKUP"]},
    "P-noshadow": {"defines": ["PROF_NO_SHADOW_LOOKUP"], "off": ["GI_BOUNCE", "VOLUMETRIC_FOG"], "remove": ["shadow"]},
    "P-nogi": {"off": ["GI_BOUNCE"]},
    "P-notaa": {"off": ["TAA"]},
    "P-nocirrus": {"off": ["CIRRUS"]},
    "P-nocolor": {"off": ["COLORED_SHADOWS"]},
    "P-noclouds": {"off": ["VOLUMETRIC_CLOUDS"]},
    "P-nofog": {"off": ["VOLUMETRIC_FOG"]},
    "P-novol": {"off": ["VOLUMETRIC_CLOUDS", "VOLUMETRIC_FOG"], "remove": ["composite"]},
    "P-unlit": {"defines": ["PROF_UNLIT"]},
    "P-finalmin": {"defines": ["PROF_FINAL_MIN"]},
    "P-null": {"defines": ["PROF_UNLIT"], "off": ["VOLUMETRIC_CLOUDS", "VOLUMETRIC_FOG", "GI_BOUNCE"],
               "remove": ["shadow", "prepare1", "prepare2", "prepare3", "composite", "composite1", "final"]},
}


def make(root, name, spec):
    dst = os.path.join(root, name)
    if os.path.exists(dst):
        shutil.rmtree(dst)
    shutil.copytree(SRC, dst)
    settings = os.path.join(dst, "shaders", "lib", "settings.glsl")
    with open(settings, encoding="utf-8") as f:
        text = f.read()
    for k, v in spec.get("set", {}).items():
        text, n1 = re.subn(rf"^(#define {k}) \S+", rf"\g<1> {v}", text, flags=re.M)
        text, n2 = re.subn(rf"^(const \w+ {k}\s*=\s*)[^;]+;", rf"\g<1>{v};", text, flags=re.M)
        if n1 + n2 != 1:
            raise SystemExit(f"{name}: 選項 {k} 找到 {n1 + n2} 次")
    for k in spec.get("off", []):
        text, n = re.subn(rf"^#define {k}\b", f"//#define {k}", text, flags=re.M)
        if n != 1:
            raise SystemExit(f"{name}: 開關 {k} 找到 {n} 次")
    defines = "".join(f"#define {d}\n" for d in spec.get("defines", []))
    with open(settings, "w", encoding="utf-8", newline="\n") as f:
        f.write(defines + text)
    for prog in spec.get("remove", []):
        for ext in (".vsh", ".fsh"):
            p = os.path.join(dst, "shaders", prog + ext)
            if os.path.exists(p):
                os.remove(p)


def main():
    root = sys.argv[1]
    clean = "--clean" in sys.argv[2:]
    for name, spec in VARIANTS.items():
        if clean:
            p = os.path.join(root, name)
            if os.path.isdir(p):
                shutil.rmtree(p)
        else:
            make(root, name, spec)
    print(("已刪除 " if clean else "已產生 ") + ",".join(VARIANTS))


if __name__ == "__main__":
    main()
