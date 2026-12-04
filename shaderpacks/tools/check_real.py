"""Compile the S1mp1e Real renderer's shaders (versions/mc263 assets) offline with the real NVIDIA driver (glslcheck.exe).

RenderPearl compiles Vulkan GLSL with shaderc; the OpenGL driver accepts nearly the same language, so this catches
syntax errors, undeclared names and type mismatches before a 4-minute game run. Differences handled here:
  * `#include <namespace:path>` -> liquidglass: assets/liquidglass/shaders/include/<path>; minecraft: our override in
    assets/minecraft/shaders/include, else the vanilla file; sodium: Sodium's include folder.
  * `layout(push_constant)` (Vulkan only) -> `layout(std140)`.
  * defines per variant (dimension, REAL_TRANSLUCENT, TAA variants, ...) and RENDERPEARL_DEPTH_IS_ZERO_TO_ONE.
usage: python -I check_real.py <out dir> <vanilla shaders dir> <sodium shaders dir>
"""
import os
import re
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ASSETS = os.path.normpath(os.path.join(HERE, "..", "..", "versions", "mc263", "src", "main", "resources", "assets"))
CORE = os.path.join(ASSETS, "liquidglass", "shaders", "core")
EXE = os.path.join(HERE, "glslcheck.exe")


def include_path(name, vanilla, sodium):
    ns, path = name.split(":", 1)
    if ns == "liquidglass":
        return os.path.join(ASSETS, "liquidglass", "shaders", "include", path)
    if ns == "minecraft":
        mine = os.path.join(ASSETS, "minecraft", "shaders", "include", path)
        return mine if os.path.exists(mine) else os.path.join(vanilla, "include", path)
    if ns == "sodium":
        return os.path.join(sodium, "include", path)
    raise ValueError(name)


def resolve(path, ctx, seen):
    out = []
    with open(path, encoding="utf-8") as f:
        for i, line in enumerate(f, 1):
            m = re.match(r'\s*#include\s*<([^>]+)>', line)
            if m:
                # 不去重：同一個檔可能在 #if 的不同分支各 include 一次（檔案自己有 include guard）
                inc = include_path(m.group(1), *ctx)
                out += resolve(inc, ctx, seen)
                continue
            if re.match(r'\s*#version', line) or re.match(r'\s*#extension', line):
                continue
            line = line.replace("layout(push_constant)", "layout(std140)").replace("gl_VertexIndex", "gl_VertexID")
            out.append((line.rstrip("\n"), os.path.basename(path), i))
    return out


def build(path, defines, ctx):
    lines = resolve(path, ctx, set())
    head = ["#version 460", "#define RENDERPEARL_DEPTH_IS_ZERO_TO_ONE"] + [f"#define {d}" for d in defines if d]
    text = "\n".join(head + [l for l, _, _ in lines]) + "\n"
    origin = [("<head>", 0)] * len(head) + [(f, n) for _, f, n in lines]
    return text, origin


