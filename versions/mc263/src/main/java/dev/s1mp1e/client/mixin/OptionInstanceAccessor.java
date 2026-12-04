package dev.s1mp1e.client.mixin;

import java.util.function.Function;
import net.minecraft.client.OptionInstance;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 原版選項（{@code OptionInstance}）的名稱與「值 → 文字」：新的選項畫面（{@code VanillaOptionsScreen}）用它們把每個選項做成
 * 自己的開關、滑桿、下拉選單（值的文字和原版按鈕上的一樣）。
 */
@Mixin(OptionInstance.class)
public interface OptionInstanceAccessor {
    @Accessor("caption")
    Component s1mp1e$caption();

    /** 值 → 原版按鈕上的整段文字（通常是「名稱: 值」）。 */
    @Accessor("toString")
    Function<Object, Component> s1mp1e$toString();
}
