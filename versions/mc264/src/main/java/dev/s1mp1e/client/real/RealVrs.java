package dev.s1mp1e.client.real;

import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import com.mojang.renderpearl.backend.vulkan.init.VulkanFeature;
import com.mojang.renderpearl.backend.vulkan.init.VulkanPNextStruct;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.joml.Vector4fc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceFragmentShadingRateFeaturesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceFragmentShadingRatePropertiesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;

/**
 * 可變著色率（VK_KHR_fragment_shading_rate，NVIDIA Turing / AMD RDNA2 以後）：
 * <ul>
 *   <li>照距離（頂點著色器寫 gl_PrimitiveShadingRateEXT：terrain.vsh、far.vsh 的 REAL_VRS）：遠處的地形一次著色決定 2x2 個像素的
 *   顏色（幾何邊緣還是逐像素）。遠處貼圖本來就縮到一個像素以下，加上 TAA 每幀抖動，看不出差別。</li>
 *   <li>照畫面內容（著色率附件：每 16 x 16 像素一格，rate.fsh 每幀算）：整格都是天空的地方，天空、最後合成、TAA 一次著色 2x2 個像素
 *   （漸層與四分之一解析度的雲，看不出差別）；地形、水：上一幀的畫面裡對比低到看不出來的格子（NVIDIA Adaptive Shading 的作法）。</li>
 * </ul>
 * 只有 Vulkan 後端、顯示卡支援、裝置建立時開了功能（{@code VrsFeatureMixin}）才用；管線的組合方式在 {@code VrsPipelineMixin}、
 * 附件掛在 render pass 上（{@code VrsPassMixin}）、貼圖多一個用途（{@code VrsTextureMixin}）。
 * S1MP1E_REAL_VRS=0 / A/B 的 novrs 全關；S1MP1E_REAL_RATE=0 / A/B 的 norate 關掉附件那部分。
 */
public final class RealVrs {
    private RealVrs() {
    }

    private static final boolean OFF = "0".equals(System.getenv("S1MP1E_REAL_VRS"));
    private static final boolean RATE_OFF = OFF || "0".equals(System.getenv("S1MP1E_REAL_RATE"));
    /** 26.4：著色率附件掛在 VkRenderPass 上（RealVrsPass，26.4 的 RenderPearl 不用動態渲染）；S1MP1E_REAL_RATE264=0 關掉。 */
    private static final boolean ATTACH_264 = !"0".equals(System.getenv("S1MP1E_REAL_RATE264"));
    /** 著色率附件的貼圖標籤：VrsTextureMixin 看到它就加上 VK_IMAGE_USAGE_FRAGMENT_SHADING_RATE_ATTACHMENT_BIT_KHR。 */
    static final String RATE_LABEL = "s1mp1e real / shading rate";
    /** 一格幾個像素（NVIDIA 是 16 x 16；裝置不支援這個大小就不用附件）。 */
    public static final int RATE_TEXEL = 16;
    /** 裝置真的開了這個功能（FeatureSet 的條件被呼叫過）。 */
    private static volatile boolean deviceOn, attachOn;
    /** fragmentShadingRateWithShaderSampleMask：粗著色的片段可以寫 SampleMask（逐像素的透明度門檻）。不支援時寫了 SampleMask 的管線整個被降成 1x1。 */
    private static volatile boolean sampleMaskOn;
    private static VulkanPNextStruct struct;
    private static FeatureSet set, attachSet;

    /** 照距離的可變著色率可以用：Vulkan、功能開著、沒被關掉。 */
    public static boolean usable() {
        return deviceOn && !OFF && RealPipelines.vulkan() && !Real.abOn("novrs");
    }

    /** 著色率附件可以用。 */
    public static boolean rate() {
        return attachOn && !RATE_OFF && RealPipelines.vulkan();
    }

    /** 這一幀要不要真的用著色率附件（效能 A/B 的 norate 關掉）。 */
    public static boolean rateNow() {
        return rate() && !Real.abOn("norate");
    }

    /**
     * 鏤空的地形（樹葉、草）粗著色時逐像素做透明度門檻（terrain.fsh 的 REAL_CUT_MASK：寫 gl_SampleMask）。預設關：2026-12-03 森林 A/B
     * 反而慢（鏤空 0.282 → 0.343 ms、整幀 +0.116：寫 SampleMask 的管線深度測試改成在片段之後做），只留 S1MP1E_REAL_CUT_MASK=1 做實驗
     */
    public static boolean cutMask() {
        return usable() && sampleMaskOn && "1".equals(System.getenv("S1MP1E_REAL_CUT_MASK"));
    }

    /** 這個管線要怎麼組合：0 不管、1 頂點著色器給的（有附件時取兩者較粗的）、2 只看附件、3 整個管線固定 2x2（第一人稱的手）。 */
    /** 探測：S1MP1E_VANILLA_VRS=1 讓 Sodium 的原版地形管線整個固定 2x2（量可變著色率對原版最多能省多少）；=sky 連天空也是。 */
    private static final String VANILLA_PROBE = System.getenv("S1MP1E_VANILLA_VRS");
    private static boolean probeLogged;

