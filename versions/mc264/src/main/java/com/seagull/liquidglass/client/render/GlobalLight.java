package com.seagull.liquidglass.client.render;

import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.UniformType;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * iOS 26's global light for Liquid Glass, driven by the camera (in game) or the mouse (on screens) instead of the
 * device's attitude. A port of LightSourceSupport's motion provider, every number read from the iOS 26.6.2 dyld cache
 * on 2026-12-10 (+[LSSSettings _defaultSettings], -[LSSMotionBasedProvider _update:timestamp:], -[LSSMotionBasedLightSource
 * updateTargetDirectionWithOrientation:goToRest:timestamp:], -[LSSRotationAccumulator update:], _LSSCAParamsMake), the
 * lane shuffles checked by running the disassembly on known inputs:
 *
 * <ul>
 *   <li>The light sits 18 deg off the screen normal at azimuth -108 deg (lightDefaultAltitude / Azimuth): device-frame
 *       direction (0.0955, -0.2939, -0.9511), (0, 0, -1) turned about y by the altitude and about z by -azimuth.</li>
 *   <li>It is pinned to an anchor attitude: world direction = anchor * local; the screen sees attitude^-1 * world. While
 *       the light is "at rest" the anchor follows the device (the highlight stays put); once the device moves, the anchor
 *       stays, so turning the device (here the camera, or the cursor) makes the highlight run round the glass.</li>
 *   <li>Motion level: the angle between successive screen normals per 1/30 s update, minus a 0.001 noise floor, capped at
 *       0.2 (motion_maxDelta), summed over the last 90 updates (3 s). The light follows the world above 0.2 and goes
 *       back to rest below 0.1 (motion_orientationActivate / DeactivateThreshold, the responsive pair iOS uses when
 *       something asks for orientation as well; light alone is 0.75 / 0.2).</li>
 *   <li>States (LSSMotionBasedLightSource): 4 settled (anchor follows), 0 free (anchor fixed; if the normal stays more than
 *       12.5 deg away for 10 s, or 25 deg for 5 s, a reset starts), 1 fading out, 2 / 3 fading in after the swap
 *       (moving / resting). A reset fades the light over 1.5 s with u (8 - 16 u), u = (p - 0.5)^2: 1 -> 0 -> 1, and moves
 *       the anchor to the device at the halfway point, while it is dark.</li>
 *   <li>Window-server parameters (_LSSCAParamsMake): t = clamp(|d.xy| / sin 18 deg, 0, 1); globalLightAngle =
 *       atan2(-d.y, d.x) (y down, 72 deg at rest); opacity = intensity (1 - (1 - t)^2); spread = pi/4 + 3pi/4 (1 - t)^6.
 *       A global glass highlight adds the angle + pi/2 to its own key / fill angles (0 / pi), takes the spread and
 *       multiplies its colour by the opacity (CA::OGL::SDFNode::apply).</li>
 * </ul>
 */
public final class GlobalLight {
   private GlobalLight() {
   }

   // ---- LightSourceSupport defaults (+[LSSSettings _defaultSettings]) ----
   private static final double AZIMUTH = Math.toRadians(-108.0), ALTITUDE = Math.toRadians(18.0);
   private static final double RESET_SMALL_COS = Math.cos(Math.toRadians(12.5)), RESET_LARGE_COS = Math.cos(Math.toRadians(25.0));
   private static final double RESET_TIMEOUT_SMALL = 10.0, RESET_TIMEOUT_LARGE = 5.0, FADE = 1.5;
   private static final double ACTIVATE = 0.2, DEACTIVATE = 0.1, MAX_DELTA = 0.2, NOISE_FLOOR = 0.001;
   private static final double TICK = 1.0 / 30.0;
   private static final int WINDOW = 90;
   /** -[LSSMotionBasedLightSource ...]: the anchor counts as the device when every component is within 1e-4. */
   private static final double SAME = 1.0E-4;
   private static final double ALIGN = Math.sin(ALTITUDE);
   /** Cursor travel of one screen height = this tilt (rad); iOS has no mouse, chosen so a hand's sweep reads like a tilt. */
   private static final double MOUSE_TILT = Math.toRadians(45.0);

   private static final Vector3d LOCAL = new Vector3d(0.0, 0.0, -1.0)
      .rotate(new Quaterniond().rotationZ(-AZIMUTH).mul(new Quaterniond().rotationY(ALTITUDE)));

   // ---- state ----
   private static final Quaterniond att = new Quaterniond(), anchor = new Quaterniond(), tmp = new Quaterniond();
   private static final Vector3d prevNormal = new Vector3d(0.0, 0.0, 1.0), v = new Vector3d();
   private static final double[] ring = new double[WINDOW];
   private static int ringPos, state = 4;
   private static double motion, elapsed, intensity = 1.0, tickAcc;
   private static boolean lightInMotion, started;
   private static long lastNs;
   /** Attitude source: 0 none yet, 1 camera, 2 mouse. */
   private static int mode;
   private static final Quaterniond mouseBase = new Quaterniond();
   private static double mouseX0, mouseY0;

