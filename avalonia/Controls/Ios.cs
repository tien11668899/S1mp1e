using System;
using Avalonia.Animation.Easings;

namespace S1mp1e.Controls;

/// <summary>
/// Every iOS 26 motion number the launcher uses — the same table as the game's <c>animation/Ios.java</c>, read from
/// the user's iOS 26.6.2 VM image (UIKitCore / DesignLibrary defaults) unless marked "UIKit API default". User
/// 2026-11-09: 「全部交互動畫 全部組件 全部UI都照IOS的動畫做 參數要一樣」, then 「改啟動器」.
///
/// A spring is (damping ratio, response) as UIKit's UIViewSpringAnimationBehavior and SwiftUI describe it: mass 1,
/// stiffness (2π/response)², damping 4π·ratio/response. SwiftUI's Spring(duration: d, bounce: b) = response d,
/// ratio 1 − b — so <see cref="GlassMotion.Spring.Tune"/>(response, <see cref="Spec.Bounce"/>) is the same spring.
/// </summary>
internal static class Ios
{
    public readonly record struct Spec(double Damping, double Response)
    {
        public double Omega => 2 * Math.PI / Math.Max(1e-3, Response);
        public double Bounce => 1 - Damping;
    }

    // ---- generic ---------------------------------------------------------------------------------------------------
    /// <summary>UIKit API default: UIView.animate(springDuration: 0.5, bounce: 0), SwiftUI Spring().</summary>
    public static readonly Spec Default = new(1.0, 0.5);
    /// <summary>DesignLibrary's quick critically damped spring (0.25; 0.2 while dragging): the switch fill.</summary>
    public static readonly Spec Quick = new(1.0, 0.25);
    public static readonly Spec QuickDrag = new(1.0, 0.2);

    // ---- liquid lens (_UILiquidLensView: switch knob, slider thumb, tab-bar selection) --------------------------------
    public static readonly Spec LensLift = new(0.625, 0.27);
    public static readonly Spec LensUnlift = new(0.7, 0.5);
    public const double LensHangS = 0.22;

    // ---- tab bar (_UIFloatingTabBar selection) -----------------------------------------------------------------------
    public static readonly Spec TabTrack = new(0.85, 0.2);
    public static readonly Spec TabSelect = new(0.9, 0.4);

    // ---- flex interaction (_UIFlexInteraction: press lift + glow of glass controls) ----------------------------------
    public readonly record struct Flex(double DimensionPt, double BigGlow, double LittleGlow, double LiftPt, double MovementPt,
                                       Spec Scale, Spec Tracking)
    {
        public double LiftScale => 1 + LiftPt / DimensionPt;
    }
    public static readonly Flex FlexSmall = new(44, 1.0, 0.3, 16, 10, new Spec(0.375, 0.4), new Spec(0.625, 0.262));
    public static readonly Flex FlexLarge = new(160, 0.0, 0.2, 4, 5, new Spec(0.6, 0.36), new Spec(0.625, 0.314));
    public const double FlexMinScale = 0.9, FlexMaxScale = 1.1;

    /// <summary>The flex variant for an element this big (pt ≈ DIP): small at 44 and below, large at 160 and up.</summary>
    public static Flex FlexFor(double sizePt)
    {
        double t = Math.Clamp((sizePt - FlexSmall.DimensionPt) / (FlexLarge.DimensionPt - FlexSmall.DimensionPt), 0, 1);
        static double L(double a, double b, double t) => a + (b - a) * t;
        if (t <= 0) return FlexSmall;
        if (t >= 1) return FlexLarge;
        return new Flex(L(44, 160, t), L(1, 0, t), L(0.3, 0.2, t), L(16, 4, t), L(10, 5, t),
            new Spec(L(0.375, 0.6, t), L(0.4, 0.36, t)), new Spec(0.625, L(0.262, 0.314, t)));
    }

    // ---- button -> menu (_UIContextMenuLiquidMorphPresentationAnimation, _UIMorphAnimationSettings) ------------------
    /// <summary>Position / width / height / content of a menu growing out of its button.</summary>
    public static readonly Spec Morph = new(0.8, 0.3);
    /// <summary>Closing: contentMorph damping 0.9.</summary>
    public static readonly Spec MorphShrink = new(0.9, 0.3);
    public const double MorphStepDelayS = 0.03;
    public static readonly Spec MorphSettle = new(0.8, 0.5);
    public static readonly Spec MorphEject = new(0.75, 0.5);
    public static readonly Spec MorphAbsorb = new(0.8, 0.7);
    /// <summary>Content fading / un-blurring in.</summary>
    public static readonly Spec BlurIn = new(1.0, 0.3);
    /// <summary>Content fading / blurring out.</summary>
    public static readonly Spec BlurOut = new(0.8, 0.45);

