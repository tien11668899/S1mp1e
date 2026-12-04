#!/bin/bash
# 光影包的遊戲內測試：用本機編好的 26.3 模組（DevShot 的 shader / shaderprof 模式）透過啟動器的 itest 跑一次，然後把動過的東西全部還原。
#
#   SP=<暫存資料夾> [SECTIONS=noon,end] [FPS=0] [PACK=D-bounce] [MODE=shader] [BACKEND=opengl] bash run_shader_test.sh <標籤>
#
#   SECTIONS  只拍這些區段（noon,scene,sunset,fullmoon,newmoon,sunrise,rain,end）；不給 = 全部
#   FPS=0     不量幀時間
#   PACK      要啟用的光影包資料夾名稱（預設 S1mp1e-Real）；D-* / P-* 是 make_variants.py 產生的除錯／剖析變體
#   MODE      shader（鏡頭表＋幀時間）或 shaderprof（依 S1MP1E_SHADER_PACKS 逐一切包量幀時間）
#   REF_ZIP   參考用的別人光影包 zip：測試時複製進 shaderpacks 並啟用（PACK 自動設為它的檔名），結束後刪掉
#   REAL=1    測 S1mp1e Real 渲染器（模組內建、不經過 Iris）：S1MP1E_REAL=1，Iris 的光影包關掉；搭配 BACKEND=vulkan
#
# 做的事：
#   - 把工作中的光影包複製到遊戲的 shaderpacks（需要時連同變體），寫一份只在這次測試用的 iris.properties
#   - Iris 只能跑 OpenGL：這次啟動用 S1MP1E_GRAPHICS_BACKEND 覆寫啟動器的圖形 API 設定
#   - Essential 暫時移出（使用者 2026-11-07 同意「測試時暫移 Essential」），結束後放回並比對 sha256
#   - 模組 jar、modules.json、options.txt、sodium 設定、iris.properties 全部備份並還原；刪掉 saves/devshot
#   - 截圖在 $SP/shot263-<標籤>；latest.log 只取 DevShot / Iris / 錯誤的行到 $SP/devshot-<標籤>.txt
#     （絕不輸出原始 log 或 itest 的輸出：原版會把 session token 寫進 log）
# 搬動 Essential 之後的任何失敗都只設 FAIL 旗標、跳過啟動遊戲，還原一定會執行。
TAG=$1
MODE=${MODE:-shader}
PACK=${PACK:-S1mp1e-Real}
BACKEND=${BACKEND:-opengl}
[ -n "$SP" ] && [ -n "$TAG" ] || { echo "用法：SP=<暫存資料夾> bash run_shader_test.sh <標籤>"; exit 2; }
# bash 是一邊讀一邊執行腳本的：測試進行中改到這個檔案，後半段（還原）會讀到斷掉的內容。
# 所以先複製一份到暫存區、執行那份複本，原檔之後怎麼改都不影響正在跑的測試。
if [ -z "$RUN_COPY" ]; then
  mkdir -p "$SP"
  export TOOLS_DIR="$(cd "$(dirname "$0")" && pwd)"
  cp "$0" "$SP/.run_shader_test.$$.sh" || exit 1
  RUN_COPY=1 exec bash "$SP/.run_shader_test.$$.sh" "$@"
fi
HERE="$TOOLS_DIR"
PY=/c/msys64/ucrt64/bin/python.exe
MC="$APPDATA/.minecraft"
MODS="$MC/s1mp1e-mods"
INST="$MC/instances/26.3"
JAR="$MODS/glass-26.3.jar"
BUILT=/c/Users/user/source/S1mp1e/versions/mc263/build/libs/s1mp1e-26.3-0.1.0.jar
mkdir -p "$SP"

if tasklist //FI "IMAGENAME eq javaw.exe" //NH //FO CSV | grep -qi javaw; then echo "遊戲正在執行：不測試"; exit 1; fi

