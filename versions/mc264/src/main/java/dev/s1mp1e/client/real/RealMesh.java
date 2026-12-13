package dev.s1mp1e.client.real;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import com.mojang.renderpearl.backend.vulkan.init.VulkanFeature;
import com.mojang.renderpearl.backend.vulkan.init.VulkanPNextStruct;
import dev.s1mp1e.client.mixin.FrontendRenderPassAccessor;
import dev.s1mp1e.client.mixin.VulkanRenderPassAccessor;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import java.util.Set;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.EXTMeshShader;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceMeshShaderFeaturesEXT;
import org.lwjgl.vulkan.VkPhysicalDeviceMeshShaderPropertiesEXT;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;
import org.lwjgl.vulkan.VkPhysicalDeviceSubgroupProperties;

/**
 * 網格著色器（VK_EXT_mesh_shader，NVIDIA Turing / AMD RDNA2 以後）畫實心地形：Sodium 照舊決定畫哪些區塊（可見清單、面向剔除、
 * 我們的遮擋剔除），但每一批繪製指令不交給固定管線的頂點著色器，改成一個工作群組 32 個執行緒、一個執行緒一個四邊形
 * （{@code core/real/tmesh.vsh}）：自己讀索引和頂點，四個角都在畫面外的四邊形整個丟掉，留下的才輸出。片段著色器照舊是
 * {@code terrain.fsh}，畫面一模一樣。
 * <p>
 * 接法：
 * <ul>
 *   <li>裝置建立時多要這個功能（可有可無：不支援就照舊）。網格著色器的 SPIR-V、管線由 mixin 從 RenderPearl 的頂點著色器那條路
 *       改出來（RealMeshCompilerMixin、RealMeshSlotMapMixin、RealMeshPipelineMixin）；地形的頂點、索引緩衝多一個 texel buffer
 *       的用途（RealMeshBufferUsageMixin），著色器才能讀。</li>
 *   <li>{@link RealPipelines#terrain} 建實心的地形管線時順便建一個「網格版」（{@link RealPipelines#meshTwin}）；Sodium 畫實心
 *       那一層時（RealSodiumMeshDrawMixin）換上它，每個區域的繪製指令交給 {@link #draw}。</li>
 * </ul>
 * 開關：{@code S1MP1E_REAL_MESH=0} 整個關掉（不要這個裝置功能）；{@code =1} 實心地形走網格著色器（驗證完之前的預設是不走）；
 * A/B 的 {@code J_mesh} 反過來。
 */
public final class RealMesh {
    private RealMesh() {
    }

    private static final String ENV = System.getenv("S1MP1E_REAL_MESH");
    private static final boolean OFF = "0".equals(ENV);
    /** 實心地形預設走網格著色器（A/B 的 J_mesh 反過來）。 */
    private static final boolean DEFAULT_TERRAIN = "1".equals(ENV);
    /** 一個工作群組幾個四邊形（tmesh.vsh 的 local_size_x）。 */
    public static final int QUADS = 32;
    /** 裝置真的開了任務、網格著色器。 */
    private static volatile boolean deviceOn;
    /** 網格著色器輸出的圖元可以帶著色率（gl_PrimitiveShadingRateEXT）。 */
    private static volatile boolean primitiveRateOn;
    /** 網格著色器裡能用 subgroup ballot（把留下的四邊形擠在一起輸出）；不能時每個執行緒固定兩個三角形、丟掉的標成剔除。 */
    private static volatile boolean ballotOn;
    private static volatile boolean killed;
    /** 顯示卡的上限：一個網格工作群組最多輸出幾個頂點、幾個圖元，偏好的工作群組大小；texel buffer 最多幾格。 */
    static volatile int maxOutVertices, maxOutPrimitives, preferredMeshInvocations, preferredTaskInvocations, maxGroupCount;
    static volatile long maxTexelElements;
    private static VulkanPNextStruct struct;
    private static FeatureSet set, rateSet;
    /** 統計（GPUPROF 的 per frame 那一行之外，自己每 600 幀印一次）：網格繪製次數、四邊形數、工作群組數。 */
    private static long statDraws, statQuads, statGroups, statFrames;

    /** 裝置支援、開了，而且沒被關掉（buffer 的用途、管線要不要建都看這個）。 */
    public static boolean available() {
        return deviceOn && !OFF && !killed && RealPipelines.vulkan();
    }

    /** 裝置開了網格著色器（地形的頂點／索引緩衝要能當 texel buffer 讀）。建立裝置之後就不會變。 */
    public static boolean deviceOn() {
        return deviceOn && !OFF;
    }

    public static boolean primitiveRate() {
        return primitiveRateOn;
    }

    public static boolean ballot() {
        return ballotOn;
    }

    /** 要不要建網格版的管線：地形預設走網格著色器，或這次有 A/B（J_mesh 可能打開）。不然進世界時白白多編三條管線。 */
    public static boolean twinsWanted() {
        return available() && (DEFAULT_TERRAIN || !Real.AB_FEATURES.isEmpty());
    }