    public static int kind(String pipelineName) {
        if (!deviceOn || OFF || pipelineName == null) return 0;
        if (VANILLA_PROBE != null) {
            if (!probeLogged) {
                probeLogged = true;
                System.out.println("[S1mp1e] Real: vanilla VRS probe " + VANILLA_PROBE);
            }
            if (pipelineName.startsWith("sodium:") || "sky".equals(VANILLA_PROBE) && pipelineName.contains("sky") && !pipelineName.contains("real")) {
                System.out.println("[S1mp1e] Real: vanilla VRS probe 2x2 " + pipelineName);
                return 3;
            }
        }
        // 網格版的地形（RealMesh）：著色率由網格著色器每個圖元給（gl_PrimitiveShadingRateEXT；裝置不支援時著色器不寫，= 1x1）
        if (pipelineName.contains("real/terrain") || pipelineName.contains("real/tmesh/") || pipelineName.contains("real/far_") || pipelineName.contains("real/voxfar")) return 1;
        if (pipelineName.contains("_s1mp1e_hand_v")) return 3;
        // 生物深度預先 pass 的打光那一遍（RealPipelines.entityPrepass 的 *_eq）：輪廓、透明度已經在第一遍逐像素決定（深度 EQUAL），
        // 這一遍照頂點著色器給的距離粗著色（entity.vsh 的 ENTITY_EQ + REAL_VRS）
        if (pipelineName.endsWith("_eq") && pipelineName.contains("_lit_d")) return 1;
        if (attachOn && !RATE_OFF && (pipelineName.contains("real_rate") || pipelineName.contains("real/sky_") || pipelineName.endsWith("real/sky"))) return 2;
        // 沒開光影時 Sodium 的地形、原版把天空貼上主畫面那一次：照原版的附件（VanillaRate；沒掛附件的 pass = 1x1）
        if (attachOn && !RATE_OFF && VanillaRate.enabled()
                && (pipelineName.startsWith("sodium:pipeline/terrain") || pipelineName.equals("minecraft:pipeline/blit_sky"))) return 2;
        return 0;
    }

    /** 裝置開了附件的功能：所有管線都要有「會用在掛了附件的 pass 裡」的旗標（動態渲染的規定），沒掛附件的 pass 照樣能用。 */
    public static boolean flagPipelines() {
        // 26.4：VkRenderPass 建的管線不能有這個旗標（只給動態渲染用）
        return false;
    }

    /** 管線的著色率要不要和附件的組合（有附件功能、沒關掉）。 */
    public static boolean attachCombine() {
        return attachOn && !RATE_OFF;
    }

    public static boolean isRateTexture(String label) {
        return attachOn && !RATE_OFF && label != null && label.startsWith(RATE_LABEL);
    }

    /** 這個 render pass 要掛哪一張著色率附件（Vulkan 的 image view）；0 = 不掛。 */
    public static long rateView(RenderPassDescriptor d) {
        if (!attachOn || RATE_OFF) return 0L;
        List<RenderPassDescriptor.Attachment> colors = com.seagull.liquidglass.client.render.Rp.colorAttachments(d);
        if (colors.isEmpty()) return 0L;
        GpuTextureView v = Real.rateFor(colors.get(0).textureView());
        if (v == null) v = VanillaRate.rateFor(colors.get(0).textureView());
        return v instanceof VulkanGpuTextureView vk ? vk.vkImageView() : 0L;
    }

    /** 加進 RenderPearl 的「可有可無的功能」：支援就開，不支援就當沒這回事。 */
    public static Set<FeatureSet> withFeature(Set<FeatureSet> sets) {
        if (OFF) return sets;
        try {
            if (set == null) {
                struct = new VulkanPNextStruct(VkPhysicalDeviceFragmentShadingRateFeaturesKHR.class);
                set = new FeatureSet("S1mp1e fragment shading rate", Set.of("VK_KHR_fragment_shading_rate"),
                        Set.of(new VulkanFeature(struct, "pipelineFragmentShadingRate"), new VulkanFeature(struct, "primitiveFragmentShadingRate")),
                        device -> {
                            deviceOn = true;
                            System.out.println("[S1mp1e] Real: fragment shading rate available");
                            return true;
                        });
                attachSet = new FeatureSet("S1mp1e fragment shading rate attachment", Set.of("VK_KHR_fragment_shading_rate"),
                        Set.of(new VulkanFeature(struct, "pipelineFragmentShadingRate"), new VulkanFeature(struct, "primitiveFragmentShadingRate"),
                                new VulkanFeature(struct, "attachmentFragmentShadingRate")),
                        RealVrs::checkAttachment);
            }
            ObjectOpenHashSet<FeatureSet> out = new ObjectOpenHashSet<>(sets);
            out.add(set);
            // 26.4 的 RenderPearl 用 VkRenderPass（不是動態渲染）：附件掛在 render pass 的變體上（RealVrsPass）
            if (ATTACH_264) out.add(attachSet);
            return out;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] Real: fragment shading rate unavailable: " + t);
            return sets;
        }
    }

    /** 附件一格要能是 16 x 16 像素、組合方式要能用 MAX。 */
    private static boolean checkAttachment(VkPhysicalDevice device) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceFragmentShadingRatePropertiesKHR p = VkPhysicalDeviceFragmentShadingRatePropertiesKHR.calloc(stack).sType$Default();
            VkPhysicalDeviceProperties2 p2 = VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(p.address());
            VK11.vkGetPhysicalDeviceProperties2(device, p2);
            int min = p.minFragmentShadingRateAttachmentTexelSize().width(), max = p.maxFragmentShadingRateAttachmentTexelSize().width();
            boolean ok = min <= RATE_TEXEL && max >= RATE_TEXEL && p.fragmentShadingRateNonTrivialCombinerOps();
            sampleMaskOn = p.fragmentShadingRateWithShaderSampleMask();
            System.out.println("[S1mp1e] Real: shading rate attachment texel " + min + ".." + max + ", combiners "
                    + p.fragmentShadingRateNonTrivialCombinerOps() + " -> " + (ok ? "on" : "off") + ", shader sample mask " + sampleMaskOn);
            attachOn = ok;
            return ok;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] Real: shading rate attachment unavailable: " + t);
            return false;
        }
    }
}
