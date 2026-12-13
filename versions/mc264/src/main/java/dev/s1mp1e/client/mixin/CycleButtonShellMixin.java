package dev.s1mp1e.client.mixin;

import dev.s1mp1e.client.gui.SettingsShell;
import net.minecraft.client.gui.components.AbstractCycleButton;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Exposes a cycle button's caption and current value text separately (its message is "caption: value"). Since 26.4 the
 * name, value and stringifier live in {@link AbstractCycleButton} (Mixin shadows only the target's own fields), so this
 * mixin extends it to read them; the constructor only satisfies javac and is never merged.
 */
@Mixin(CycleButton.class)
public abstract class CycleButtonShellMixin<T> extends AbstractCycleButton<T> implements SettingsShell.CycleAccess {

    @Shadow @Final private CycleButton.DisplayState displayState;

    protected CycleButtonShellMixin() {
        super(0, 0, 0, 0, null, 0, null, null, null, null, null, null);
    }

    @Override
    public Component s1mp1e$caption() {
        return this.name;
    }

    @Override
    public boolean s1mp1e$captionOmitted() {
        return this.displayState != CycleButton.DisplayState.NAME_AND_VALUE;
    }

    @Override
    public Component s1mp1e$valueText() {
        return this.valueStringifier.apply(this.value);
    }
}
