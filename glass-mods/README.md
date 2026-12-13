# S1mp1e Liquid-Glass Mods — prebuilt backups

Ready-to-run builds of the S1mp1e liquid-glass UI client, one jar per Minecraft
version. These are the exact jars the S1mp1e launcher deploys; the source for each
lives under [`../versions/`](../versions) (e.g. `versions/mc1211` → `glass-1.21.1.jar`).

Fair-play only: renders/UI (Apple-style refractive glass on the HUD, inventory,
tooltips and buttons). No tint, no gameplay hooks.

| Jar | MC | Loader |
|-----|----|--------|
| `glass-1.8.9.jar`  | 1.8.9  | Forge (coremod) |
| `glass-1.8.9-ornithe.jar` | 1.8.9 | Ornithe (Fabric Loader, Java 25) — source `versions/mc189o` |
| `glass-1.8.9-forgecompat.jar` | 1.8.9 | Ornithe — S1mp1e Forge 1.8.9 compat layer (loads Forge 1.8.9 mods on Ornithe; bundles Forge 11.15.1.2318, LGPL-2.1) — source `versions/forge189o` |
| `glass-1.12.2.jar` | 1.12.2 | Forge (coremod) |
| `glass-1.13.2.jar` | 1.13.2 | Fabric |
| `glass-1.14.4.jar` | 1.14.4 | Fabric |
| `glass-1.15.2.jar` | 1.15.2 | Fabric |
| `glass-1.16.5.jar` | 1.16.5 | Fabric |
| `glass-1.17.1.jar` | 1.17.1 | Fabric |
| `glass-1.18.2.jar` | 1.18.2 | Fabric |
| `glass-1.19.2.jar` | 1.19.2 | Fabric |
| `glass-1.20.1.jar` | 1.20.1 | Fabric |
| `glass-1.21.1.jar` | 1.21.1, 1.21 | Fabric (1.21 has no jar of its own: the launcher runs this one there, see `GLASS_SHARED` in `src-tauri/src/install.rs`) |
| `glass-1.21.3.jar` | 1.21.3, 1.21.2 | Fabric (Yarn, source `versions/mc1213`, from `mc1214`; 1.21.2 runs it through `GLASS_SHARED`) |
| `glass-1.21.4.jar` | 1.21.4 | Fabric (Yarn, source `versions/mc1214`, ported from `mc1211`) |
| `glass-1.21.5.jar` | 1.21.5 | Fabric (Yarn, source `versions/mc1215`, from `mc1214`; its glass draws with raw GL through `GlCompat` on the new GPU device) |
| `glass-1.21.8.jar` | 1.21.8, 1.21.7, 1.21.6 | Fabric (Mojang mappings, source `versions/mc1218`; one jar runs all three, 1.21.6 and 1.21.7 through `GLASS_SHARED`) |
| `glass-1.21.10.jar` | 1.21.10, 1.21.9 | Fabric (Mojang mappings, source `versions/mc12110`; 1.21.9 runs it through `GLASS_SHARED`) |
| `glass-1.21.11.jar` | 1.21.11 | Fabric (Mojang mappings, source `versions/mc12111`; 1.21.11 only — its GUI, sampler and shader-uniform APIs already follow 26.x) |
| `glass-26.2.jar`   | 26.2   | Fabric |
| `glass-26.3.jar`   | 26.3   | Fabric |
| `glass-26.4.jar`   | 26.4   | Fabric (Mojang mappings, source `versions/mc264`, ported from `mc263`) |

Fonts: the 26.3 and 26.4 jars draw text in **Noto Sans TC** (SIL Open Font License 1.1, its licence ships next to it
as `assets/s1mp1e/font/OFL.txt`). Apple's PingFang is not shipped: its licence does not allow redistribution. A
PingFang TC the player installed on their own PC is used instead when present (`dev.s1mp1e.client.gui.TextFont`).
The glyph buttons use the launcher's own symbols, not SF Symbols.

## ⚠️ Fabric builds HARD-DEPEND on Fabric API

The glass shaders ship as `assets/minecraft/shaders/core/s1mp1e_glass*.json`. Those
assets only enter the game's `ResourceManager` because **Fabric API's
`fabric-resource-loader-v0`** registers each mod's `assets/` as a resource pack —
plain `fabric-loader` does **not** do this on its own.

So on any Fabric version, if Fabric API is missing from the launched mod set, the
resource reload comes up `vanilla` only and every glass shader fails with:

```
[S1mp1e] s1mp1e_glass unavailable: Invalid shaders/core/s1mp1e_glass.json: File not found
```

…and **no glass renders** (the mod still loads and runs — it just can't find its
shaders). This was the root cause of the "1.21.1 has no glass, every other version
does" bug: every other version's mod folder shipped a matching `fabric-api-*.jar`,
but 1.21.1's was empty.

**Fix / requirement:** put a version-matched `fabric-api-*.jar` in the same mods
folder as the glass jar. The Forge builds (1.8.9 / 1.12.2) have no such dependency.

Sodium is supported (the glass renderer uses the managed shader pipeline, so it stays
Sodium-safe) but not required.

## 1.8.9 on Ornithe (launcher: 1.8.9 + Fabric)

The launcher's 1.8.9 "Fabric" line is Ornithe gen2 (Fabric Loader 0.19.3, calamus intermediary)
on Java 25 with Pylon (LWJGL3/SDL3 window layer), OSL and Argentum (performance engine), plus
`glass-1.8.9-ornithe.jar` and `glass-1.8.9-forgecompat.jar` from here. Pylon/OSL/Argentum are
downloaded by the launcher from their own release pages with pinned sha1s (`src-tauri/src/ornithe.rs`);
Argentum has no license, so it is never redistributed here. Forge 1.8.9 mods in
`s1mp1e-mods/1.8.9/` keep working on this line through the compat layer. 1.8.9 + Forge remains
available as the classic fallback (`glass-1.8.9.jar`).
