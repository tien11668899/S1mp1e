package com.seagull.liquidglass.client.animation;

/**
 * Every iOS 26 motion number S1mp1e uses, in one place. Read 2026-11-08 from the user's iOS 26.6.2 VM image
 * (UIKitCore / DesignLibrary setDefaultValues bodies, see memory ios26-liquid-glass-internals) unless marked
 * "UIKit API default" (documented public defaults). User 2026-11-09: 「全部交互動畫 全部組件 全部UI都照IOS的動畫做
 * 參數要一樣」 — each Minecraft component takes the spring of its iOS counterpart from here.
 *
 * <p>A spring is (dampingRatio, response) the way UIKit's UIViewSpringAnimationBehavior and SwiftUI describe it:
 * mass 1, stiffness (2&pi;/response)&sup2;, damping 4&pi;&middot;ratio/response. SwiftUI's Spring(duration: d,
 * bounce: b) is response d, ratio 1 - b.
 */
public final class Ios {
   private Ios() {
   }

   /** A spring: damping ratio and response (seconds). */
   public static final class Spec {
      public final float damping;
      public final float response;

      public Spec(float damping, float response) {
         this.damping = damping;
         this.response = response;
      }

      public float omega() {
         return (float)(2.0 * Math.PI / Math.max(1.0E-3F, this.response));
      }

      /** SwiftUI-style bounce (1 - ratio), for code parametrised by duration + bounce. */
      public float bounce() {
         return 1.0F - this.damping;
      }
   }

   private static Spec s(float damping, float response) {
      return new Spec(damping, response);
   }

   // ---- generic -------------------------------------------------------------------------------------------------
   /** UIKit API default: UIView.animate(springDuration: 0.5, bounce: 0) and SwiftUI Spring() — any property change
    *  with no component of its own (fades, sizes, panels appearing). */
   public static final Spec DEFAULT = s(1.0F, 0.5F);
   /** DesignLibrary's quick critically damped spring (response 0.25; 0.2 while dragging) — switch fill. */
   public static final Spec QUICK = s(1.0F, 0.25F);
   public static final Spec QUICK_DRAG = s(1.0F, 0.2F);

   // ---- liquid lens (_UILiquidLensView: switch knob, slider thumb, tab-bar selection) ------------------------------
   /** Small variant: resting (white) -> lifted (clear glass). */
   public static final Spec LENS_LIFT = s(0.625F, 0.27F);
   /** Small variant: lifted -> resting. */
   public static final Spec LENS_UNLIFT = s(0.7F, 0.5F);
   /** Large variant: both directions. */
   public static final Spec LENS_LARGE = s(1.0F, 0.25F);
   /** How long the lens stays lifted after the last touch / selection change. */
   public static final float LENS_HANG_S = 0.22F;
   public static final long LENS_HANG_NS = 220_000_000L;
   /** Resting lens: backdrop displacement 50, blur 6 pt; lifted: displacement 9, blur 0. */
   public static final float LENS_UNLIFTED_BLUR_PT = 6.0F;

   // ---- tab bar (_UIFloatingTabBar selection) ---------------------------------------------------------------------
   /** Selection moving while the finger is down / dragging (or a quick run of changes). */
   public static final Spec TAB_TRACK = s(0.85F, 0.2F);
   /** Selection moving after a tap / when let go: the tab bar lens's travel and UISegmentedControl's selection glide
    *  (damping 0.848, response 0.401; read frame by frame on the Clock tab bar rC3 and the segmented control rG1 /
    *  rA1, 2026-12-04/10 — 0.9 / 0.4 was an earlier estimate). */
   public static final Spec TAB_SELECT = s(0.848F, 0.401F);

   // ---- flex interaction (_UIFlexInteraction: press lift, glow, drag stretch of glass controls) --------------------
   public static final class Flex {
      public final float dimensionPt;
      public final float bigGlow;
      public final float littleGlow;
      public final float littleGlowDissipationPt;
      public final float liftPt;
      public final float movementPt;
      public final Spec scale;
      public final Spec tracking;

      Flex(float dimensionPt, float bigGlow, float littleGlow, float dissipationPt, float liftPt, float movementPt,
           Spec scale, Spec tracking) {
         this.dimensionPt = dimensionPt;
         this.bigGlow = bigGlow;
         this.littleGlow = littleGlow;
         this.littleGlowDissipationPt = dissipationPt;
         this.liftPt = liftPt;
         this.movementPt = movementPt;
         this.scale = scale;
         this.tracking = tracking;
      }

