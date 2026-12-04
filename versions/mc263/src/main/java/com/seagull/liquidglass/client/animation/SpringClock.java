package com.seagull.liquidglass.client.animation;

/**
 * An iOS spring as a pure function of the clock: {@link #value()} is the closed-form spring position at "now" for
 * the current leg, so it reads the same however often it is queried in a frame and needs no per-frame update. A new
 * target starts a new leg from the live position AND velocity (UIKit retargeting), so interrupting never pops.
 */
public final class SpringClock {
   private Ios.Spec spec;
   private float target;
   private float x0;
   private float v0;
   private float from;
   private long legStart;

   public SpringClock(float initial, Ios.Spec spec) {
      this.spec = spec;
      this.target = initial;
      this.from = initial;
   }

   private static long now() {
      return net.minecraft.util.Util.getNanos();
   }

   /** The live offset from the target and velocity, or null when settled. */
   private float[] live() {
      if (this.legStart == 0L) {
         return null;
      }
      float t = (float)(now() - this.legStart) / 1.0E9F;
      float[] o = Ios.offset(this.spec, this.x0, this.v0, t);
      float scale = Math.max(1.0E-3F, Math.abs(this.x0) + Math.abs(this.v0) * this.spec.response);
      if (t > this.spec.response * 0.25F && Math.abs(o[0]) < 2.0E-4F * scale && Math.abs(o[1]) < 2.0E-3F * scale / this.spec.response) {
         this.legStart = 0L;
         return null;
      }
      return o;
   }

   public float value() {
      float[] o = this.live();
      return o == null ? this.target : this.target + o[0];
   }

   public float velocity() {
      float[] o = this.live();
      return o == null ? 0.0F : o[1];
   }

   public float target() {
      return this.target;
   }

   /** Where the current leg started (for callers that clamp a fade to its two ends). */
   public float from() {
      return this.from;
   }

   public boolean isIdle() {
      return this.live() == null;
   }

   public Ios.Spec spec() {
      return this.spec;
   }

   public void to(float t) {
      this.to(t, this.spec);
   }

   /** New target (and spring), continuing from the live position and velocity. */
   public void to(float t, Ios.Spec spec) {
      if (t == this.target && spec == this.spec) {
         return;
      }
      float[] o = this.live();
      float cur = o == null ? this.target : this.target + o[0];
      float vel = o == null ? 0.0F : o[1];
      this.spec = spec;
      if (t == cur && vel == 0.0F) {
         this.target = t;
         this.from = t;
         this.legStart = 0L;
         return;
      }
      this.from = cur;
      this.target = t;
      this.x0 = cur - t;
      this.v0 = vel;
      this.legStart = now();
   }

   public void snap(float t) {
      this.target = t;
      this.from = t;
      this.x0 = 0.0F;
      this.v0 = 0.0F;
      this.legStart = 0L;
   }
}