# ---- 光影包與變體先準備好：這一步失敗時還沒搬動任何檔案，可以直接結束
rm -rf "$MC/shaderpacks/S1mp1e-Real" && cp -r "$HERE/../S1mp1e-Real" "$MC/shaderpacks/S1mp1e-Real" || exit 1
VARIANTS=0
case "$PACK$MODE" in D-*|P-*|*shaderprof) VARIANTS=1;; esac
if [ $VARIANTS = 1 ]; then "$PY" -I "$HERE/make_variants.py" "$(cygpath -w "$MC/shaderpacks")" || exit 1; fi
if [ -n "$REF_ZIP" ]; then PACK=$(basename "$REF_ZIP"); cp "$REF_ZIP" "$MC/shaderpacks/$PACK" || exit 1; fi
[ -e "$MC/shaderpacks/$PACK" ] || { echo "找不到光影包 $PACK"; exit 1; }

# ---- Essential 移出
ESS_SRC=$(ls "$MODS/26.3"/Essential_*.jar 2>/dev/null | head -1); HOLD="$SP/essential-hold-26.3"
if [ -n "$ESS_SRC" ]; then
  N=$(basename "$ESS_SRC"); INSTJ="$INST/mods/$N"
  s0=$(sha256sum "$ESS_SRC" | cut -d' ' -f1); i0=""; [ -f "$INSTJ" ] && i0=$(sha256sum "$INSTJ" | cut -d' ' -f1)
  mkdir -p "$HOLD" && mv "$ESS_SRC" "$HOLD/$N" || FAIL=1
  [ -f "$INSTJ" ] && mv "$INSTJ" "$HOLD/inst-$N"
  echo "Essential 已移出（$N）"
fi
# ---- 備份
had_jar=0; [ -f "$JAR" ] && had_jar=1 && cp "$JAR" "$SP/jar263.before-$TAG"
had_etag=0; [ -f "$JAR.etag" ] && had_etag=1 && cp "$JAR.etag" "$SP/etag263.before-$TAG"
had_pin=0; [ -f "$JAR.pin" ] && had_pin=1
cp "$MODS/modules.json" "$SP/modules.json.before-$TAG" || FAIL=1
had_opts=0; [ -f "$INST/options.txt" ] && had_opts=1 && cp "$INST/options.txt" "$SP/options263.before-$TAG"
for f in sodium-options.json sodium-extra-options.json; do [ -f "$INST/config/$f" ] && cp "$INST/config/$f" "$SP/$f.before-$TAG"; done
IRISP="$INST/config/iris.properties"; had_iris=0
[ -f "$IRISP" ] && had_iris=1 && cp "$IRISP" "$SP/iris.properties.before-$TAG"
# ---- 這次測試用的設定
cp "$BUILT" "$JAR" && touch "$JAR.pin" || FAIL=1
if [ "$REAL" = 1 ]; then
  mkdir -p "$INST/config" && printf 'enableShaders=false\nshaderPack=%s\n' "$PACK" > "$IRISP"
  export S1MP1E_REAL=1
else
  mkdir -p "$INST/config" && printf 'enableShaders=true\nshaderPack=%s\n' "$PACK" > "$IRISP"
fi
rm -rf "$SP/shot263-$TAG"; mkdir -p "$SP/shot263-$TAG"
export S1MP1E_SHOT="$(cygpath -w "$SP/shot263-$TAG")" S1MP1E_SHOT_MODE="$MODE" S1MP1E_MIXIN_AUDIT=1 S1MP1E_GRAPHICS_BACKEND="$BACKEND"
export S1MP1E_SHADER_SECTIONS="$SECTIONS" S1MP1E_SHADER_FPS="${FPS:-1}"

start=$(date +%s)
if [ -n "$FAIL" ]; then
  echo "準備步驟失敗：不啟動遊戲，直接還原"
else
  timeout 600 "$LOCALAPPDATA/Programs/S1mp1e/itest.exe" play 26.3 fabric "$(cygpath -w "$MC")" Player > "$SP/itest-$TAG.out" 2>&1
  echo "itest 結束碼 $?，花了 $(( $(date +%s) - start )) 秒（光影包 $PACK，後端 $BACKEND）"