   // ---- output (window-server parameters, this frame) ----
   private static float angle = (float) Math.atan2(-LOCAL.y, LOCAL.x), opacity = 1.0F, spread = (float) (Math.PI / 4.0);

   private static final BindGroupLayout LAYOUT_ = BindGroupLayout.builder().withUniform("LiquidLight", UniformType.UNIFORM_BUFFER).build();
   private static final ByteBuffer DATA = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder());
   private static GpuBuffer ubo;
   private static boolean uboFailed;
   /** Test switch: the highlight band drawn in red (the uniform's w sent negative). */
   private static final boolean DEBUG = "1".equals(System.getenv("S1MP1E_LIGHT_DEBUG"));

   /** The bind group the glass pipelines that follow the light add ("LiquidLight": angle, opacity, cos spread, px per pt). */
   public static BindGroupLayout layout() {
      return LAYOUT_;
   }

   /** globalLightAngle (rad, screen y down): key light (cos, sin) after iOS's + pi/2, fill opposite. */
   public static float angle() {
      return angle;
   }

   public static float opacity() {
      return opacity;
   }

   public static float spread() {
      return spread;
   }

   /** Once per frame, before any render pass (GameRenderer.render HEAD): steps the light and writes the uniform block. */
   public static void frame() {
      Minecraft mc = Minecraft.getInstance();
      long now = System.nanoTime();
      double dt = lastNs == 0L ? 0.0 : Math.min((now - lastNs) * 1.0E-9, 1.0);
      lastNs = now;
      try {
         sampleAttitude(mc);
      } catch (Throwable t) {
         return;
      }
      if (!started) {
         started = true;
         anchor.set(att);
         att.transform(prevNormal.set(0.0, 0.0, 1.0));
      }
      // the light's own updates run at iOS's 30 Hz (the motion window and its caps are per update)
      tickAcc += dt;
      int n = 0;
      while (tickAcc >= TICK && n++ < 8) {
         tickAcc -= TICK;
         tick();
      }
      if (tickAcc >= TICK) tickAcc = 0.0;
      output();
      write(mc);
   }

   private static void sampleAttitude(Minecraft mc) {
      Window w = mc.getWindow();
      boolean camera = mc.gui.screen() == null && mc.level != null && mc.player != null;
      if (camera) {
         Camera cam = mc.gameRenderer.mainCamera();
         var r = cam.rotation();
         if (mode != 1) {
            mode = 1;
            rebase(new Quaterniond(r.x, r.y, r.z, r.w));
         }
         att.set(r.x, r.y, r.z, r.w).normalize();
      } else {
         double sx = mc.mouseHandler.getScaledXPos(w), sy = mc.mouseHandler.getScaledYPos(w);
         double h = Math.max(1.0, w.getGuiScaledHeight());
         if (mode != 2) {
            // from the camera: the screen starts where the view was; from nothing (title screen): upright
            mouseBase.set(mode == 0 ? new Quaterniond() : att);
            mode = 2;
            mouseX0 = sx;
            mouseY0 = sy;
            rebase(mouseBase);
         }
         // the cursor turns a virtual device the way the mouse turns the camera: right = yaw right, down = pitch down
         double yaw = (sx - mouseX0) / h * MOUSE_TILT, pitch = (sy - mouseY0) / h * MOUSE_TILT;
         att.set(mouseBase).rotateY(-yaw).rotateX(-pitch).normalize();
      }
   }

   /** A new attitude source: the light starts settled on it, so nothing jumps. */
   private static void rebase(Quaterniond q) {
      att.set(q).normalize();
      anchor.set(att);
      att.transform(prevNormal.set(0.0, 0.0, 1.0));
      java.util.Arrays.fill(ring, 0.0);
      motion = 0.0;
      lightInMotion = false;
      state = 4;
      elapsed = 0.0;
      intensity = 1.0;
   }

   /** One 1/30 s update: -[LSSMotionBasedProvider _update:timestamp:] with the light feature (no pausing). */
   private static void tick() {
      // -[LSSRotationAccumulator update:]: the angle between successive screen normals, noise floor, cap, 3 s window
      att.transform(v.set(0.0, 0.0, 1.0));
      double a = Math.acos(Math.max(-1.0, Math.min(1.0, v.dot(prevNormal))));
      prevNormal.set(v);
      double sample = Math.max(0.0, Math.min(MAX_DELTA, a - NOISE_FLOOR));
      ring[ringPos] = sample;
      ringPos = (ringPos + 1) % WINDOW;
      // -[LSSAccumulator addSample:] sums the whole window every update
      double sum = 0.0;
      for (double r : ring) sum += r;
      motion = sum;
      // -[LSSMotionBasedProvider _updateLight:motionLevel:activateLevel:deactivateLevel:timestamp:]
      if (!lightInMotion && motion > ACTIVATE) {
         lightInMotion = true;
      } else if (lightInMotion && motion < DEACTIVATE) {
         lightInMotion = false;
      }
      step(!lightInMotion, TICK);
   }

   /** -[LSSMotionBasedLightSource updateTargetDirectionWithOrientation:goToRest:timestamp:]. */
   private static void step(boolean goToRest, double dt) {
      switch (state) {
         case 4 -> {
            if (goToRest) {
               anchor.set(att);
            } else {
               state = 0;
               elapsed = 0.0;
            }
         }
         case 0 -> {
            if (goToRest) {
               elapsed = 0.0;
               state = same(anchor, att) ? 4 : 1;
            } else {
               double c = normalCos(anchor, att);
               elapsed = c < RESET_SMALL_COS ? elapsed + dt : 0.0;
               double timeout = c < RESET_LARGE_COS ? RESET_TIMEOUT_LARGE : RESET_TIMEOUT_SMALL;
               if (elapsed >= timeout) {
                  elapsed = 0.0;
                  state = 1;
               }
            }
         }
         case 3 -> {
            anchor.set(att);
            if (!goToRest) state = 2;
            fade(goToRest, dt);
         }
         default -> fade(goToRest, dt);   // 1, 2
      }
   }

   private static void fade(boolean goToRest, double dt) {
      elapsed += dt;
      double p = elapsed / FADE;
      if (p < 1.0) {
         double u = ((float) p - 0.5) * ((float) p - 0.5);
         intensity = p <= 0.0 ? 0.0 : u * (8.0 - 16.0 * u);
      } else {
         intensity = 1.0;
      }
      if (p > 0.5 && state == 1) {
         // halfway, while dark: the light moves back to its place on the device
         anchor.set(att);
         state = goToRest ? 3 : 2;
         return;
      }
      if (p >= 1.0) state = state == 3 ? 4 : 0;
   }

   private static boolean same(Quaterniond a, Quaterniond b) {
      return Math.abs(a.x - b.x) < SAME && Math.abs(a.y - b.y) < SAME && Math.abs(a.z - b.z) < SAME && Math.abs(a.w - b.w) < SAME;
   }

   /** cos of the angle between the two attitudes' screen normals (turning about the normal does not count). */
   private static double normalCos(Quaterniond a, Quaterniond b) {
      Vector3d na = a.transform(new Vector3d(0.0, 0.0, 1.0));
      Vector3d nb = b.transform(new Vector3d(0.0, 0.0, 1.0));
      return na.dot(nb);
   }

   /** _LSSCAParamsMake on the direction the screen sees now (this frame's attitude, the anchor of the last update). */
   private static void output() {
      anchor.transform(v.set(LOCAL));
      att.conjugate(tmp).transform(v);
      double x = v.x, y = v.y;
      double g = Math.abs(x) < 1.0E-6 && Math.abs(y) < 1.0E-6 ? 0.0 : Math.atan2(-y, x);
      double t = Math.max(0.0, Math.min(1.0, Math.sqrt(x * x + y * y) / ALIGN));
      double u = 1.0 - t, u2 = u * u;
      angle = (float) g;
      opacity = (float) (intensity * (1.0 - u2));
      spread = (float) (Math.PI / 4.0 + 3.0 * Math.PI / 4.0 * u2 * u2 * u2);
   }

   private static void write(Minecraft mc) {
      if (uboFailed) return;
      try {
         if (ubo == null || ubo.isClosed()) {
            ubo = RenderSystem.getDevice().createBuffer(() -> "s1mp1e global light", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, 16 + GlassGroups.BYTES);
         }
         DATA.clear();
         float ppt = Math.max(1.0F, (float) mc.getWindow().getGuiScale());
         DATA.putFloat(angle).putFloat(opacity).putFloat((float) Math.cos(spread)).putFloat(DEBUG ? -ppt : ppt);
         DATA.flip();
         RenderSystem.getDevice().createCommandEncoder().writeToBuffer(ubo.slice(0L, 16L), DATA);
      } catch (Throwable t) {
         uboFailed = true;
         System.out.println("[S1mp1e] global light uniform disabled: " + t);
      }
   }

   /** The glass groups' table after the light (GlassGroups.upload, at GuiRenderer.render HEAD). */
   public static void writeGroups(ByteBuffer data) {
      if (uboFailed || ubo == null || ubo.isClosed()) return;
      try {
         RenderSystem.getDevice().createCommandEncoder().writeToBuffer(ubo.slice(16L, data.remaining()), data);
      } catch (Throwable t) {
         uboFailed = true;
         System.out.println("[S1mp1e] glass group uniform disabled: " + t);
      }
   }

   /** RenderSystem.bindDefaultUniforms: every pass gets the light (only the pipelines that declare it read it). */
   public static void bind(RenderPass pass) {
      if (ubo != null && !ubo.isClosed()) pass.setUniform("LiquidLight", ubo);
   }

   /** Debug line for tests. */
   public static String debug() {
      return String.format(java.util.Locale.ROOT, "state %d motion %.3f lit %s angle %.1f opacity %.2f spread %.1f intensity %.2f mode %d",
         state, motion, lightInMotion, Math.toDegrees(angle), opacity, Math.toDegrees(spread), intensity, mode);
   }
}
