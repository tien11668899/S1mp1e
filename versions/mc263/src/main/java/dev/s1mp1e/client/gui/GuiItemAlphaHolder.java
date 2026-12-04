package dev.s1mp1e.client.gui;

/** The {@link GuiAlpha} in effect when a GUI item was submitted, carried on its render state to the item atlas blit
 *  (GuiItemAlphaMixin): items are blitted after extraction, when no push is active any more. */
public interface GuiItemAlphaHolder {
    float s1mp1e$alpha();
}