fi

# ---- Essential 放回
if [ -n "$ESS_SRC" ]; then
  mv "$HOLD/$N" "$ESS_SRC"; [ -f "$HOLD/inst-$N" ] && mv "$HOLD/inst-$N" "$INSTJ"
  s1=$(sha256sum "$ESS_SRC" | cut -d' ' -f1); [ "$s0" = "$s1" ] && echo "Essential 已放回（sha256 相符）" || echo "!! ESSENTIAL 的 sha256 不符"
  if [ -n "$i0" ]; then i1=$(sha256sum "$INSTJ" 2>/dev/null | cut -d' ' -f1); [ "$i0" = "$i1" ] && echo "instance 裡的 Essential 已放回（sha256 相符）" || echo "!! instance 裡的 Essential 不符"; fi
fi
# ---- 還原
if [ $had_jar = 1 ]; then cp "$SP/jar263.before-$TAG" "$JAR"; else rm -f "$JAR"; fi
if [ $had_etag = 1 ]; then cp "$SP/etag263.before-$TAG" "$JAR.etag"; fi
[ $had_pin = 0 ] && rm -f "$JAR.pin"
if [ $had_jar = 1 ]; then cmp -s "$SP/jar263.before-$TAG" "$JAR" && echo "模組 jar 已還原" || echo "!! 模組 jar 還原後不符"; else [ -f "$JAR" ] && echo "!! 開發版 jar 還在" || echo "開發版 jar 已移除（原本沒有）"; fi
cmp -s "$SP/modules.json.before-$TAG" "$MODS/modules.json" || { cp "$SP/modules.json.before-$TAG" "$MODS/modules.json"; echo "modules.json 被改過：已還原"; }
if [ $had_opts = 1 ]; then
  cmp -s "$SP/options263.before-$TAG" "$INST/options.txt" || { cp "$SP/options263.before-$TAG" "$INST/options.txt"; echo "options.txt 已還原"; }
else
  [ -f "$INST/options.txt" ] && rm -f "$INST/options.txt" && echo "options.txt 是這次產生的：已移除"
fi
for f in sodium-options.json sodium-extra-options.json; do
  if [ -f "$SP/$f.before-$TAG" ]; then cmp -s "$SP/$f.before-$TAG" "$INST/config/$f" || { cp "$SP/$f.before-$TAG" "$INST/config/$f"; echo "$f 已還原"; }; fi
done
if [ $had_iris = 1 ]; then cp "$SP/iris.properties.before-$TAG" "$IRISP"; echo "iris.properties 已還原"; else rm -f "$IRISP"; echo "iris.properties 已移除（原本沒有）"; fi
[ $VARIANTS = 1 ] && "$PY" -I "$HERE/make_variants.py" "$(cygpath -w "$MC/shaderpacks")" --clean
[ -n "$REF_ZIP" ] && rm -f "$MC/shaderpacks/$PACK" && echo "參考光影包已從 shaderpacks 移除"
[ -n "$REF_ZIP" ] && rm -f "$MC/shaderpacks/$PACK.txt"
for d in "$MC/saves/devshot" "$INST/saves/devshot"; do [ -e "$d" ] && rm -rf "$d" && echo "已刪除 $d"; done

grep -aE "\[DevShot\]|\[S1mp1e\]|\[GPUPROF\]|Exception|Error|error:|Mixin apply failed|InvalidInjection|InjectionError|Iris|iris|[Ss]hader|Properties pre-processing" "$INST/logs/latest.log" \
  | grep -avi "session\|token\|accessToken" > "$SP/devshot-$TAG.txt"
echo "log $(wc -l < "$SP/devshot-$TAG.txt") 行，截圖 $(ls "$SP/shot263-$TAG" | grep -c 'sh-') 張"
grep -a "Properties pre-processing failed" "$SP/devshot-$TAG.txt" | head -1