    /** 這一幀實心地形用網格著色器畫。 */
    public static boolean terrainOn() {
        return available() && DEFAULT_TERRAIN != Real.abOn("mesh");
    }

    /** 這條管線（RenderPearl 的名字 = 位置）是不是網格版的地形。 */
    public static boolean isMeshPipeline(String name) {
        return name != null && name.contains("pipeline/real/tmesh/");
    }

    /** 這個著色器（RenderPearl 的名字 = 識別碼）要編成網格著色器。 */
    public static boolean isMeshShader(String name) {
        return name != null && name.contains("core/real/tmesh");
    }

    /** 出了問題：之後都照舊用頂點著色器（直到重新啟動）。 */
    public static void kill(String why, Throwable t) {
        if (killed) return;
        killed = true;
        System.out.println("[S1mp1e] Real: mesh terrain off: " + why + (t != null ? " (" + t + ")" : ""));
        if (t != null) t.printStackTrace();
    }

    /** Sodium 這一層的管線（我們的地形管線）→ 網格版、已編譯；沒有或編譯失敗回傳 null（照舊用頂點著色器）。 */
    public static CompiledRenderPipeline compiledTwin(RenderPipeline terrain, com.mojang.renderpearl.api.pipeline.RenderPassLayout.Subpass subpass) {
        RenderPipeline twin = RealPipelines.meshTwin(terrain);
        if (twin == null) return null;
        CompiledRenderPipeline c = RenderSystem.getCompiledPipelineNullable(twin, subpass);   // 26.4: for the pass Sodium draws in
        if (c == null) kill(twin.getLocation() + " did not compile", null);
        return c;
    }

