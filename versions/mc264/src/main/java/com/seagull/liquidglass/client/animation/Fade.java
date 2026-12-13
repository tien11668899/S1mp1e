package com.seagull.liquidglass.client.animation;

/**
 * An eased 0..1 (or any range) level — opacity, highlight, lift — driven by an iOS spring ({@link Ios}) instead of a
 * fixed duration: each leg starts from the live value and velocity, and the value stays between the leg's two ends
 * (a fade never overshoots). Was a linear fade over N ms until 2026-11-09 (user: everything moves on iOS's own
 * springs, 「參數要一樣」).
 */
public final class Fade {
   private final SpringClock spring;

   public Fade(float initial, Ios.Spec spec) {
      this.spring = new SpringClock(initial, spec);
   }

   public void to(float t) {
      this.spring.to(t);
   }

   /** This leg on another spring (e.g. iOS's separate in / out springs). */
   public void to(float t, Ios.Spec spec) {
      this.spring.to(t, spec);
   }

   public void snap(float t) {
      this.spring.snap(t);
   }

   public float value() {
      float v = this.spring.value();
      float a = this.spring.from();
      float b = this.spring.target();
      return a < b ? Math.max(a, Math.min(b, v)) : Math.max(b, Math.min(a, v));
   }

   public float target() {
      return this.spring.target();
   }

   public boolean isIdle() {
      return this.spring.isIdle();
   }

   public boolean isVisible() {
      return this.value() > 0.004F;
   }
}
