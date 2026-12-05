//! What a crash points at, read from the crash report, the end of the game's log and an hs_err file: the mods named
//! as the cause (Fabric's "Suspected Mods", a mixin that failed to apply, an entrypoint that threw, Forge's "Caught
//! exception from" / "has failed to load correctly"), the graphics driver a native crash happened in, whether the
//! S1mp1e mod is on the failing stack, and running out of memory. Plain text in, facts out: the engine turns them into
//! the fixes it offers.

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Diagnosis {
    /// mod ids (lower case) named as the cause, most certain first, no repeats
    pub suspects: Vec<String>,
    /// the graphics driver of a native crash ("NVIDIA", "AMD", "Intel")
    pub driver: Option<&'static str>,
    /// the failing stack goes through the S1mp1e mod
    pub glass: bool,
    pub oom: bool,
}

/// Mod ids every crash mentions without being the cause.
const NOT_SUSPECTS: &[&str] = &["minecraft", "java", "fabricloader", "fabric-loader", "forge", "fml", "mcp", "mixinextras", "none"];

fn is_id(s: &str) -> bool {
    !s.is_empty() && s.len() <= 64 && s.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '_' | '-' | '.'))
}

fn push(out: &mut Vec<String>, id: &str) {
    let id = id.trim().trim_matches(|c| c == '\'' || c == '"' || c == '`').to_ascii_lowercase();
    if is_id(&id) && !NOT_SUSPECTS.contains(&id.as_str()) && !out.contains(&id) {
        out.push(id);
    }
}

/// The text in the last "(...)" of `line`.
fn last_paren(line: &str) -> Option<&str> {
    let end = line.rfind(')')?;
    let start = line[..end].rfind('(')?;
    Some(&line[start + 1..end])
}

pub fn diagnose(text: &str) -> Diagnosis {
    let mut d = Diagnosis::default();
    let lines: Vec<&str> = text.lines().collect();
    for (i, raw) in lines.iter().enumerate() {
        let line = raw.trim();
        // Fabric (crash reports since 1.20): "Suspected Mods:" then indented "Name (id), Version: …" lines, or on one line
        if let Some(rest) = line.strip_prefix("Suspected Mods:").or_else(|| line.strip_prefix("Suspected Mod:")) {
            if let Some(id) = last_paren(rest) {
                push(&mut d.suspects, id);
            }
            for next in lines.iter().skip(i + 1).take(12) {
                if !(next.starts_with('\t') || next.starts_with("  ")) || next.trim().is_empty() {
                    break;
                }
                let n = next.trim();
                if n.starts_with("Issue tracker") || n.starts_with("Source") || n.starts_with("Homepage") {
                    continue;
                }
                if let Some(id) = n.split(", Version").next().and_then(last_paren) {
                    push(&mut d.suspects, id);
                }
            }
        }
        // a mixin that could not be applied: "Mixin apply for mod sodium failed …", "… from mod sodium failed injection check"
        if let Some(rest) = line.split("Mixin apply for mod ").nth(1) {
            push(&mut d.suspects, rest.split_whitespace().next().unwrap_or(""));
        }
        if line.contains("Mixin") || line.contains("mixin") {
            if let Some(rest) = line.split(" from mod ").nth(1) {
                push(&mut d.suspects, rest.split(|c: char| c.is_whitespace() || c == ']' || c == ',').next().unwrap_or(""));
            }
        }
        // Fabric: "Could not execute entrypoint stage 'client' due to errors, provided by 'modid'!"
        if let Some(rest) = line.split("provided by '").nth(1) {
            if line.contains("entrypoint") {
                push(&mut d.suspects, rest.split('\'').next().unwrap_or(""));
            }
        }
        // Forge: "Caught exception from Name (modid)", "Name (modid) has failed to load correctly"
        if let Some(rest) = line.split("Caught exception from ").nth(1) {
            if let Some(id) = last_paren(rest) {
                push(&mut d.suspects, id);
            }
        }
        if line.contains("has failed to load correctly") {
            if let Some(id) = last_paren(line.split(" has failed").next().unwrap_or("")) {
                push(&mut d.suspects, id);
            }
        }
        if line.contains("java.lang.OutOfMemoryError") {
            d.oom = true;
        }
        // the S1mp1e mod on a stack ("at dev.s1mp1e…", its mixin handlers in other classes)
        if (line.starts_with("at ") || line.contains("Mixin")) && (line.contains("dev.s1mp1e") || line.contains("com.seagull.liquidglass")) {
            d.glass = true;
        }
        // hs_err: "# Problematic frame:" then "# C  [nvoglv64.dll+0x…]"
        if line.contains("Problematic frame") {
            if let Some(frame) = lines.get(i + 1) {
                d.driver = driver_of(&frame.to_ascii_lowercase());
            }
        }
    }
    d
}