    /** 加進 RenderPearl 的「可有可無的功能」（VrsFeatureMixin 一起接）。 */
    public static Set<FeatureSet> withFeature(Set<FeatureSet> sets) {
        // 26.4：網格版的地形著色器還沒移植（tmesh 讀的 sodium:globals.glsl 在 26.4 的 Sodium 沒有）——不設 S1MP1E_REAL_MESH=1 就不要這個功能
        if (OFF || !DEFAULT_TERRAIN) return sets;
        try {
            if (set == null) {
                struct = new VulkanPNextStruct(VkPhysicalDeviceMeshShaderFeaturesEXT.class);
                set = new FeatureSet("S1mp1e mesh shader", Set.of("VK_EXT_mesh_shader"),
                        Set.of(new VulkanFeature(struct, "taskShader"), new VulkanFeature(struct, "meshShader")),
                        RealMesh::check);
                // 網格著色器給的著色率（可變著色率的頂點那一半：遠處的地形一次著色 2x2）：另一組，不支援也能用網格著色器
                rateSet = new FeatureSet("S1mp1e mesh shader primitive shading rate", Set.of("VK_EXT_mesh_shader", "VK_KHR_fragment_shading_rate"),
                        Set.of(new VulkanFeature(struct, "taskShader"), new VulkanFeature(struct, "meshShader"),
                                new VulkanFeature(struct, "primitiveFragmentShadingRateMeshShader")),
                        device -> {
                            primitiveRateOn = true;
                            return true;
                        });
            }
            ObjectOpenHashSet<FeatureSet> out = new ObjectOpenHashSet<>(sets);
            out.add(set);
            out.add(rateSet);
            return out;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] Real: mesh shader unavailable: " + t);
            return sets;
        }
    }

    private static boolean check(VkPhysicalDevice device) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceSubgroupProperties sg = VkPhysicalDeviceSubgroupProperties.calloc(stack).sType$Default();
            VkPhysicalDeviceMeshShaderPropertiesEXT p = VkPhysicalDeviceMeshShaderPropertiesEXT.calloc(stack).sType$Default().pNext(sg.address());
            VkPhysicalDeviceProperties2 p2 = VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(p.address());
            VK11.vkGetPhysicalDeviceProperties2(device, p2);
            maxOutVertices = p.maxMeshOutputVertices();
            maxOutPrimitives = p.maxMeshOutputPrimitives();
            preferredMeshInvocations = p.maxPreferredMeshWorkGroupInvocations();
            preferredTaskInvocations = p.maxPreferredTaskWorkGroupInvocations();
            maxGroupCount = p.maxMeshWorkGroupCount(0);
            maxTexelElements = Integer.toUnsignedLong(p2.properties().limits().maxTexelBufferElements());
            // VK_SHADER_STAGE_MESH_BIT_EXT = 0x80；VK_SUBGROUP_FEATURE_BALLOT_BIT = 0x8。工作群組 32 個執行緒要剛好在一個 subgroup 裡
            ballotOn = sg.subgroupSize() >= QUADS && (sg.supportedStages() & 0x80) != 0 && (sg.supportedOperations() & 0x8) != 0;
            System.out.println("[S1mp1e] Real: mesh shader available: out " + maxOutVertices + " vertices / " + maxOutPrimitives
                    + " primitives, preferred mesh " + preferredMeshInvocations + " / task " + preferredTaskInvocations + " invocations, task payload "
                    + p.maxTaskPayloadSize() + " B, mesh shared " + p.maxMeshSharedMemorySize() + " B, prefers local vertex output "
                    + p.prefersLocalInvocationVertexOutput() + " / primitive output " + p.prefersLocalInvocationPrimitiveOutput()
                    + ", compact vertex output " + p.prefersCompactVertexOutput() + ", compact primitive output " + p.prefersCompactPrimitiveOutput()
                    + "; max groups " + maxGroupCount + ", texel buffer elements " + maxTexelElements + ", subgroup " + sg.subgroupSize()
                    + " stages 0x" + Integer.toHexString(sg.supportedStages()) + " ops 0x" + Integer.toHexString(sg.supportedOperations())
                    + " -> ballot " + ballotOn);
            if (maxOutVertices < 4 * QUADS || maxOutPrimitives < 2 * QUADS) {
                System.out.println("[S1mp1e] Real: mesh shader output limits too small for " + QUADS + " quads per group: not used");
                return false;
            }
            deviceOn = true;
            return true;
        } catch (Throwable t) {
            System.out.println("[S1mp1e] Real: mesh shader properties failed: " + t);
            return false;
        }
    }

    /** 這個緩衝能不能整個當 texel buffer 讀（R32_UINT 一格 4 位元組）。 */
    public static boolean fitsTexel(long bytes) {
        return maxTexelElements <= 0 || bytes / 4L <= maxTexelElements;
    }

    /**
     * 一個區域的實心地形（Sodium 的一批繪製指令，VkMultiDrawIndexedInfoEXT：firstIndex、indexCount、vertexOffset，12 位元組一條）
     * 用網格著色器畫：每條指令的四邊形數（索引數 / 6）每 32 個一個工作群組，指令清單（第 0 格 = 指令數，之後每條
     * (firstIndex, 四邊形數, vertexOffset, 第一個工作群組)）放在這一幀的暫存記憶體，當 texel buffer 給著色器二分搜尋。
     * 管線（網格版）、push constant（Sodium 的區域偏移）、頂點與索引緩衝（RealMeshVerts / RealMeshIdx）呼叫的人已經設好。
     */
    public static void draw(RenderPass pass, long pCommands, int count) {
        if (count <= 0) return;
        long groups = 0, quads = 0;
        for (int i = 0; i < count; i++) {
            int q = MemoryUtil.memGetInt(pCommands + 12L * i + 4L) / 6;
            quads += q;
            groups += (q + QUADS - 1) / QUADS;
        }
        if (groups == 0) return;
        if (maxGroupCount > 0 && groups > maxGroupCount) {
            kill("region needs " + groups + " work groups (max " + maxGroupCount + ")", null);
            return;
        }
        GpuBufferSlice list;
        try (GpuBufferSlice.MappedView v = RenderSystem.getDevice().createCommandEncoder().transientMemory()
                .allocateGpuMapped(16L * (count + 1), 256L, GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER)) {
            long a = MemoryUtil.memAddress(v.data());
            MemoryUtil.memPutInt(a, count);
            MemoryUtil.memPutInt(a + 4, (int) groups);
            MemoryUtil.memPutLong(a + 8, 0L);
            int start = 0;
            for (int i = 0; i < count; i++) {
                long src = pCommands + 12L * i, dst = a + 16L * (i + 1);
                int q = MemoryUtil.memGetInt(src + 4) / 6;
                MemoryUtil.memPutInt(dst, MemoryUtil.memGetInt(src));
                MemoryUtil.memPutInt(dst + 4, q);
                MemoryUtil.memPutInt(dst + 8, MemoryUtil.memGetInt(src + 8));
                MemoryUtil.memPutInt(dst + 12, start);
                start += (q + QUADS - 1) / QUADS;
            }
            list = v.slice();
        }
        pass.setUniform("RealMeshDraws", list);
        VulkanRenderPass vk = (VulkanRenderPass) ((FrontendRenderPassAccessor) pass).s1mp1e$backend();
        VulkanRenderPassAccessor acc = (VulkanRenderPassAccessor) vk;
        acc.s1mp1e$pushDescriptors();
        EXTMeshShader.vkCmdDrawMeshTasksEXT(acc.s1mp1e$commandBuffer(), (int) groups, 1, 1);
        statDraws++;
        statQuads += quads;
        statGroups += groups;
        if (dev.s1mp1e.client.perf.GpuProfiler.ON) dev.s1mp1e.client.perf.GpuProfiler.countIndices(quads * 6L, 1);
    }

    /** 每幀一次（Sodium 畫完實心那一層）：每 600 幀印一次統計。 */
    public static void frameDone() {
        if (statDraws == 0) return;
        if (++statFrames >= 600) {
            System.out.println(String.format("[S1mp1e] Real: mesh terrain per frame: %.0f region draws, %.0fk quads, %.0f work groups (%.1f quads/group)",
                    statDraws / (double) statFrames, statQuads / 1e3 / statFrames, statGroups / (double) statFrames,
                    statQuads / (double) Math.max(1, statGroups)));
            statDraws = statQuads = statGroups = statFrames = 0;
        }
    }
}
