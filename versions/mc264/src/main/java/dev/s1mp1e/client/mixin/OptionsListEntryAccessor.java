package dev.s1mp1e.client.mixin;

import java.util.List;
import net.minecraft.client.gui.components.OptionsList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 選項清單的一列：裡面的按鈕各自對應哪個原版選項（{@code VanillaOptionsScreen} 用）。OptionsList.Entry 是 protected，用名字指定。 */
@Mixin(targets = "net.minecraft.client.gui.components.OptionsList$Entry")
public interface OptionsListEntryAccessor {
    @Accessor("children")
    List<OptionsList.OptionInstanceWidget> s1mp1e$children();
}