      /** Pressed scale: the element grows by liftPt at its associated dimension. */
      public float liftScale() {
         return 1.0F + this.liftPt / this.dimensionPt;
      }

      /** The variant for an element of this size (pt): small at 44 and below, large at 160 and above, interpolated. */
      public static Flex forSize(float pt) {
         float t = Math.max(0.0F, Math.min(1.0F, (pt - SMALL.dimensionPt) / (LARGE.dimensionPt - SMALL.dimensionPt)));
         if (t <= 0.0F) {
            return SMALL;
         } else if (t >= 1.0F) {
            return LARGE;
         }
         return new Flex(lerp(SMALL.dimensionPt, LARGE.dimensionPt, t), lerp(SMALL.bigGlow, LARGE.bigGlow, t),
            lerp(SMALL.littleGlow, LARGE.littleGlow, t), 50.0F, lerp(SMALL.liftPt, LARGE.liftPt, t),
            lerp(SMALL.movementPt, LARGE.movementPt, t),
            s(lerp(SMALL.scale.damping, LARGE.scale.damping, t), lerp(SMALL.scale.response, LARGE.scale.response, t)),
            s(0.625F, lerp(SMALL.tracking.response, LARGE.tracking.response, t)));
      }

      public static final Flex SMALL = new Flex(44.0F, 1.0F, 0.3F, 50.0F, 16.0F, 10.0F, s(0.375F, 0.4F), s(0.625F, 0.262F));
      public static final Flex LARGE = new Flex(160.0F, 0.0F, 0.2F, 50.0F, 4.0F, 5.0F, s(0.6F, 0.36F), s(0.625F, 0.314F));

      /**
       * {@code _UIFlexInteractionSpec dynamicWithSize:} (read 2026-12-10, launcher ui/flex.rs) for a button w x h pt: a
       * button whose longer side is under 120 pt is ultraSmall (small's numbers, little glow 1); larger ones blend small
       * -> large by their SHORTER side, 44 -> 160 pt. The lift is measured on the longer side: (M + lift) / M, so
       * {@link #liftScale()} works with dimensionPt = the longer side. Press tracking (0.625, 0.262) and release
       * (0.375, 0.4) are what a UIButton glass button does (rA1); larger variants blend toward large's springs.
       */
      public static Flex forButton(float wPt, float hPt) {
         float longer = Math.max(1.0F, Math.max(wPt, hPt));
         if (longer < 120.0F) {
            return new Flex(longer, 1.0F, 1.0F, 50.0F, 16.0F, 10.0F, SMALL.scale, SMALL.tracking);
         }
         float t = Math.max(0.0F, Math.min(1.0F, (Math.min(wPt, hPt) - SMALL.dimensionPt) / (LARGE.dimensionPt - SMALL.dimensionPt)));
         return new Flex(longer, lerp(SMALL.bigGlow, LARGE.bigGlow, t), lerp(SMALL.littleGlow, LARGE.littleGlow, t), 50.0F,
            lerp(SMALL.liftPt, LARGE.liftPt, t), lerp(SMALL.movementPt, LARGE.movementPt, t),
            s(lerp(SMALL.scale.damping, LARGE.scale.damping, t), lerp(SMALL.scale.response, LARGE.scale.response, t)),
            s(0.625F, lerp(SMALL.tracking.response, LARGE.tracking.response, t)));
      }
   }

   /** Drag stretch of a flexed element is clamped to this scale range (movementMin/MaxScale). */
   public static final float FLEX_MIN_SCALE = 0.9F;
   public static final float FLEX_MAX_SCALE = 1.1F;

