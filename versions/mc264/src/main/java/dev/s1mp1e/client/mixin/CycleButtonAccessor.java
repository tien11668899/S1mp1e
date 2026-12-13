package dev.s1mp1e.client.mixin;

import java.util.function.Function;
import net.minecraft.client.gui.components.AbstractCycleButton;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 不是原版選項的循環按鈕（例如世界裡的「難度」）：名稱、可選的值、值的文字、改值時要通知誰——新的選項畫面把它做成下拉選單
 * （{@code VanillaOptionsScreen}）：選一個值 = setValue 再照原版按鈕的流程通知（難度才會送到伺服器）。26.4 起這些欄位在
 * {@link AbstractCycleButton}（Accessor 只看目標類別自己的欄位）。
 */
@Mixin(AbstractCycleButton.class)
public interface CycleButtonAccessor {
    @Accessor("name")
    Component s1mp1e$name();

    @Accessor("values")
    AbstractCycleButton.ValueListSupplier<Object> s1mp1e$values();

    @Accessor("valueStringifier")
    Function<Object, Component> s1mp1e$stringifier();

    @Accessor("onValueChange")
    AbstractCycleButton.OnValueChange<Object> s1mp1e$onValueChange();
}