    // ---- button -> menu, MEASURED live in iOS 26 (a probe inside SpringBoard on the user's Windows iOS, 2026-11-15: four
    //      opens and four closes of the home-screen Edit menu, per-frame layer values and the presentation modifiers UIKit
    //      drives the render server with; C:\ios26pm\logs\glass-live-values.md). User: 「選單動畫的字體形狀變形模糊等等我都要和
    //      apple一樣」, then 「先把這次的菜單用在啟動器」. Two glass shapes (the trigger and the menu) merged in one SDF. ----------
    /// <summary>Main progress of an opening menu: the menu's scale, height and centre x, the trigger's scale and centre y,
    /// the content cross-fade and every glass material field (all linear in it, through its 2.8 % overshoot).</summary>
    public static readonly Spec MenuOpen = new(0.75, 0.334);
    /// <summary>Main progress of a closing menu (dips 1.5 % below 0).</summary>
    public static readonly Spec MenuClose = new(0.80, 0.495);
    /// <summary>The menu's centre y has its own, bouncier spring when opening: it drops below its straight path (up to
    /// ~30 % of the trigger-to-menu distance ahead of the scale) and settles back.</summary>
    public static readonly Spec MenuOpenY = new(0.53, 0.27);
    /// <summary>... and a slower one when closing, starting 42 ms late (the menu hangs low first).</summary>
    public static readonly Spec MenuCloseY = new(0.845, 0.395);
    public const double MenuCloseYDelayS = 0.042;
    /// <summary>The menu's corner (in its unscaled space) opening: from 0.636 x its width to its own radius, 61 ms late; it
    /// is never more than half the height, so the shape stays a capsule while it grows. Closing it goes back to half the
    /// width on the main progress (the shape ends as a disc).</summary>
    public static readonly Spec MenuOpenCorner = new(0.75, 0.36);
    public const double MenuOpenCornerDelayS = 0.061, MenuOpenCornerStart = 159.1 / 250.0;
    /// <summary>The trigger's width shrinking to a disc of its own height (critically damped, 14 ms late); closing, it
    /// grows back on the main progress.</summary>
    public static readonly Spec MenuOpenTriggerW = new(1.0, 0.19);
    public const double MenuOpenTriggerWDelayS = 0.014;
    /// <summary>The trigger shape's centre: x when opening (19 ms early), x and y when closing.</summary>
    public static readonly Spec MenuOpenTriggerX = new(0.75, 0.372);
    public const double MenuOpenTriggerXDelayS = -0.019;
    public static readonly Spec MenuCloseTriggerX = new(0.82, 0.45);
    public static readonly Spec MenuCloseTriggerY = new(0.745, 0.39);
    public const double MenuCloseTriggerXDelayS = 0.002, MenuCloseTriggerYDelayS = 0.004;
    /// <summary>Sizes (bounds) follow the transforms about one frame later.</summary>
    public const double MenuBoundsLagS = 0.012;
    /// <summary>The two shapes' merge radius (iOS CASDFLayer gaussianRadius): up to 20 pt as they start to move, held, then
    /// down on a critically damped spring.</summary>
    public const double MenuSmoothPt = 20, MenuSmoothRiseDelayS = -0.01, MenuSmoothHoldOpenS = 0.148, MenuSmoothHoldCloseS = 0.072;
    public static readonly Spec MenuSmoothRise = new(1.0, 0.08);
    public static readonly Spec MenuSmoothFall = new(1.0, 0.42);
    /// <summary>The menu shape starts / ends as a disc this wide at the trigger centre.</summary>
    public const double MenuDiscPt = 14;
    /// <summary>The trigger shape ends as a disc of its own height scaled to this, inside the menu.</summary>
    public const double MenuTriggerDotScale = 0.25;
    /// <summary>Where that dot ends (opening) and is picked up again (closing), measured on the 66 x 28 Edit capsule: right
    /// of the trigger centre by a third of the trigger's width; 20 pt inside the menu's near edge / on that edge.</summary>
    public const double MenuDotRightOfCentre = 22.0 / 66.0, MenuDotInsidePt = 20, MenuDotPickupPt = -0.4;
    /// <summary>Content blur at its hidden end, in the content's own (unscaled) space.</summary>
    public const double MenuContentBlur = 4;