   // ---- button -> menu (_UIContextMenuLiquidMorphPresentationAnimation, _UIMorphAnimationSettings) ----------------
   /** Position / size / transform / content of a menu or popover growing out of its source. */
   public static final Spec MORPH = s(0.8F, 0.3F);
   /** Closing: the same with contentMorph damping 0.9. */
   public static final Spec MORPH_SHRINK = s(0.9F, 0.3F);
   /** The second step starts response * 0.1 after the first. */
   public static final float MORPH_STEP_DELAY_S = 0.03F;
   public static final Spec MORPH_KICK = s(0.8F, 0.35F);
   public static final Spec MORPH_SETTLE = s(0.8F, 0.5F);
   public static final Spec MORPH_EJECT = s(0.75F, 0.5F);
   public static final Spec MORPH_ABSORB = s(0.8F, 0.7F);
   /** Content fading / un-blurring in. */
   public static final Spec BLUR_IN = s(1.0F, 0.3F);
   /** Content fading / blurring out. */
   public static final Spec BLUR_OUT = s(0.8F, 0.45F);
   /** Content of a closing menu scales up by this much while it blurs out (1.2 .. 1.65). */
   public static final float BLUR_OUT_SCALE_MIN = 1.2F;
   /** Content shrink while a menu collapses. */
   public static final float MORPH_SHRINK_CONTENT = 0.9F;
   /** Reduce Motion replaces every morph spring. */
   public static final Spec REDUCED = s(1.0F, 0.15F);

   // ---- switch (DesignLibrary.Switch, knob = liquid lens) ---------------------------------------------------------
   /** Knob travel: DesignLibrary.Switch spring(response 0.3, dampingFraction 1) — the branch the user's iOS recordings
    *  match (flip tempo measured 0.30 s, critically damped); the other branch (0.47) is not the tap flip. */
   public static final Spec SWITCH_TRAVEL = s(1.0F, 0.3F);
   /** Knob travel after a drag (same spring). */
   public static final Spec SWITCH_TRAVEL_DRAG = s(1.0F, 0.3F);
   /** Knob scale keyframes on a flip: spring to 1.55 for 0.27 s (Spring(duration 0.5, bounce 0)), then linear back
    *  to 1.0 over 0.4 s. */
   public static final float SWITCH_KNOB_PEAK = 1.55F;
   public static final float SWITCH_KNOB_UP_S = 0.27F;
   public static final Spec SWITCH_KNOB_UP = s(1.0F, 0.5F);
   public static final float SWITCH_KNOB_DOWN_S = 0.4F;

   /** The switch knob's scale t seconds after a flip that started at scale {@code from} (the DesignLibrary keyframe
    *  track: SpringKeyframe to 1.55 for 0.27 s, then LinearKeyframe to 1.0 over 0.4 s). */
   public static float switchKnobScale(float from, float t) {
      if (t <= 0.0F) {
         return from;
      }
      float up = switchKnobHold(from, Math.min(t, SWITCH_KNOB_UP_S));
      if (t <= SWITCH_KNOB_UP_S) {
         return up;
      }
      float u = (t - SWITCH_KNOB_UP_S) / SWITCH_KNOB_DOWN_S;
      return u >= 1.0F ? 1.0F : up + (1.0F - up) * u;
   }

   /** The knob held lifted (pressed and dragged): the keyframe's spring toward 1.55 with no way down yet. */
   public static float switchKnobHold(float from, float t) {
      return from + (SWITCH_KNOB_PEAK - from) * step(SWITCH_KNOB_UP, t);
   }

   public static final float SWITCH_KNOB_TOTAL_S = SWITCH_KNOB_UP_S + SWITCH_KNOB_DOWN_S;

   // ---- navigation title (_UINavigationBarTitleTransitionSpec: large title <-> inline) -----------------------------
   public static final float TITLE_FAST_S = 0.45F;
   public static final float TITLE_SLOW_S = 0.7F;
   public static final float TITLE_BLUR_PT = 4.0F;
   public static final float TITLE_HIDDEN_Y_PT = 15.0F;

   // ---- scroll view (UIKit API defaults) --------------------------------------------------------------------------
   /** UIScrollView.DecelerationRate.normal / .fast: velocity kept per millisecond. */
   public static final float DECELERATION_NORMAL = 0.998F;
   public static final float DECELERATION_FAST = 0.99F;
   /** Rubber band constant: x' = (1 - 1 / (x c / d + 1)) d. */
   public static final float RUBBER_BAND = 0.55F;

   /** Time constant (s) of an exponential glide with this deceleration rate per ms: rate^t_ms = e^(-t / tau). */
   public static float decelerationTau(float ratePerMs) {
      return (float)(1.0 / (1000.0 * -Math.log(ratePerMs)));
   }

   // ---- scroll edge effect (ScrollEdgeEffectView: top / bottom pocket) ---------------------------------------------
   public static final float POCKET_LUMA_TRACKING_S = 0.6F;

