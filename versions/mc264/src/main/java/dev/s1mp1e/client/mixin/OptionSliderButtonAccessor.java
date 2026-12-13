package dev.s1mp1e.client.mixin;

import net.minecraft.client.OptionInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 原版選項的滑桿按鈕是哪個選項（選項主畫面上的「視角廣度」不在選項清單裡，只能從按鈕拿；{@code VanillaOptionsScreen} 用）。 */
@Mixin(OptionInstance.OptionInstanceSliderButton.class)
public interface OptionSliderButtonAccessor {
    @Accessor("instance")
    OptionInstance<?> s1mp1e$instance();
}
