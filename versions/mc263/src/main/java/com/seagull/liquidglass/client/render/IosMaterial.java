package com.seagull.liquidglass.client.render;

import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.gui.render.TextureSetup;

/**
 * iOS's system materials, numbers from iOS 26.6.2's CoreMaterial recipes (/System/Library/PrivateFrameworks/
 * CoreMaterial.framework/*.materialrecipe): blur radius (iOS points, over a 1/4-scale backdrop), saturation, brightness
 * and the 4-point luminance curve with its amount; the glass/selected recipe is a colour matrix instead.
 *
 * <p>A glass element picks one by passing {@link #textureSetup()} (the blurred backdrop for its radius) and
 * {@link #color(int)} (the material id rides in the vertex colour's alpha, 1..63; glass.fsh holds the same table in the
 * same order and applies saturation / brightness / luminance curve / matrix / tint to the blurred backdrop it samples,
 * keeping the liquid-glass edge refraction, rim light and shadow on top).
 *
 * <p>Which scene uses which (the iOS counterpart): bars over content (hotbar strip, tab strips) = Chrome; small floating
 * HUD labels and panels over the world = UltraThin; cards and notifications = Platters; panels inside menus = Regular;
 * full-screen menu surfaces = Thick; buttons and fields = toolbar button; a selected pill = the glass/selected matrix.
 * In game the dark variants (dark mode), so white text reads over any world.
 */
public enum IosMaterial {
   //                        id  blur  sat   bright lumAmt  lum0   lum1   lum2   lum3
   ULTRA_THIN_DARK(1, 22.5F, 1.1F, 0.0F, 0.5F, 0.24F, 0.24F, 0.30F, 0.39F),
   ULTRA_THIN_LIGHT(2, 22.5F, 1.1F, 0.12F, 0.5F, 0.45F, 0.55F, 0.65F, 0.68F),
   THIN_DARK(3, 30.0F, 1.35F, 0.0F, 0.6F, 0.20F, 0.21F, 0.10F, 0.15F),
   THIN_LIGHT(4, 30.0F, 1.35F, 0.12F, 0.6F, 0.725F, 0.825F, 0.76F, 0.73F),
   REGULAR_DARK(5, 30.0F, 1.5F, 0.0F, 0.75F, 0.16F, 0.26F, 0.10F, 0.10F),
   REGULAR_LIGHT(6, 30.0F, 1.5F, 0.1F, 0.75F, 0.90F, 0.83F, 0.925F, 0.815F),
   THICK_DARK(7, 45.0F, 1.5F, 0.0F, 0.88F, 0.14F, 0.16F, 0.10F, 0.03F),
   THICK_LIGHT(8, 45.0F, 1.5F, 0.045F, 0.88F, 0.99F, 0.95F, 0.98F, 0.905F),
   CHROME_DARK(9, 22.5F, 2.0F, -0.1F, 0.75F, 0.23F, 0.52F, 0.27F, 0.255F),
   CHROME_LIGHT(10, 22.5F, 1.1F, 0.1F, 0.75F, 0.80F, 0.90F, 1.10F, 0.825F),
   PLATTERS_LIGHT(11, 30.0F, 2.4F, 0.0F, 0.6F, 0.775F, 0.85F, 1.05F, 0.94F),
   PLATTERS_DARK(12, 30.0F, 1.4F, -0.03F, 0.4F, 0.41F, -0.40F, 0.30F, 0.0F),
   /** toolbarButtonBackground */
   TOOLBAR_BUTTON(13, 15.0F, 1.1F, 0.0F, 0.5F, 0.24F, 0.24F, 0.30F, 0.39F),
   /** modulesBackground (Control Center), its zoom 0.04 not applied */
   MODULES_BACKGROUND(14, 25.0F, 1.6F, 0.0F, 0.4F, 0.38F, 0.0F, 1.0F, 0.76F),
   DOCK_DARK(15, 30.0F, 1.6F, 0.0F, 0.5F, 0.29F, -0.2F, 0.375F, 0.65F),
   DOCK_LIGHT(16, 30.0F, 1.8F, 0.08F, 0.5F, 0.30F, 0.50F, 1.0F, 0.77F),
   /** platformContentGlass / platformSelected: blur 45 + colour matrix (+0.235 white, desaturated) */
   CONTENT_GLASS(17, 45.0F, 1.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F),
   /** previewBackground: blur 11.2, black tint 0.088 */
   PREVIEW_BACKGROUND(18, 11.2F, 1.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F),
   /** the tab bar's resting selection (UITabSelectionView): the bar's own glass under it, blurred and lifted by a colour
    *  matrix (ios_glass.glsl igTabSelection); its vertex red / green carry the platter (GlassWidgets.tabSelection) */
   TAB_SELECTION(19, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F),
   /** a member of a glass group (GlassGroups): vertex red = its slot in the frame's table; drawn by glass_capsule.fsh
    *  with the group's merged shape and material (GlassWidgets.groupCapsule) */
   GROUP(20, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F),
   /** the lens a UISlider knob lifts into (ios_glass.glsl igSliderLens, GlassWidgets.sliderLens): vertex green = its lift */
   SLIDER_LENS(21, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F),
   /** the tab bar's lifted selection lens (ios_glass.glsl igTabLens, GlassWidgets.tabLens): vertex green = its lift */
   TAB_LENS(22, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F),
   /** UIGlassEffect's clear style (iOS lab rN2; ios_glass.glsl igClear): the backdrop itself, a little clearer
    *  (0.075 + 1.075 c, saturation 1.06), bent at the rim (-h over 0.36 h), a 1 pt blur, no shadow - the hotbar */
   CLEAR(23, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F);

   public final int id;
   public final float blurPt;
   public final float saturation;
   public final float brightness;
   public final float lumAmount;
   public final float[] lum;

   IosMaterial(int id, float blurPt, float saturation, float brightness, float lumAmount, float l0, float l1, float l2, float l3) {
      this.id = id;
      this.blurPt = blurPt;
      this.saturation = saturation;
      this.brightness = brightness;
      this.lumAmount = lumAmount;
      this.lum = new float[]{l0, l1, l2, l3};
   }

   /**
    * The backdrop this material samples: the sharp one, refracted like every glass element (user 2026-11-09: the glass
    * renders the background as before, iOS only sets its parameters — the frost, see glass.fsh IOS_FROST). The
    * quarter-scale material blur ({@link IosBlur#view}) stays available but unused.
    */
   public TextureSetup textureSetup() {
      return TextureSetup.singleTexture(GlassPipeline.backdropView(), GlassPipeline.sampler());
   }

   /**
    * The glass vertex colour for this material: alpha = material id; red / green / blue keep their glass meanings
    * (corner radius scale, white lift as 1 - green, whole-element opacity).
    */
   public int color(int rgb) {
      return this.id << 24 | rgb & 0xFFFFFF;
   }

   /** Default rgb: default corners (red 1), no white lift (green 1), opaque (blue 1). */
   public int color() {
      return this.color(0xFFFFFF);
   }

   /** An existing glass colour switched to this material: its corner / lift / opacity bytes kept, the alpha replaced. */
   public int apply(int glassColor) {
      return this.color(glassColor);
   }
}