   // ---- text cursor (UITextCursorView) ---------------------------------------------------------------------------
   /** The caret's blink: animation key {@code _uitcvba}, a 1 s CAKeyframeAnimation on opacity in discrete mode, restarted
    *  whenever the caret moves (read rA5 2026-12-11) — on for 0.5 s, down to 0 in four 37.5 ms steps, off until 0.85 s,
    *  back up in four steps. */
   private static final float[] CARET_T = {0f, 0.5f, 0.5375f, 0.575f, 0.6125f, 0.65f, 0.85f, 0.8875f, 0.925f, 0.9625f, 1f};
   private static final float[] CARET_V = {1f, 1f, 0.75f, 0.5f, 0.25f, 0f, 0f, 0.25f, 0.5f, 0.75f, 1f};

   /** The caret's opacity t seconds after it last moved. */
   public static float caretAlpha(float t) {
      float p = t <= 0.0F ? 0.0F : t - (float) Math.floor(t);
      float v = 1.0F;
      for (int i = 0; i < CARET_T.length; i++) {
         if (p >= CARET_T[i]) v = CARET_V[i];
      }
      return v;
   }

   // ---- conversion ------------------------------------------------------------------------------------------------
   /** iOS points per Minecraft GUI pixel: an 18 px hotbar slot is a 44 pt tab-bar item, a 20 px button 49 pt. */
   public static final float PT_PER_GUI_PX = 44.0F / 18.0F;

   // ---- curves ----------------------------------------------------------------------------------------------------
   /**
    * Step response of a spring released from rest at 0 toward 1, t seconds later (closed form; overshoots above 1
    * when the damping ratio is below 1).
    */
   public static float step(Spec spec, float t) {
      if (t <= 0.0F) {
         return 0.0F;
      }
      return 1.0F - offset(spec, 1.0F, 0.0F, t)[0];
   }

   /**
    * Offset from the target and velocity, t seconds after a spring started at offset x0 with velocity v0 (closed
    * form for damping ratio &le; 1; above 1 is treated as 1).
    */
   public static float[] offset(Spec spec, float x0, float v0, float t) {
      double w = spec.omega();
      double z = Math.min(1.0, spec.damping);
      double x;
      double v;
      if (z >= 0.9999) {
         double e = Math.exp(-w * t);
         double b = v0 + w * x0;
         x = (x0 + b * t) * e;
         v = (v0 - w * b * t) * e;
      } else {
         double wd = w * Math.sqrt(1.0 - z * z);
         double e = Math.exp(-z * w * t);
         double c = Math.cos(wd * t);
         double sn = Math.sin(wd * t);
         double b = (v0 + z * w * x0) / wd;
         x = e * (x0 * c + b * sn);
         v = e * ((-z * w) * (x0 * c + b * sn) + (-x0 * wd * sn + b * wd * c));
      }
      return new float[]{(float)x, (float)v};
   }

   /**
    * A 0..1 transition on this spring, t seconds in: its step response clamped to 0..1 (a fade never overshoots), and
    * exactly 1 once settled (within 0.1 %), so "done" checks fire.
    */
   public static float progress(Spec spec, float t) {
      if (t <= 0.0F) {
         return 0.0F;
      }
      float p = step(spec, t);
      if (t > spec.response && Math.abs(1.0F - p) < 1.0E-3F) {
         return 1.0F;
      }
      return Math.max(0.0F, Math.min(1.0F, p));
   }

   /** Seconds until this spring's step response stays within {@code eps} of 1. */
   public static float settleTime(Spec spec, float eps) {
      float last = 0.0F;
      for (float t = 0.0F; t < 5.0F; t += 0.002F) {
         if (Math.abs(1.0F - step(spec, t)) >= eps) {
            last = t;
         }
      }
      return last + 0.002F;
   }

   /**
    * One frame of a spring following {@code target}: from position x and velocity v, dt seconds on (exact for a target
    * that holds still over the frame). Returns {x, v}.
    */
   public static float[] follow(float x, float v, float target, Spec spec, float dt) {
      float[] o = offset(spec, x - target, v, Math.max(0.0F, Math.min(dt, 0.1F)));
      o[0] += target;
      return o;
   }

   static float lerp(float a, float b, float t) {
      return a + (b - a) * t;
   }
}
