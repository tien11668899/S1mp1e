package com.seagull.liquidglass.client.animation;

/**
 * The selection of iOS 26's floating tab bar, moved the way the launcher's tabbar.rs moves it. Every number is iOS
 * 26.6.2's own, read from the Clock app's bar at 120 Hz (rC3 / rC4, 2026-12-04; tables and fits in
 * C:\ios26pm\logs\clock-tabbar-2026-12-04.md), the same model the title screen's tab bar runs (TitleWidgets.TabBar).
 * This one is for a bar whose selection only ever changes by taps: the hotbar, where a wheel notch or a number key is
 * a tap on that slot. Lengths are iOS pt along the bar.
 *
 * <ul>
 *   <li>A tap on another place sends the lens there at once (damping 0.848, response 0.401 s) and lifts it
 *       (critically damped, response 0.2529 s); it lands no earlier than 0.155 s after the tap.</li>
 *   <li>Lifted it is 16 pt larger both ways and the content seen through it x1.16; the resting selection fades out
 *       (1 - p) while the lens glass fades in four times faster (min(1, 4p)).</li>
 *   <li>Squish: the width changes by a second-order filter (response 0.325, damping 0.321) of the lens speed and its
 *       change, the height by -0.97 of that, the centre by -0.2 of it (tabbar.rs's fit, ~2 pt residual).</li>
 * </ul>
 * Integrated in fixed 0.5 ms steps on the real clock, as the launcher's motion.rs and TitleWidgets do.
 */
public final class TabBarLens {
   public static final float LIFT_GROWTH_PT = 16.0F;
   public static final float CONTENT_LIFT = 0.16F;
   private static final float STEP = 0.0005F;
   private static final float LIFT_R = 0.2529F;
   private static final float LIFT_MIN = 0.155F;
   private static final float TRAVEL_R = 0.401F;
   private static final float TRAVEL_Z = 0.848F;
   private static final float SQUISH_R = 0.325F;
   private static final float SQUISH_Z = 0.321F;
   private static final float SQUISH_KV = 0.011708F;
   private static final float SQUISH_KA = -0.0011524F;

   private long last;
   private float acc;
   private float t;
   /** the lens centre (pt) on the travel spring */
   private float x;
   private float v;
   private float target;
   /** 0 resting .. 1 lifted, critically damped */
   private float lift;
   private float liftV;
   private float liftTarget;
   /** when the last tap came (own clock, s); -1 once its lens has been sent down */
   private float tapT = -1.0F;
   /** the squish filter: the width change (pt) and its rate */
   private float sq;
   private float sqV;
   private float prevX;
   private float prevSpeed;

   public TabBarLens(float x) {
      this.snap(x);
   }

   /** Rests at {@code x}, nothing moving. */
   public void snap(float x) {
      this.x = x;
      this.target = x;
      this.prevX = x;
      this.v = 0.0F;
      this.lift = 0.0F;
      this.liftV = 0.0F;
      this.liftTarget = 0.0F;
      this.sq = 0.0F;
      this.sqV = 0.0F;
      this.prevSpeed = 0.0F;
      this.tapT = -1.0F;
   }

   /** A tap on the place at {@code x}: the lens lifts and goes there. */
   public void tap(float x) {
      this.target = x;
      this.liftTarget = 1.0F;
      this.tapT = this.t;
   }

   /** Runs the model up to now (at most 2 s of catching up, long after every spring has stopped). */
   public void update() {
      long now = System.nanoTime();
      float dt = this.last == 0L ? 0.0F : Math.min(2.0F, (float)(now - this.last) / 1.0E9F);
      this.last = now;
      this.acc += dt;
      int n = (int)Math.floor(this.acc / STEP);
      this.acc -= (float)n * STEP;
      for (int i = 0; i < n; i++) {
         this.step();
      }
   }

   private void step() {
      this.t += STEP;
      if (this.tapT >= 0.0F && this.t >= this.tapT + LIFT_MIN) {
         this.liftTarget = 0.0F;
         this.tapT = -1.0F;
      }
      float wl = (float)(2.0 * Math.PI / (double)LIFT_R);
      this.liftV += (wl * wl * (this.liftTarget - this.lift) - 2.0F * wl * this.liftV) * STEP;
      this.lift += this.liftV * STEP;
      float wt = (float)(2.0 * Math.PI / (double)TRAVEL_R);
      this.v += (wt * wt * (this.target - this.x) - 2.0F * TRAVEL_Z * wt * this.v) * STEP;
      this.x += this.v * STEP;
      float vel = (this.x - this.prevX) / STEP;
      this.prevX = this.x;
      float speed = Math.abs(vel);
      float accel = (speed - this.prevSpeed) / STEP;
      this.prevSpeed = speed;
      float u = SQUISH_KV * speed + SQUISH_KA * accel;
      float ws = (float)(2.0 * Math.PI / (double)SQUISH_R);
      this.sqV += (ws * ws * (u - this.sq) - 2.0F * SQUISH_Z * ws * this.sqV) * STEP;
      this.sq += this.sqV * STEP;
   }

   /** 0 resting .. 1 lifted. */
   public float lift() {
      return Math.max(0.0F, Math.min(1.0F, this.lift));
   }

   /** The lens centre (pt), the squish's shift included. */
   public float centre() {
      return this.x - 0.2F * this.sq;
   }

   /** The lens width (pt) for a resting width {@code restW}. */
   public float width(float restW) {
      return restW + LIFT_GROWTH_PT * this.lift() + this.sq;
   }

   /** The lens height (pt) for a resting height {@code restH}. */
   public float height(float restH) {
      return restH + LIFT_GROWTH_PT * this.lift() - 0.97F * this.sq;
   }

   /** The scale of the content seen through the lens. */
   public float contentScale() {
      return 1.0F + CONTENT_LIFT * this.lift();
   }

   /** For tests: the spring's own position (no squish), its target, the squish (pt). */
   public float rawX() {
      return this.x;
   }

   public float target() {
      return this.target;
   }

   public float squish() {
      return this.sq;
   }

   public boolean moving() {
      return this.tapT >= 0.0F || Math.abs(this.x - this.target) > 0.01F || Math.abs(this.v) > 0.05F || this.lift > 0.0005F
         || Math.abs(this.liftV) > 0.01F || Math.abs(this.sq) > 0.01F || Math.abs(this.sqV) > 0.2F;
   }
}
