package dev.s1mp1e.o.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.gui.widget.ServerListEntryWidget;
import net.minecraft.client.options.ServerListEntry;
import net.minecraft.client.render.TextRenderer;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.resource.Identifier;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.WeakHashMap;

/**
 * Server list (26.3 {@code ServerEntryPingFadeMixin}): when a server's ping comes back, the parts the result replaces —
 * the MOTD lines, the player count / version, the ping bars and the favicon — fade in and rise into place instead of
 * swapping in one frame. The server name, which never changes, is left alone. The trigger is the entry's {@code ping}
 * leaving vanilla's "pinging" value (-2, set when the ping is sent). javap (Feather) of
 * {@code ServerListEntryWidget.render(IIIIIIIZ)V}: TextRenderer.draw ordinal 0 = the name, 1 = each MOTD line,
 * 2 = the player count / version; GuiElement.drawTexture(IIFFIIFF) ordinal 0 = the ping bars; drawIcon = the favicon
 * (or the unknown-server icon). Every wrapped draw takes the same eased alpha and a small offset that closes to 0.
 */
@Mixin(ServerListEntryWidget.class)
public abstract class ServerEntryPingFadeMixin {
    @Shadow @Final private ServerListEntry entry;

    @Unique private static final float S1MP1E_IN_S = 0.35f, S1MP1E_RISE = 4f;
    /** Per server: {last ping seen, fade start (System.nanoTime), 0 = none}. */
    @Unique private static final WeakHashMap<ServerListEntry, long[]> S1MP1E_PINGS = new WeakHashMap<ServerListEntry, long[]>();
    @Unique private static float s1mp1e$a = 1f, s1mp1e$dy = 0f;

    @Inject(method = "render(IIIIIIIZ)V", at = @At("HEAD"))
    private void s1mp1e$pingFade(int index, int x, int y, int width, int height, int mouseX, int mouseY, boolean hovered,
                                 CallbackInfo ci) {
        s1mp1e$a = 1f;
        s1mp1e$dy = 0f;
        ServerListEntry e = this.entry;
        if (e == null) return;
        long now = System.nanoTime();
        long[] st = S1MP1E_PINGS.get(e);
        if (st == null) {
            S1MP1E_PINGS.put(e, new long[] { e.ping, 0L });
            return;
        }
        if (st[0] == -2L && e.ping != -2L) st[1] = now;   // the result arrived since the last frame
        st[0] = e.ping;
        if (st[1] == 0L) return;
        float t = (now - st[1]) / 1.0e9f / S1MP1E_IN_S;
        if (t >= 1f) {
            st[1] = 0L;
            return;
        }
        float k = 1f - t;
        float p = 1f - k * k * k;   // ease-out
        s1mp1e$a = p;
        s1mp1e$dy = (1f - p) * S1MP1E_RISE;
    }

    @WrapOperation(method = "render(IIIIIIIZ)V", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/render/TextRenderer;draw(Ljava/lang/String;III)I", ordinal = 1))
    private int s1mp1e$motd(TextRenderer tr, String s, int x, int y, int color, Operation<Integer> op) {
        return s1mp1e$text(tr, s, x, y, color, op);
    }

    @WrapOperation(method = "render(IIIIIIIZ)V", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/render/TextRenderer;draw(Ljava/lang/String;III)I", ordinal = 2))
    private int s1mp1e$status(TextRenderer tr, String s, int x, int y, int color, Operation<Integer> op) {
        return s1mp1e$text(tr, s, x, y, color, op);
    }

    @Unique
    private static int s1mp1e$text(TextRenderer tr, String s, int x, int y, int color, Operation<Integer> op) {
        if (s1mp1e$a >= 0.999f) return op.call(tr, s, x, y, color);
        int base = (color >>> 24) == 0 ? 255 : (color >>> 24);
        int a = Math.round(base * s1mp1e$a);
        if (a < 4) return x;   // the font treats an alpha under 4 as opaque: skip the nearly invisible start
        return op.call(tr, s, x, y + Math.round(s1mp1e$dy), (a << 24) | (color & 0xFFFFFF));
    }

    @WrapOperation(method = "render(IIIIIIIZ)V", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/GuiElement;drawTexture(IIFFIIFF)V", ordinal = 0))
    private void s1mp1e$pingBars(int x, int y, float u, float v, int w, int h, float tw, float th, Operation<Void> op) {
        if (s1mp1e$a >= 0.999f) { op.call(x, y, u, v, w, h, tw, th); return; }
        if (s1mp1e$a < 0.02f) return;
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        GlStateManager.enableBlend();
        GlStateManager.blendFuncSeparate(770, 771, 1, 0);
        GlStateManager.color4f(1f, 1f, 1f, s1mp1e$a);
        op.call(x, y + Math.round(s1mp1e$dy), u, v, w, h, tw, th);
        GlStateManager.color4f(1f, 1f, 1f, 1f);
        if (!blend) GlStateManager.disableBlend();
    }

    @WrapOperation(method = "render(IIIIIIIZ)V", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/widget/ServerListEntryWidget;drawIcon(IILnet/minecraft/resource/Identifier;)V"))
    private void s1mp1e$favicon(ServerListEntryWidget self, int x, int y, Identifier icon, Operation<Void> op) {
        if (s1mp1e$a >= 0.999f) { op.call(self, x, y, icon); return; }
        if (s1mp1e$a < 0.02f) return;
        GlStateManager.color4f(1f, 1f, 1f, s1mp1e$a);   // drawIcon blends with the current colour
        op.call(self, x, y + Math.round(s1mp1e$dy), icon);
        GlStateManager.color4f(1f, 1f, 1f, 1f);
    }
}