fn driver_of(frame: &str) -> Option<&'static str> {
    if ["nvoglv64", "nvwgf2um", "nvd3dum", "nvoglv32", "nvcuda"].iter().any(|n| frame.contains(n)) {
        Some("NVIDIA")
    } else if ["atio6axx", "atig6pxx", "atioglxx", "amdvlk", "amdxx", "aticfx"].iter().any(|n| frame.contains(n)) {
        Some("AMD")
    } else if ["ig9icd", "ig7icd", "ig75icd", "igxelpicd", "igc64", "igdumdim"].iter().any(|n| frame.contains(n)) {
        Some("Intel")
    } else {
        None
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fabric_suspected_mods() {
        let t = "---- Minecraft Crash Report ----\n// Oops.\n\nDescription: Rendering overlay\n\njava.lang.NullPointerException\n\tat net.minecraft.class_310.method_1523(class_310.java:1234)\n\n-- Head --\nThread: Render thread\nSuspected Mods: \n\tSodium (sodium), Version: 0.6.0+mc1.21.1\n\t\tIssue tracker URL: https://github.com/CaffeineMC/sodium/issues\n\tFabric API (fabric-api), Version: 0.100.0\nStacktrace:\n";
        assert_eq!(diagnose(t).suspects, vec!["sodium", "fabric-api"]);
        assert!(diagnose("Suspected Mods: NONE").suspects.is_empty());
        assert_eq!(diagnose("Suspected Mod: Iris (iris), Version: 1.7").suspects, vec!["iris"]);
    }

    #[test]
    fn mixins_entrypoints_and_forge() {
        let t = "Caused by: org.spongepowered.asm.mixin.transformer.throwables.MixinTransformerError: An unexpected critical error was encountered\nCaused by: org.spongepowered.asm.mixin.throwables.MixinApplyError: Mixin [lithium.mixins.json:world.MixinWorld] from mod lithium failed injection check";
        assert_eq!(diagnose(t).suspects, vec!["lithium"]);
        assert_eq!(diagnose("Mixin apply for mod xaerominimap failed xaerominimap.mixins.json:X").suspects, vec!["xaerominimap"]);
        let e = "java.lang.RuntimeException: Could not execute entrypoint stage 'client' due to errors, provided by 'modmenu'!";
        assert_eq!(diagnose(e).suspects, vec!["modmenu"]);
        let f = "[main/ERROR] [FML]: Caught exception from Xaero's Minimap (xaerominimap)\nOptiFine (optifine) has failed to load correctly";
        assert_eq!(diagnose(f).suspects, vec!["xaerominimap", "optifine"]);
        // the loader and the game are never suspects
        assert!(diagnose("Mixin [x.json:Y] from mod minecraft failed").suspects.is_empty());
    }

    #[test]
    fn glass_driver_and_memory() {
        let t = "java.lang.IllegalStateException\n\tat dev.s1mp1e.glass.GlassRenderer.draw(GlassRenderer.java:88)\n\tat net.minecraft.class_757.method_3192";
        assert!(diagnose(t).glass);
        assert!(!diagnose("\tat net.minecraft.class_757.method_3192").glass);
        let hs = "# A fatal error has been detected by the Java Runtime Environment:\n#\n# Problematic frame:\n# C  [nvoglv64.dll+0xb2c1f4]\n";
        assert_eq!(diagnose(hs).driver, Some("NVIDIA"));
        assert_eq!(diagnose("# Problematic frame:\n# C  [atio6axx.dll+0x1]").driver, Some("AMD"));
        assert_eq!(diagnose("# Problematic frame:\n# J 1234 c2 java.lang.Foo.bar()").driver, None);
        assert!(diagnose("java.lang.OutOfMemoryError: Java heap space").oom);
    }
}
