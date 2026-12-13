package dev.s1mp1e.client.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/**
 * 原版每幀把生物、方塊實體、粒子、介面的頂點寫進一個暫存緩衝，再由顯示卡複製到頂點緩衝（StagedVertexBuffer.upload）。
 * 暫存緩衝的用途是 22（MAP_WRITE | HINT_CLIENT_STORAGE | COPY_SRC）：RenderPearl 的 Vulkan 後端看到 HINT_CLIENT_STORAGE
 * 就用 VMA 的 AUTO_PREFER_HOST，放在系統記憶體——每幀的複製要跨 PCIe 讀回來（生物多的場景 0.05 ms，在「清畫面」之前）。
 * 拿掉那個提示（18）：VMA 改用 AUTO_PREFER_DEVICE，挑顯示卡上 CPU 也寫得到的記憶體（Resizable BAR），複製留在顯示卡裡。
 * CPU 只是依序寫一遍（memcpy，不讀回），寫進合併寫入的顯示卡記憶體沒問題。只在 Vulkan；S1MP1E_ENT_BAR=0 = 以前。
 */
@Mixin(StagedVertexBuffer.class)
public abstract class StagedVertexBufferBarMixin {
    private static final boolean OFF = "0".equals(System.getenv("S1MP1E_ENT_BAR"));

    @ModifyConstant(method = "<init>", constant = @Constant(intValue = 22), require = 0)
    private int s1mp1e$stagingInVram(int usage) {
        if (OFF) return usage;
        try {
            String backend = RenderSystem.getDevice().getDeviceInfo().backendName();
            if (backend != null && backend.toLowerCase(java.util.Locale.ROOT).contains("vulkan")) return usage & ~4;   // 拿掉 HINT_CLIENT_STORAGE
        } catch (Throwable ignored) {
            // 裝置還沒建好：照原版
        }
        return usage;
    }
}
