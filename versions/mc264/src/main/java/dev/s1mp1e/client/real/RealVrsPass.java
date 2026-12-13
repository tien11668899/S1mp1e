package dev.s1mp1e.client.real;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.backend.vulkan.RenderPassCache;
import dev.s1mp1e.client.mixin.RenderPassCacheAccessor;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import java.nio.LongBuffer;
import java.util.List;
import java.util.Map;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkAttachmentDescription2;
import org.lwjgl.vulkan.VkAttachmentReference2;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFragmentShadingRateAttachmentInfoKHR;
import org.lwjgl.vulkan.VkFramebufferCreateInfo;
import org.lwjgl.vulkan.VkRenderPassCreateInfo2;
import org.lwjgl.vulkan.VkSubpassDescription2;

/**
 * 26.4 的著色率附件（{@link RealVrs}，rate.fsh 依畫面內容算的那張 16x16 一格的 R8_UINT）：26.4 的 RenderPearl 不用動態渲染，
 * 每個 pass 是 RenderPassCache 建的 VkRenderPass + 每次新建的 VkFramebuffer。要掛附件的 pass（{@link RealVrs#rateView}）換成
 * 「多一個附件」的 VkRenderPass 變體（RenderPassCache 照它的版面建，建的時候 mixin 在 vkCreateRenderPass2 加上附件與子 pass 的
 * VkFragmentShadingRateAttachmentInfoKHR；變體自己快取，不放進它的快取），framebuffer 多掛那張圖。版面全部 GENERAL（和 RenderPearl
 * 一樣），附件 LOAD / STORE（只讀，不改內容）。管線照舊（照沒有附件的那個 render pass 建：NVIDIA 上相容），組合方式見 VrsPipelineMixin。
 * S1MP1E_REAL_RATE264=0 關掉。
 */
public final class RealVrsPass {
    private RealVrsPass() {
    }

    /** RenderPassCache 正在建變體（vkCreateRenderPass2 要加附件）。只在渲染執行緒、鎖著快取時設。 */
    public static volatile boolean building;
    /** 這一次 createRenderPass 的 framebuffer 要多掛的 image view（0 = 不掛）。 */
    public static long pendingView;
    private static boolean failed;

    private record Key(long clear, long load, long store) {
    }

    private static final Map<RenderPassLayout, Object2LongOpenHashMap<Key>> PASSES = new Object2ObjectOpenHashMap<>();

    /** 有附件的 VkRenderPass 變體（沒有就建）；建不出來回傳 0（照原本的畫）。 */
    public static long ratePass(RenderPassCache cache, RenderPassLayout layout, List<RenderPassDescriptor.Attachment> atts,
                                Operation<Long> original) {
        if (failed) return 0L;
        long clear = 0L, load = 0L, store = 0L;
        for (int i = 0; i < atts.size(); i++) {
            RenderPassDescriptor.Attachment a = atts.get(i);
            if (a.clearValue() != null) clear |= 1L << i;
            if (a.load()) load |= 1L << i;
            if (a.store()) store |= 1L << i;
        }
        Key k = new Key(clear, load, store);
        Object2LongOpenHashMap<Key> m = PASSES.computeIfAbsent(layout, x -> new Object2LongOpenHashMap<>());
        long rp = m.getLong(k);
        if (rp != 0L) return rp;
        try {
            synchronized (cache) {
                @SuppressWarnings("unchecked")
                Map<RenderPassLayout, Object> passes = (Map<RenderPassLayout, Object>) (Map<?, ?>) ((RenderPassCacheAccessor) cache).s1mp1e$renderpasses();
                // 先把它這個版面的快取拿開：getRenderPass 一定會新建（加上附件），建好的變體不留在它的快取裡
                Object saved = passes.remove(layout);
                building = true;
                try {
                    rp = original.call(cache, layout, atts);
                } finally {
                    building = false;
                    if (saved != null) passes.put(layout, saved);
                    else passes.remove(layout);
                }
            }
        } catch (Throwable t) {
            failed = true;
            System.out.println("[S1mp1e] Real: shading rate render pass failed: " + t);
            return 0L;
        }
        if (rp != 0L) {
            m.put(k, rp);
            if (PASSES.size() == 1 && m.size() == 1) System.out.println("[S1mp1e] Real: shading rate attachment on (render pass objects)");
        }
        return rp;
    }

    /** RenderPassCache 的 vkCreateRenderPass2（building 時）：多一個附件（R8_UINT，GENERAL，LOAD/STORE），每個子 pass 都用它當著色率附件。 */
    public static int createRenderPass(VkDevice device, VkRenderPassCreateInfo2 info, VkAllocationCallbacks callbacks, LongBuffer out,
                                       Operation<Integer> original) {
        VkAttachmentDescription2.Buffer old = info.pAttachments();
        int n = old == null ? 0 : old.remaining();
        VkSubpassDescription2.Buffer subs = info.pSubpasses();
        int ns = subs.remaining();
        long[] oldNext = new long[ns];
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkAttachmentDescription2.Buffer att = VkAttachmentDescription2.calloc(n + 1, stack);
            for (int i = 0; i < n; i++) att.get(i).set(old.get(i));
            att.get(n).sType$Default()
                    .format(13)                 // VK_FORMAT_R8_UINT
                    .samples(1)
                    .loadOp(0)                  // LOAD
                    .storeOp(0)                 // STORE（只讀；DONT_CARE 的話之後的 pass 讀到的內容未定義）
                    .stencilLoadOp(2)
                    .stencilStoreOp(1)
                    .initialLayout(1)           // GENERAL（RenderPearl 全部用 GENERAL）
                    .finalLayout(1);
            for (int s = 0; s < ns; s++) {
                VkSubpassDescription2 sub = subs.get(s);
                oldNext[s] = sub.pNext();
                VkAttachmentReference2 ref = VkAttachmentReference2.calloc(stack).sType$Default().attachment(n).layout(1).aspectMask(1);
                VkFragmentShadingRateAttachmentInfoKHR fsr = VkFragmentShadingRateAttachmentInfoKHR.calloc(stack).sType$Default()
                        .pFragmentShadingRateAttachment(ref);
                fsr.shadingRateAttachmentTexelSize().set(RealVrs.RATE_TEXEL, RealVrs.RATE_TEXEL);
                fsr.pNext(oldNext[s]);
                sub.pNext(fsr.address());
            }
            info.pAttachments(att);
            return original.call(device, info, callbacks, out);
        } finally {
            info.pAttachments(old);
            for (int s = 0; s < ns; s++) subs.get(s).pNext(oldNext[s]);
        }
    }

    /** VulkanCommandEncoder.createRenderPass 的 vkCreateFramebuffer：這個 pass 換成了變體，多掛著色率附件。 */
    public static int createFramebuffer(VkDevice device, VkFramebufferCreateInfo info, VkAllocationCallbacks callbacks, LongBuffer out,
                                        Operation<Integer> original) {
        long view = pendingView;
        pendingView = 0L;
        if (view == 0L) return original.call(device, info, callbacks, out);
        LongBuffer old = info.pAttachments();
        int n = info.attachmentCount();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer a = stack.mallocLong(n + 1);
            for (int i = 0; i < n; i++) a.put(i, old.get(i));
            a.put(n, view);
            info.pAttachments(a);
            return original.call(device, info, callbacks, out);
        } finally {
            info.pAttachments(old);
        }
    }
}
