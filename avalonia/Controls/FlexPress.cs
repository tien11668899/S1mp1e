using System;
using System.Linq;
using System.Runtime.CompilerServices;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Interactivity;
using Avalonia.Media;

namespace S1mp1e.Controls;

/// <summary>
/// iOS 26's flex interaction (_UIFlexInteraction) for the launcher's buttons (classes mini / accent / danger / play /
/// chev): while the pointer is held the button LIFTS — grows by its variant's liftScalePoints at the associated
/// dimension (small 44 pt: +16, large 160 pt: +4, interpolated by the button's larger side) on the tracking spring —
/// and on release settles on the variant's scale spring (small 0.375 / 0.4 undershoots like jelly, large 0.6 / 0.36).
/// Replaces the old 0.96 press shrink (user 2026-11-09: every interaction on iOS's own parameters).
/// </summary>
internal static class FlexPress
{
    private static readonly string[] Classes = { "mini", "accent", "danger", "play", "chev" };

    private sealed class State
    {
        public readonly GlassMotion.Spring Spring = new(Ios.FlexSmall.Tracking, 0);
        public readonly GlassMotion.Clock Clock = new();
        public Ios.Flex Flex = Ios.FlexSmall;
        public bool Held, Running;
    }

    private static readonly ConditionalWeakTable<Button, State> States = new();
    private static bool _installed;

    public static void Install()
    {
        if (_installed) return;
        _installed = true;
        InputElement.PointerPressedEvent.AddClassHandler<Button>((b, e) => Pressed(b, e),
            RoutingStrategies.Tunnel | RoutingStrategies.Bubble, handledEventsToo: true);
        InputElement.PointerReleasedEvent.AddClassHandler<Button>((b, _) => Released(b),
            RoutingStrategies.Tunnel | RoutingStrategies.Bubble, handledEventsToo: true);
        InputElement.PointerCaptureLostEvent.AddClassHandler<Button>((b, _) => Released(b),
            RoutingStrategies.Direct | RoutingStrategies.Bubble, handledEventsToo: true);
    }

    private static readonly ConditionalWeakTable<Button, object> Excluded = new();

    /// <summary>Never lift this control again and drop any lift in flight (a menu anchor: the menu's own measured
    /// choreography clones it at rest).</summary>
    public static void Exclude(Control c)
    {
        if (c is not Button b) return;
        Excluded.AddOrUpdate(b, Excluded);
        if (States.TryGetValue(b, out var st))
        {
            st.Held = false;
            st.Spring.Snap(0);
        }
        b.RenderTransform = null;
    }

    private static bool Applies(Button b) =>
        b.IsEnabled && !Excluded.TryGetValue(b, out _) && Classes.Any(c => b.Classes.Contains(c));

    private static void Pressed(Button b, PointerPressedEventArgs e)
    {
        if (!Applies(b) || !e.GetCurrentPoint(b).Properties.IsLeftButtonPressed) return;
        var st = States.GetOrCreateValue(b);
        if (st.Held) return;   // tunnel + bubble deliver the same press twice
        st.Flex = Ios.FlexFor(Math.Max(b.Bounds.Width, b.Bounds.Height));
        st.Held = true;
        st.Spring.Use(st.Flex.Tracking).Retarget(1);
        Run(b, st);
    }

    private static void Released(Button b)
    {
        if (!States.TryGetValue(b, out var st) || !st.Held) return;
        st.Held = false;
        st.Spring.Use(st.Flex.Scale).Retarget(0);
        Run(b, st);
    }

    private static void Run(Button b, State st)
    {
        if (st.Running) return;
        var top = TopLevel.GetTopLevel(b);
        if (top is null) return;
        st.Running = true;
        st.Clock.Reset();

        void Frame(TimeSpan _)
        {
            double dt = st.Clock.Tick();
            st.Spring.Update(dt);
            if (!st.Held && st.Spring.Settle(0.0005))
            {
                b.RenderTransform = null;
                st.Running = false;
                return;
            }
            // unclamped below 0, so the release spring's undershoot shows
            double s = 1 + (st.Flex.LiftScale - 1) * Math.Max(-0.5, st.Spring.X);
            b.RenderTransform = new ScaleTransform(s, s);
            top.RequestAnimationFrame(Frame);
        }

        top.RequestAnimationFrame(Frame);
    }
}

/// <summary>UIKit's default spring (damping 1, response 0.5) as a clamped easing, for XAML transitions: hover tints,
/// shadows, glyph fades. Pair with Duration 0:0:0.612 (its settle time within one alpha step).</summary>
public sealed class IosDefaultEasing : Avalonia.Animation.Easings.Easing
{
    private static readonly Ios.SpringEasing E = new(Ios.Default, true);
    public override double Ease(double progress) => E.Ease(progress);
}
