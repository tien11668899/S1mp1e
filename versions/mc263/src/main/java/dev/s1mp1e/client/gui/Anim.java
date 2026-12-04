package dev.s1mp1e.client.gui;

import com.seagull.liquidglass.client.animation.Ios;
import com.seagull.liquidglass.client.animation.SpringClock;

/**
 * The sliding selection highlight (category tabs, module list): iOS 26's tab-bar selection spring
 * ({@link Ios#TAB_SELECT}, damping 0.9, response 0.4) as a pure function of the clock. A new target continues from the
 * live position and velocity, so a change mid-slide carries on smoothly. (Was a 220 ms ease-out-back until
 * 2026-11-09.)
 */
public final class Anim {

    private final SpringClock spring;

    public Anim(float initial) { this.spring = new SpringClock(initial, Ios.TAB_SELECT); }

    /** Slide to {@code t}, continuing from wherever the value stands right now. */
    public void to(float t) { spring.to(t); }

    /** Slide to {@code t} on another spring (e.g. {@link Ios#TAB_TRACK} while the pointer drags). */
    public void to(float t, Ios.Spec spec) { spring.to(t, spec); }

    /** Jump straight there, cancelling any leg in flight (e.g. on a list rebuild). */
    public void snap(float t) { spring.snap(t); }

    public float value() { return spring.value(); }

    public float velocity() { return spring.velocity(); }

    public boolean isIdle() { return spring.isIdle(); }
}
