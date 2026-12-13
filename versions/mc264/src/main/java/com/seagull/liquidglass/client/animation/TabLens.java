package com.seagull.liquidglass.client.animation;

/**
 * A selection highlight that moves the way iOS 26's tab-bar selection does (_UIFloatingTabBar + _UILiquidLensView +
 * _UIFlexInteraction, numbers in {@link Ios}), shared by every tab strip / segmented bar / sliding pill. The hotbar
 * runs the tab bar's own model instead ({@link TabBarLens}, the launcher's tabbar.rs).
 *
 * <ul>
 *   <li>A selection change is a touch: the lens LIFTS (clear glass, {@link Ios#LENS_LIFT}) and grows by the flex
 *       interaction's lift scale for its size, slides to the new place, and stays lifted until it has arrived and
 *       {@link Ios#LENS_HANG_S} has passed since the last change; then it settles back ({@link Ios#LENS_UNLIFT}, flex
 *       release spring).</li>
 *   <li>Position: {@link Ios#TAB_TRACK} while changes come in a quick run (wheel, keys: a finger dragging along the
 *       bar), {@link Ios#TAB_SELECT} for a single click (a tap).</li>
 *   <li>While moving it stretches along the motion (speed normalised to 100 pt/s, flex movement scale 0.9 .. 1.1).</li>
 * </ul>
 */
public final class TabLens {
   private static final float FLEX_SPEED_PT = 100.0F;

   private final Ios.Flex flex;
   private final IosSpring x;
   private final IosSpring y;
   private final IosSpring lift;
   private final IosSpring scale;
   private final IosSpring stretch;
   private long lastInput;
   private boolean tracking;
   private boolean horizontal = true;

   /** @param sizePx the highlight's larger side in GUI px (picks the flex variant) */
   public TabLens(float x, float y, float sizePx) {
      this.flex = Ios.Flex.forSize(sizePx * Ios.PT_PER_GUI_PX);
      this.x = new IosSpring(x, Ios.TAB_SELECT.damping, Ios.TAB_SELECT.response);
      this.y = new IosSpring(y, Ios.TAB_SELECT.damping, Ios.TAB_SELECT.response);
      this.lift = new IosSpring(0.0F, Ios.LENS_UNLIFT.damping, Ios.LENS_UNLIFT.response);
      this.scale = new IosSpring(1.0F, this.flex.scale.damping, this.flex.scale.response);
      this.stretch = new IosSpring(0.0F, this.flex.scale.damping, this.flex.scale.response);
   }

   /**
    * A new selected place. {@code quickRun}: part of a run of changes (wheel / keys / drag) — the finger stays down;
    * otherwise a single tap.
    */
   public void select(float nx, float ny, boolean quickRun) {
      if (nx == this.x.target() && ny == this.y.target()) {
         return;
      }
      this.horizontal = Math.abs(nx - this.x.value()) >= Math.abs(ny - this.y.value());
      this.x.setTarget(nx);
      this.y.setTarget(ny);
      this.lastInput = net.minecraft.util.Util.getNanos();
      this.tracking = quickRun;
   }

   public void snap(float nx, float ny) {
      this.x.snap(nx);
      this.y.snap(ny);
      this.lift.snap(0.0F);
      this.scale.snap(1.0F);
      this.stretch.snap(0.0F);
      this.lastInput = 0L;
   }

   public void update(float dt) {
      long now = net.minecraft.util.Util.getNanos();
      boolean hanging = this.lastInput != 0L && now - this.lastInput < Ios.LENS_HANG_NS;
      boolean arriving = Math.abs(this.x.value() - this.x.target()) > 0.35F || Math.abs(this.y.value() - this.y.target()) > 0.35F;
      boolean down = hanging && this.tracking;                       // a finger still on the bar
      boolean lifted = hanging || (this.lastInput != 0L && arriving);
      Ios.Spec pos = down ? Ios.TAB_TRACK : Ios.TAB_SELECT;
      this.x.behavior(pos.damping, pos.response);
      this.y.behavior(pos.damping, pos.response);
      Ios.Spec l = lifted ? Ios.LENS_LIFT : Ios.LENS_UNLIFT;
      this.lift.behavior(l.damping, l.response).setTarget(lifted ? 1.0F : 0.0F);
      Ios.Spec s = lifted ? this.flex.tracking : this.flex.scale;
      this.scale.behavior(s.damping, s.response).setTarget(lifted ? this.flex.liftScale() : 1.0F);
      this.x.update(dt);
      this.y.update(dt);
      this.lift.update(dt);
      this.scale.update(dt);
      float speedPt = (float)Math.hypot(this.x.velocity(), this.y.velocity()) * Ios.PT_PER_GUI_PX;
      this.stretch.behavior(s.damping, s.response).setTarget(Math.min(1.0F, speedPt / FLEX_SPEED_PT));
      this.stretch.update(dt);
      if (!lifted && !arriving && this.lift.value() < 0.002F) {
         this.lastInput = 0L;
      }
   }

   public float x() {
      return this.x.value();
   }

   public float y() {
      return this.y.value();
   }

   /** 0 resting .. 1 lifted (clear glass). */
   public float lift() {
      return Math.max(0.0F, Math.min(1.0F, this.lift.value()));
   }

   private float st() {
      return (Ios.FLEX_MAX_SCALE - 1.0F) * Math.max(-1.0F, Math.min(1.5F, this.stretch.value()));
   }

   /** Width scale (lift + stretch along the motion). */
   public float sx() {
      float sc = Math.max(0.5F, this.scale.value());
      return sc * (this.horizontal ? 1.0F + this.st() : 1.0F - this.st());
   }

   /** Height scale. */
   public float sy() {
      float sc = Math.max(0.5F, this.scale.value());
      return sc * (this.horizontal ? 1.0F - this.st() : 1.0F + this.st());
   }

   public boolean settled() {
      return this.lastInput == 0L && this.lift.value() < 0.002F && Math.abs(this.scale.value() - 1.0F) < 0.002F;
   }
}