def main():
    out, vanilla, sodium = sys.argv[1], sys.argv[2], sys.argv[3]
    ctx = (vanilla, sodium)
    os.makedirs(out, exist_ok=True)
    fs = os.path.join(CORE, "real", "fullscreen.vsh")
    progs = []
    dims = [None, "NETHER", "END"]
    for d in dims:
        for fsh, extra in [("sky", []), ("exposure", []), ("final", []), ("final", ["FINAL_NO_DITHER"]), ("taa_ldr", []),
                           ("taa_ldr", ["MOTION_BLUR"]), ("opaque_half", []), ("gtao", []), ("taa_ldr", ["TAA_BILINEAR"]),
                           ("final", ["FINAL_NO_DITHER", "REAL_BLOOM", "ATMO_TEX"])]:
            progs.append((f"{fsh}{'_' + '_'.join(extra) if extra else ''}_{d or 'ow'}", fs, f"real/{fsh}.fsh", [d] + extra))
    progs.append(("opaque_half_occ", fs, "real/opaque_half.fsh", ["OCCLUSION_MIN"]))
    progs.append(("opaque_half_mask", fs, "real/opaque_half.fsh", ["SKY_MASK"]))
    progs.append(("opaque_half_occ_mask", fs, "real/opaque_half.fsh", ["OCCLUSION_MIN", "SKY_MASK"]))
    for d in dims:
        progs.append((f"final_scene_bloom_{d or 'ow'}", fs, "real/final.fsh", [d, "FINAL_NO_DITHER", "REAL_BLOOM"]))
    for v in ["BLOOM_FIRST", "BLOOM_DOWN", "BLOOM_UP"]:
        progs.append((f"bloom_{v.lower()}", fs, "real/bloom.fsh", [v]))
    for fsh in ["ms_lut", "sky_lut", "atmo_const", "cloud_map", "clouds", "cloud_resolve", "volumetric", "rsm", "hiz", "cloud_shadow", "sky_env"]:
        progs.append((fsh, fs, f"real/{fsh}.fsh", []))
    progs.append(("sky_lut_ab_noms", fs, "real/sky_lut.fsh", ["AB", "AB_NOMS"]))
    progs.append(("sky_env_first", fs, "real/sky_env.fsh", ["SKY_ENV_FIRST"]))
    progs.append(("volumetric_water", fs, "real/volumetric.fsh", ["VOL_WATER"]))   # 鏡頭在水裡（RealPipelines.volumetricWater）
    # 原生解析度的 TAA + 最後合成（RealPipelines.resolveNative / resolveNativeBlur）
    for d in dims:
        progs.append((f"taa_resolve_{d or 'ow'}", fs, "real/taa.fsh", [d, "TAA_RESOLVE", "REAL_BLOOM"]))
    progs.append(("taa_resolve_mb", fs, "real/taa.fsh", ["TAA_RESOLVE", "REAL_BLOOM", "MOTION_BLUR"]))
    progs.append(("terrain_ow_translucent_ab_nouw", "real/terrain.vsh", "real/terrain.fsh",
                  ["USE_VERTEX_COMPRESSION", "REAL_TRANSLUCENT", "AB", "AB_NOUW"]))
    progs.append(("final_scene_ab_nouw", fs, "real/final.fsh", ["FINAL_NO_DITHER", "REAL_BLOOM", "AB", "AB_NOUW"]))
    # 效能探測（S1MP1E_REAL_AB_SETS）：每一個單獨也要能編，這裡一次全開、再各開一個
    probes = ["AB_NOAIR", "AB_NOGFOG", "AB_NOCLOUDTAP", "AB_NOFOGTAP", "AB_NOBLOOMFX", "AB_NOEDGE"]
    progs.append(("final_scene_ab_probes", fs, "real/final.fsh", ["FINAL_NO_DITHER", "REAL_BLOOM", "AB"] + probes))
    for p in probes:
        progs.append((f"final_scene_{p.lower()}", fs, "real/final.fsh", ["FINAL_NO_DITHER", "REAL_BLOOM", "AB", p]))
    progs.append(("sky_ab_flat", fs, "real/sky.fsh", ["AB", "AB_SKYFLAT"]))
    progs.append(("atmo_const_ab", fs, "real/atmo_const.fsh", ["AB", "AB_NOENVIRR"]))
    progs.append(("gtao_ab_nocanopy", fs, "real/gtao.fsh", ["AB", "AB_NOCANOPY"]))
    progs.append(("exposure_ab_nopartial", fs, "real/exposure.fsh", ["AB", "AB_NOPARTIAL"]))
    progs.append(("gtao_ab_nogi", fs, "real/gtao.fsh", ["AB", "AB_NOGI", "AB_NOSSSHADOW"]))
    progs.append(("terrain_solid_matconst", "real/terrain.vsh", "real/terrain.fsh", ["USE_VERTEX_COMPRESSION", "AB", "AB_MATCONST", "AB_SOLIDLEAF"]))
    # 天空介質（RealPipelines.skyMedium）與讀它的最後合成（SKY_MEDIUM）
    progs.append(("sky_medium", fs, "real/sky_medium.fsh", []))
    progs.append(("final_scene_medium", fs, "real/final.fsh", ["FINAL_NO_DITHER", "REAL_BLOOM", "SKY_MEDIUM"]))
    progs.append(("final_medium", fs, "real/final.fsh", ["SKY_MEDIUM"]))
    progs.append(("taa_resolve_medium", fs, "real/taa.fsh", ["TAA_RESOLVE", "REAL_BLOOM", "SKY_MEDIUM"]))
    progs.append(("terrain_ab_norelief", "real/terrain.vsh", "real/terrain.fsh", ["USE_VERTEX_COMPRESSION", "AB", "AB_NORELIEF"]))
    progs.append(("terrain_ab_noaosplit","real/terrain.vsh", "real/terrain.fsh", ["USE_VERTEX_COMPRESSION", "ALPHA_CUTOUT 0.5", "AB", "AB_NOAOSPLIT"]))
    # Vulkan 後端的地形（REAL_FINE_DERIV：水面反射一個 quad 找一次）
    for lite in [[], ["REAL_LITE"], ["REAL_LITE", "REAL_MID"]]:
        progs.append((f"terrain_tr_fine{'_' + '_'.join(x.lower() for x in lite) if lite else ''}", "real/terrain.vsh", "real/terrain.fsh",
                      ["USE_VERTEX_COMPRESSION", "REAL_TRANSLUCENT", "REAL_FINE_DERIV"] + lite))
    progs.append(("terrain_solid_fine", "real/terrain.vsh", "real/terrain.fsh", ["USE_VERTEX_COMPRESSION", "REAL_FINE_DERIV"]))
    # Vulkan 的地形管線（REAL_VK + REAL_FINE_DERIV + REAL_VRS）：多讀貼圖的那幾段只編在這裡（OpenGL 只有 12 個貼圖單元）
    vk = ["USE_VERTEX_COMPRESSION", "REAL_VK", "REAL_FINE_DERIV"]
    for dd in [None, "NETHER", "END"]:
        tag = dd.lower() if dd else "ow"
        progs.append((f"terrain_vk_solid_full_{tag}", "real/terrain.vsh", "real/terrain.fsh", vk + ([dd] if dd else [])))
        progs.append((f"terrain_vk_solid_mid_{tag}", "real/terrain.vsh", "real/terrain.fsh", vk + ["REAL_LITE", "REAL_MID"] + ([dd] if dd else [])))
        progs.append((f"terrain_vk_translucent_full_{tag}", "real/terrain.vsh", "real/terrain.fsh", vk + ["REAL_TRANSLUCENT"] + ([dd] if dd else [])))
        progs.append((f"terrain_vk_translucent_lite_{tag}", "real/terrain.vsh", "real/terrain.fsh", vk + ["REAL_TRANSLUCENT", "REAL_LITE"] + ([dd] if dd else [])))
    progs.append(("terrain_vk_cutout_full", "real/terrain.vsh", "real/terrain.fsh", vk + ["ALPHA_CUTOUT 0.5"]))
    # 遠處的雲隙光（預設不開，AB_FARSHAFTS）
    progs.append(("volumetric_ab_farshafts", fs, "real/volumetric.fsh", ["AB", "AB_FARSHAFTS"]))
    progs.append(("sky_medium_ab_farshafts", fs, "real/sky_medium.fsh", ["AB", "AB_FARSHAFTS"]))
    progs.append(("final_ab_farshafts", fs, "real/final.fsh", ["FINAL_NO_DITHER", "REAL_BLOOM", "AB", "AB_FARSHAFTS"]))
    # 2026-12-03：頂點那一側的探測、水面倒影的 A/B
    progs.append(("terrain_ab_cullall", "real/terrain.vsh", "real/terrain.fsh", ["USE_VERTEX_COMPRESSION", "AB", "AB_CULLALL"]))
    progs.append(("terrain_ab_vsnull", "real/terrain.vsh", "real/terrain.fsh", ["USE_VERTEX_COMPRESSION", "AB", "AB_VSNULL", "AB_NOBLOCKSPEC"]))
    progs.append(("terrain_ow_translucent_ab_waterprobe", "real/terrain.vsh", "real/terrain.fsh",
                  ["USE_VERTEX_COMPRESSION", "REAL_TRANSLUCENT", "AB", "AB_NOCAUSTICS", "AB_FLATWATER", "AB_NOWROUGH"]))
    progs.append(("terrain_lite_ab_snowsparkle", "real/terrain.vsh", "real/terrain.fsh", ["USE_VERTEX_COMPRESSION", "REAL_LITE", "AB", "AB_SNOWSPARKLE"]))
    progs.append(("terrain_ab_vsposonly", "real/terrain.vsh", "real/terrain.fsh", ["USE_VERTEX_COMPRESSION", "ALPHA_CUTOUT 0.5", "AB", "AB_VSPOSONLY"]))
    progs.append(("terrain_ow_translucent_ab_refl", "real/terrain.vsh", "real/terrain.fsh",
                  ["USE_VERTEX_COMPRESSION", "REAL_TRANSLUCENT", "AB", "AB_NOREFLOCC", "AB_SSRCAP"]))
    progs.append(("terrain_tr_fine_ab_ssrfull", "real/terrain.vsh", "real/terrain.fsh",
                  ["USE_VERTEX_COMPRESSION", "REAL_TRANSLUCENT", "REAL_FINE_DERIV", "SSR_QUAD"]))
    # 原生解析度的 TAA（RealPipelines.resolveQuad / resolveQuadBlur）
    progs.append(("taa_ldr_quad", fs, "real/taa_ldr.fsh", ["TAA_QUAD"]))
    progs.append(("taa_ldr_quad_mb", fs, "real/taa_ldr.fsh", ["TAA_QUAD", "MOTION_BLUR"]))
    progs.append(("rsm_end", fs, "real/rsm.fsh", ["END"]))
    progs.append(("bh_lut", fs, "real/bh_lut.fsh", ["END"]))
    progs.append(("bh_lut_first", fs, "real/bh_lut.fsh", ["END", "BH_FIRST"]))
    sod = ["USE_VERTEX_COMPRESSION"]
    for d in dims:
        for extra in [[], ["ALPHA_CUTOUT 0.5"], ["REAL_TRANSLUCENT"]]:
            # 三個版本（Real.terrainVariant）：完整、晴天（REAL_LITE）、中間（REAL_LITE + REAL_MID：加回手持光源、彩色方塊光）
            for lite in [[], ["REAL_LITE"], ["REAL_LITE", "REAL_MID"]]:
                progs.append((f"terrain_{d or 'ow'}_{'_'.join(e.split()[0] for e in extra) or 'solid'}{'_' + '_'.join(x.lower() for x in lite) if lite else ''}",
                              "real/terrain.vsh", "real/terrain.fsh", sod + [d] + extra + lite))
    progs.append(("terrain_ow_cutout_aniso", "real/terrain.vsh", "real/terrain.fsh", sod + ["ALPHA_CUTOUT 0.5", "REAL_ANISO"]))
    progs.append(("terrain_ow_translucent_r11", "real/terrain.vsh", "real/terrain.fsh", sod + ["REAL_TRANSLUCENT", "SCENE_R11"]))
    progs.append(("terrain_ab_noplants", "real/terrain.vsh", "real/terrain.fsh", sod + ["ALPHA_CUTOUT 0.5", "AB", "AB_NOPLANTS"]))
    progs.append(("terrain_ab_noleaves_tr", "real/terrain.vsh", "real/terrain.fsh", sod + ["REAL_TRANSLUCENT", "AB", "AB_NOLEAVES"]))
    progs.append(("terrain_end_solid_r11", "real/terrain.vsh", "real/terrain.fsh", sod + ["END", "SCENE_R11"]))
    progs.append(("terrain_ow_cutout_atex", "real/terrain.vsh", "real/terrain.fsh", sod + ["ALPHA_CUTOUT 0.5", "ATMO_TEX"]))
    ab4 = ["AB", "AB_NOSH", "AB_NOLEAF", "AB_NOMAT", "AB_NOHELD", "AB_NOGRASSVAR", "AB_NOFORWARD"]
    progs.append(("terrain_ow_cutout_ab4", "real/terrain.vsh", "real/terrain.fsh", sod + ["ALPHA_CUTOUT 0.5"] + ab4))
    progs.append(("terrain_ow_solid_ab4", "real/terrain.vsh", "real/terrain.fsh", sod + ab4))
    progs.append(("final_scene_ab_noglare", fs, "real/final.fsh", ["FINAL_NO_DITHER", "REAL_BLOOM", "AB", "AB_NOGLARE", "AB_OLDMIE"]))
    progs.append(("final_scene_ab_nosea", fs, "real/final.fsh", ["FINAL_NO_DITHER", "REAL_BLOOM", "AB", "AB_NOSEA", "AB_OLDTONEMAP"]))
    progs.append(("terrain_ow_translucent_atex", "real/terrain.vsh", "real/terrain.fsh", sod + ["REAL_TRANSLUCENT", "ATMO_TEX"]))
    for d in dims:
        progs.append((f"sky_r11_{d or 'ow'}", fs, "real/sky.fsh", [d, "SCENE_R11"]))
    for extra in [[], ["REAL_SHADOW_CUTOUT"], ["REAL_SHADOW_TRANSLUCENT"]]:
        progs.append((f"shadow_{'_'.join(extra) or 'solid'}", "real/shadow.vsh", "real/shadow.fsh", sod + extra))
    for d in dims:   # 第一人稱的手（RealPipelines.adaptHand）：打完光自己做曝光與 AgX
        for extra in [["HAND_LDR"], ["HAND_LDR", "ALPHA_CUTOUT 0.1"], ["HAND_LDR", "GLINT"], ["HAND_LDR", "HAND_VERTEX"], ["HAND_LDR", "HAND_VERTEX", "ALPHA_CUTOUT 0.1"], ["HAND_LDR", "HAND_VERTEX", "GLINT"], ["HAND_LDR", "HAND_VERTEX", "GLINT", "GLINT_SPECIAL"], ["HAND_LDR", "GLINT", "GLINT_SPECIAL"]]:
            progs.append((f"entity_hand_{d or 'ow'}_{'_'.join(e.split()[0] for e in extra[1:]) or 'plain'}",
                          "real/entity.vsh", "real/entity.fsh", [d] + extra))
    for d in dims:
        for extra in [[], ["ALPHA_CUTOUT 0.1"], ["EMISSIVE"], ["GLINT"], ["NO_OVERLAY"]]:
            progs.append((f"entity_{d or 'ow'}_{'_'.join(e.split()[0] for e in extra) or 'plain'}",
                          "real/entity.vsh", "real/entity.fsh", [d] + extra))
    # 雨天平坦天空的著色率（AB_RAINFLATFULL = 以前）、遠景追蹤的舊寫法（AB_FAROLD）
    progs.append(("rate_ab_rainflatfull", fs, "real/rate.fsh", ["REAL_STAR_SPRITES", "AB", "AB_RAINFLATFULL"]))
    progs.append(("far_ab_old", "real/far.vsh", "real/far.fsh", ["SCENE_R11", "AB", "AB_FAROLD"]))
    # 粗著色的水面二分 2 次（AB_SSRBIS4 = 以前）、TAA 只轉頭時不讀深度（AB_TAADEPTH = 以前）
    progs.append(("taa_ldr_ab_taadepth", fs, "real/taa_ldr.fsh", ["MOTION_FIR", "REAL_RATE", "gl_ShadingRateEXT 5", "AB", "AB_TAADEPTH"]))
    # 天空光等級 0 的捷徑（AB_LMY002 = 以前的死碼門檻）、水下天空格子的著色率（AB_UWPOSTFULL = 以前）
    progs.append(("terrain_full_ab_lmy002", "real/terrain.vsh", "real/terrain.fsh", ["USE_VERTEX_COMPRESSION", "AB", "AB_LMY002"]))
    progs.append(("terrain_tr_ab_lmy002", "real/terrain.vsh", "real/terrain.fsh", ["USE_VERTEX_COMPRESSION", "REAL_TRANSLUCENT", "AB", "AB_LMY002"]))
    progs.append(("rate_ab_uwpostfull", fs, "real/rate.fsh", ["REAL_STAR_SPRITES", "AB", "AB_UWPOSTFULL"]))
    # 遠處的水坑不步進（AB_SSRFAR = 以前）
    progs.append(("terrain_full_ab_ssrfar", "real/terrain.vsh", "real/terrain.fsh", ["USE_VERTEX_COMPRESSION", "AB", "AB_SSRFAR"]))
    # 卷積雲的舊鋪法（AB_OLDCIRROCU）
    progs.append(("clouds_ab_oldcirrocu", fs, "real/clouds.fsh", ["AB", "AB_OLDCIRROCU"]))
    # 生物的深度預先 pass（RealPipelines.entityPrepass）：只寫深度的那一遍、EQUAL 打光的那一遍
    for d in dims:
        for extra in [["ENTITY_PREPASS"], ["ENTITY_PREPASS", "ALPHA_CUTOUT 0.1"], ["ENTITY_EQ"], ["ENTITY_EQ", "ALPHA_CUTOUT 0.1"], ["ENTITY_EQ", "NO_OVERLAY"]]:
            progs.append((f"entity_{d or 'ow'}_{'_'.join(e.split()[0] for e in extra).lower()}", "real/entity.vsh", "real/entity.fsh", [d] + extra))
    # 生物的效能探測（AB_ENTNOSHADOW / AB_ENTNOES / AB_ENTFLAT）
    for probe in ["AB_ENTNOSHADOW", "AB_ENTNOES", "AB_ENTFLAT"]:
        progs.append((f"entity_ab_{probe.lower()}", "real/entity.vsh", "real/entity.fsh", ["ALPHA_CUTOUT 0.1", "AB", probe]))
    progs.append(("lightning", os.path.join(vanilla, "core", "rendertype_lightning.vsh"), "real/lightning.fsh", []))
    # 雨、雪（RealPipelines.adapt 的 weather）
    for extra in [["S1MP1E_HDR"], ["S1MP1E_HDR", "SCENE_R11"]]:
        progs.append((f"weather_{'_'.join(extra)}", "real/weather.vsh", "real/weather.fsh", extra))
        progs.append((f"particle_{'_'.join(extra)}", "real/particle.vsh", "real/particle.fsh", extra))
    # 實體的影子圖（RealPipelines.entityShadow）：原版實體管線的 #define 照抄；不投影子的是 SHADOW_SKIP
    for extra in [[], ["ALPHA_CUTOUT 0.1"], ["ALPHA_CUTOUT 0.1", "APPLY_TEXTURE_MATRIX"], ["NO_OVERLAY"], ["SHADOW_SKIP"]]:
        progs.append((f"entity_shadow_{'_'.join(e.split()[0] for e in extra) or 'plain'}",
                      "real/entity_shadow.vsh", "real/entity_shadow.fsh", extra))

    # 著色率附件（RealPipelines.Passes.rate）與讀它的 TAA
    for d in dims:
        progs.append((f"rate_{d or 'ow'}", fs, "real/rate.fsh", [d]))
    progs.append(("final_scene_rate", fs, "real/final.fsh", ["FINAL_NO_DITHER", "REAL_BLOOM", "SKY_MEDIUM", "REAL_RATE", "gl_ShadingRateEXT 5"]))
    progs.append(("rate_out", fs, "real/rate_out.fsh", []))
    progs.append(("taa_ldr_fir", fs, "real/taa_ldr.fsh", ["MOTION_FIR", "REAL_RATE", "gl_ShadingRateEXT 5"]))
    progs.append(("taa_ldr_quad_fir", fs, "real/taa_ldr.fsh", ["MOTION_FIR", "TAA_QUAD"]))
    progs.append(("taa_ldr_ab_nosharp", fs, "real/taa_ldr.fsh", ["AB", "AB_NOSHARP"]))
    progs.append(("taa_ldr_rate_mb", fs, "real/taa_ldr.fsh", ["REAL_RATE", "MOTION_BLUR", "gl_ShadingRateEXT 5"]))
    progs.append(("taa_ldr_quad_rate", fs, "real/taa_ldr.fsh", ["TAA_QUAD", "REAL_RATE", "gl_ShadingRateEXT 5"]))
    progs.append(("taa_ldr_quad_rate_mb", fs, "real/taa_ldr.fsh", ["TAA_QUAD", "REAL_RATE", "MOTION_BLUR", "gl_ShadingRateEXT 5"]))
    progs.append(("far_ab", "real/far.vsh", "real/far.fsh", ["SCENE_R11", "AB", "AB_NOVOX", "AB_NOTSH", "AB_NOCROWN"]))
    progs.append(("terrain_tr_ab_nowrough", "real/terrain.vsh", "real/terrain.fsh", ["USE_VERTEX_COMPRESSION", "REAL_TRANSLUCENT", "AB", "AB_NOWROUGH"]))
    # 遠景地形（RealPipelines.far）
    for extra in [[], ["SCENE_R11"], ["SCENE_R11", "ATMO_TEX"], ["FAR_SOLID", "SCENE_R11"]]:
        progs.append((f"far{'_' + '_'.join(x.lower() for x in extra) if extra else ''}", "real/far.vsh", "real/far.fsh", extra))
    # 雨絲、雪片（RealPipelines.rain，RealRain）
    for extra in [[], ["ATMO_TEX"]]:
        progs.append((f"rain{'_' + '_'.join(x.lower() for x in extra) if extra else ''}", "real/rain.vsh", "real/rain.fsh", extra))
    # 星星的光點（RealPipelines.starsPipeline）與搭配它的天空、著色率（REAL_STAR_SPRITES）
    for extra in [[], ["ATMO_TEX"]]:
        progs.append((f"stars{'_' + '_'.join(x.lower() for x in extra) if extra else ''}", "real/stars.vsh", "real/stars.fsh", extra))
    progs.append(("sky_star_sprites", fs, "real/sky.fsh", ["SCENE_R11", "REAL_STAR_SPRITES"]))
    progs.append(("rate_star_sprites", fs, "real/rate.fsh", ["REAL_STAR_SPRITES"]))
    # 2026-12-03 夜空：星星提早剔除（AB_STARLATECULL = 以前）、黑洞外圈的著色率（AB_BHRING68 = 以前）
    progs.append(("stars_ab_latecull", "real/stars.vsh", "real/stars.fsh", ["AB", "AB_STARLATECULL"]))
    progs.append(("rate_star_sprites_ab_bhring68", fs, "real/rate.fsh", ["REAL_STAR_SPRITES", "AB", "AB_BHRING68"]))
    # 真實感（2026-12-03）：地面反彈光分天空 / 日月兩半（AB_OPENBOUNCE = 以前）、逆光草的光澤、雨滴水花只在硬表面
    progs.append(("atmo_const_ab_openbounce", fs, "real/atmo_const.fsh", ["AB", "AB_OPENBOUNCE"]))
    progs.append(("terrain_full_ab_realism", "real/terrain.vsh", "real/terrain.fsh", ["USE_VERTEX_COMPRESSION", "AB", "AB_NOGRASSSHEEN", "AB_RINGSALL", "AB_OPENBOUNCE"]))

    listing, maps = [], {}
    for label, vsh, fsh, defines in progs:
        files = []
        for stage, src in (("vs", vsh), ("fs", fsh)):
            p = src if os.path.isabs(src) else os.path.join(CORE, src)
            text, origin = build(p, defines + (["VERTEX"] if stage == "vs" else ["FRAGMENT"]), ctx)
            dst = os.path.join(out, f"{label}.{stage}.glsl")
            with open(dst, "w", encoding="utf-8", newline="\n") as f:
                f.write(text)
            maps[dst] = origin
            files.append(dst)
        listing.append(f"{label}|{files[0]}|{files[1]}")
    lst = os.path.join(out, "programs.txt")
    with open(lst, "w", encoding="utf-8") as f:
        f.write("\n".join(listing) + "\n")
    r = subprocess.run([EXE, lst], capture_output=True, text=True, errors="replace")
    report = r.stdout + r.stderr
    # map "0(123)" style line numbers back to file:line
    def remap(m):
        return m.group(0)
    print(report.strip()[:20000])
    sys.exit(r.returncode)


if __name__ == "__main__":
    main()
