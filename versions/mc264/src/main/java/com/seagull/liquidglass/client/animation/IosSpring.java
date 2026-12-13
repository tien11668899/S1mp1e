package com.seagull.liquidglass.client.animation;

/**
 * Apple's spring, parameterised the way UIKit and SwiftUI describe it: a damping ratio and a response (the period of
 * the undamped oscillation, in seconds). With mass 1 that is stiffness (2&pi;/response)&sup2; and damping
 * 4&pi;&middot;ratio/response, the model behind UIViewSpringAnimationBehavior(dampingRatio:response:) and SwiftUI's
 * spring(response:dampingFraction:). The behaviour can change while the spring moves (value and velocity carry over),
 * the way UIKit retargets a running spring, e.g. from a finger-tracking spring to the release spring.
 */
public final class IosSpring {
   private float value;
   private float velocity;
   private float target;
   private float omega;
   private float zeta;

   public IosSpring(float initial, float dampingRatio, float response) {
      this.value = initial;
      this.target = initial;
      this.behavior(dampingRatio, response);
   }

   /** Switches to another (dampingRatio, response) pair; the current value and velocity are kept. */
   public IosSpring behavior(float dampingRatio, float response) {
      this.zeta = dampingRatio;
      this.omega = (float)(2.0 * Math.PI / Math.max(response, 1.0E-3F));
      return this;
   }

   public void setTarget(float target) {
      this.target = target;
   }

   public float target() {
      return this.target;
   }

   public float value() {
      return this.value;
   }

   public float velocity() {
      return this.velocity;
   }

   public void snap(float v) {
      this.value = v;
      this.target = v;
      this.velocity = 0.0F;
   }

   /** Advances by dt seconds in sub-steps of at most 1/480 s (semi-implicit Euler), so any frame rate gives the same curve. */
   public void update(float dt) {
      if (!(dt > 0.0F)) {
         return;
      }
      dt = Math.min(dt, 0.1F);
      int n = Math.max(1, (int)Math.ceil(dt * 480.0F));
      float h = dt / (float)n;
      for (int i = 0; i < n; i++) {
         float a = -this.omega * this.omega * (this.value - this.target) - 2.0F * this.zeta * this.omega * this.velocity;
         this.velocity += a * h;
         this.value += this.velocity * h;
      }
      if (!Float.isFinite(this.value) || !Float.isFinite(this.velocity)) {
         this.snap(this.target);
      }
   }
}
