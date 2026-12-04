package dev.s1mp1e.o.mixin;

import net.minecraft.block.entity.SignBlockEntity;
import net.minecraft.client.gui.screen.inventory.menu.SignEditScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The sign and the edited row of the sign-edit screen, for {@link SignTypingMixin}. */
@Mixin(SignEditScreen.class)
public interface SignEditScreenAccessor {
    @Accessor("sign")
    SignBlockEntity s1mp1e$sign();

    @Accessor("row")
    int s1mp1e$row();
}