    // ---- switch (DesignLibrary.Switch) --------------------------------------------------------------------------------
    /// <summary>Knob travel: DesignLibrary.Switch spring(response 0.3, dampingFraction 1) — the branch the user's iOS
    /// recordings match (flip tempo 0.30 s, critically damped); its other branch (0.47) is not the tap flip.</summary>
    public static readonly Spec SwitchTravel = new(1.0, 0.3);
    public static readonly Spec SwitchTravelDrag = new(1.0, 0.3);
    public const double SwitchKnobPeak = 1.55, SwitchKnobUpS = 0.27, SwitchKnobDownS = 0.4;
    public static readonly Spec SwitchKnobUp = new(1.0, 0.5);

    /// <summary>The knob's scale t s after a flip that started at <paramref name="from"/>: SpringKeyframe to 1.55 for
    /// 0.27 s (Spring(duration 0.5, bounce 0)), then LinearKeyframe back to 1.0 over 0.4 s.</summary>
    public static double SwitchKnobScale(double from, double t)
    {
        if (t <= 0) return from;
        double up = from + (SwitchKnobPeak - from) * Step(SwitchKnobUp, Math.Min(t, SwitchKnobUpS));
        if (t <= SwitchKnobUpS) return up;
        double u = (t - SwitchKnobUpS) / SwitchKnobDownS;
        return u >= 1 ? 1 : up + (1 - up) * u;
    }

    // ---- scroll view (UIKit API defaults) -----------------------------------------------------------------------------
    public const double DecelerationNormal = 0.998, DecelerationFast = 0.99, RubberBand = 0.55;
    /// <summary>Time constant (s) of a glide with this deceleration rate per ms.</summary>
    public static double DecelerationTau(double ratePerMs) => 1.0 / (1000.0 * -Math.Log(ratePerMs));

    // ---- curves ---------------------------------------------------------------------------------------------------------
    /// <summary>Step response of the spring released from rest at 0 toward 1, t s later (overshoots when ratio &lt; 1).</summary>
    public static double Step(Spec s, double t)
    {
        if (t <= 0) return 0;
        double w = s.Omega, z = Math.Min(1, s.Damping);
        if (z >= 0.9999) return 1 - (1 + w * t) * Math.Exp(-w * t);
        double wd = w * Math.Sqrt(1 - z * z);
        return 1 - Math.Exp(-z * w * t) * (Math.Cos(wd * t) + z * w / wd * Math.Sin(wd * t));
    }

    /// <summary>A 0..1 transition on this spring t s in: the step response clamped to 0..1, exactly 1 once settled.</summary>
    public static double Progress(Spec s, double t)
    {
        if (t <= 0) return 0;
        double p = Step(s, t);
        if (t > s.Response && Math.Abs(1 - p) < 1e-3) return 1;
        return Math.Clamp(p, 0, 1);
    }

    /// <summary>Content of a closing menu scales up to this while it blurs out (iOS blur-out scale 1.2 .. 1.65).</summary>
    public const double BlurOutScale = 1.2;

    /// <summary>Seconds until the step response is within <paramref name="eps"/> of 1 — for good, or (clamped fades)
    /// the first time it gets there, since a clamped fade cannot show the overshoot.</summary>
    public static double SettleTime(Spec s, double eps = 0.002, bool clamped = false)
    {
        double last = 0;
        for (double t = 0.002; t < 5; t += 0.002)
        {
            double off = Math.Abs(1 - Step(s, t));
            if (clamped && 1 - Step(s, t) <= eps) return t;
            if (off >= eps) last = t;
        }
        return last + 0.002;
    }

    /// <summary>A transition / keyframe animation on this spring: its duration and its easing.</summary>
    public static TimeSpan Duration(Spec s, bool clamped = false) => TimeSpan.FromSeconds(SettleTime(s, clamped ? 0.004 : 0.002, clamped));

    public static Easing Easing(Spec s, bool clamped = false) => new SpringEasing(s, clamped);

    /// <summary>The spring's step response stretched over <see cref="Duration"/> (Avalonia animations and transitions
    /// run on a fixed duration + easing). Clamped = an opacity / colour fade that must stay between its two ends.</summary>
    public sealed class SpringEasing : Easing
    {
        private readonly Spec _spec;
        private readonly bool _clamped;
        private readonly double _span;

        public SpringEasing(Spec spec, bool clamped)
        {
            _spec = spec;
            _clamped = clamped;
            _span = SettleTime(spec, clamped ? 0.004 : 0.002, clamped);
        }

        public override double Ease(double progress)
        {
            if (progress <= 0) return 0;
            if (progress >= 1) return 1;
            double p = Step(_spec, progress * _span);
            return _clamped ? Math.Clamp(p, 0, 1) : p;
        }
    }
}
