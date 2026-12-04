import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

/**
 * S1mp1e Real 著色器的離線檢查：用遊戲同一個編譯器（LWJGL 的 shaderc，RenderPearl 的 GlslCompiler 一樣的選項：Vulkan 1.2、
 * RENDERPEARL_DEPTH_IS_ZERO_TO_ONE）把一個 .vsh / .fsh 編成 SPIR-V。glslcheck.exe（OpenGL 驅動）編不了網格著色器
 * （GL_EXT_mesh_shader 只有 Vulkan），網格著色器用這個檢查。
 *
 * <pre>
 * java -cp "lwjgl-3.4.3.jar;lwjgl-3.4.3-natives-windows.jar;lwjgl-shaderc-3.4.3.jar;lwjgl-shaderc-3.4.3-natives-windows.jar" \
 *      -Dassets=&lt;versions/mc263/src/main/resources/assets&gt; -Dsodium=&lt;Sodium 的 shaders 資料夾&gt; -Dvanilla=&lt;原版 shaders 資料夾&gt; \
 *      ShadercCheck.java &lt;vert|frag|mesh|task&gt; &lt;檔案&gt; [DEFINE[=值] ...]
 * </pre>
 * #include &lt;命名空間:路徑&gt; 照 RenderPearl 的規則就地展開（liquidglass → assets/liquidglass/shaders/include，sodium → Sodium 的
 * include，minecraft → 我們覆寫的 include，沒有就用原版的）。錯誤訊息的行號是展開後的，後面印出那一行和它原本在哪個檔案。
 */
public class ShadercCheck {
    private static Path assets, sodium, vanilla;
    private static final List<String> ORIGIN = new ArrayList<>();
    private static final Pattern INCLUDE = Pattern.compile("\\s*#include\\s*<([^>]+)>.*");

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.out.println("usage: ShadercCheck <vert|frag|mesh|task> <file> [DEFINE[=value] ...]");
            System.exit(2);
        }
        assets = Paths.get(System.getProperty("assets"));
        sodium = System.getProperty("sodium") != null ? Paths.get(System.getProperty("sodium")) : null;
        vanilla = System.getProperty("vanilla") != null ? Paths.get(System.getProperty("vanilla")) : null;
        Path file = Paths.get(args[1]);
        StringBuilder src = new StringBuilder();
        resolve(file, src);
        int kind = switch (args[0]) {
            case "vert" -> Shaderc.shaderc_vertex_shader;
            case "frag" -> Shaderc.shaderc_fragment_shader;
            case "mesh" -> Shaderc.shaderc_mesh_shader;
            case "task" -> Shaderc.shaderc_task_shader;
            default -> throw new IllegalArgumentException(args[0]);
        };
        long opt = Shaderc.shaderc_compile_options_initialize();
        Shaderc.shaderc_compile_options_set_target_env(opt, Shaderc.shaderc_target_env_vulkan, 4202496);   // Vulkan 1.2
        Shaderc.shaderc_compile_options_set_auto_bind_uniforms(opt, true);
        Shaderc.shaderc_compile_options_set_optimization_level(opt, Shaderc.shaderc_optimization_level_zero);
        Shaderc.shaderc_compile_options_add_macro_definition(opt, "RENDERPEARL_DEPTH_IS_ZERO_TO_ONE", "");
        StringBuilder defs = new StringBuilder();
        for (int i = 2; i < args.length; i++) {
            String[] kv = args[i].split("=", 2);
            Shaderc.shaderc_compile_options_add_macro_definition(opt, kv[0], kv.length > 1 ? kv[1] : "");
            defs.append(' ').append(args[i]);
        }
        long compiler = Shaderc.shaderc_compiler_initialize();
        // 原始碼放在自己配置的記憶體（和 GlslCompiler 一樣）：CharSequence 版本放在 MemoryStack 上，展開後的地形著色器超過 64 KB
        ByteBuffer srcBuf = MemoryUtil.memUTF8(src, false);
        ByteBuffer nameBuf = MemoryUtil.memUTF8(file.getFileName().toString());
        ByteBuffer entryBuf = MemoryUtil.memUTF8("main");
        long result = Shaderc.shaderc_compile_into_spv(compiler, srcBuf, kind, nameBuf, entryBuf, opt);
        int status = Shaderc.shaderc_result_get_compilation_status(result);
        String label = args[0] + " " + file.getFileName() + (defs.length() > 0 ? " [" + defs.toString().trim() + "]" : "");
        if (status == 0) {
            ByteBuffer spv = Shaderc.shaderc_result_get_bytes(result);
            System.out.println("OK   " + label + " (" + (spv != null ? spv.remaining() : 0) + " bytes SPIR-V)");
        } else {
            System.out.println("FAIL " + label);
        }
        String msg = Shaderc.shaderc_result_get_error_message(result);
        if (msg != null && !msg.isBlank()) {
            Matcher m = Pattern.compile("^[^:\\n]*:(\\d+):(.*)$", Pattern.MULTILINE).matcher(msg);
            boolean any = false;
            while (m.find()) {
                any = true;
                int line = Integer.parseInt(m.group(1));
                String where = line >= 1 && line <= ORIGIN.size() ? ORIGIN.get(line - 1) : "?";
                System.out.println("  " + where + ":" + m.group(2));
            }
            if (!any) System.out.println(msg);
        }
        Shaderc.shaderc_result_release(result);
        Shaderc.shaderc_compiler_release(compiler);
        Shaderc.shaderc_compile_options_release(opt);
        System.exit(status == 0 ? 0 : 1);
    }

    private static void resolve(Path file, StringBuilder out) throws Exception {
        List<String> lines = Files.readAllLines(file);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            Matcher m = INCLUDE.matcher(line);
            if (m.matches()) {
                resolve(includePath(m.group(1)), out);
                continue;
            }
            out.append(line).append('\n');
            ORIGIN.add(file.getFileName() + ":" + (i + 1) + "  " + line.trim());
        }
    }

    private static Path includePath(String name) {
        String[] p = name.split(":", 2);
        switch (p[0]) {
            case "liquidglass":
                return assets.resolve("liquidglass/shaders/include").resolve(p[1]);
            case "sodium":
                return sodium.resolve("include").resolve(p[1]);
            case "minecraft": {
                Path mine = assets.resolve("minecraft/shaders/include").resolve(p[1]);
                return Files.exists(mine) || vanilla == null ? mine : vanilla.resolve("include").resolve(p[1]);
            }
            default:
                throw new IllegalArgumentException(name);
        }
    }
}
