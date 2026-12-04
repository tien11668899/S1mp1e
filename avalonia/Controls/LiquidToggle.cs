using System;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Controls.Primitives;
using Avalonia.Input;
using Avalonia.Layout;
using Avalonia.Media;
using Avalonia.Styling;
using LiquidGlassAvaloniaUI;

namespace S1mp1e.Controls;

/// <summary>
/// iOS-26 liquid-glass switch, the launcher twin of the in-game one. At rest the knob is a solid white pill;
/// on toggle it slides across while turning into a REAL refracting liquid-glass lens — a <see cref="LiquidGlassSurface"/>
/// that refracts and slightly magnifies the track (green/grey) behind it, with a rim highlight and a soft shadow —
/// then settles back into the white pill at the other end. Geometry matched to the user's iOS 26 recordings (button
/// 深/淺, 快速/慢速): the track is a wide capsule (~2.27:1), the rest knob a 1.47:1 lozenge. Motion = iOS 26's own
/// DesignLibrary.Switch numbers (2026-11-09): knob scale keyframes 1.0 → 1.55 (0.27 s spring) → 1.0 (0.4 s linear),
/// travel spring 0.3 s critically damped, lens lift 0.625 / 0.27 and unlift 0.7 / 0.5, track colour 0.25 s.
///
/// Derives from ToggleButton so IsChecked + click-to-toggle + IsCheckedChanged keep working. The visual tree is
/// built in code (OnApplyTemplate) into the template's PART_Root; the motion runs on GlassMotion springs stepped
/// in the animation-frame callback (never in Render — Avalonia forbids invalidation during the render pass).
/// </summary>
public class LiquidToggle : ToggleButton
{
    // geometry (device-independent px), matched to the reference
    private const double RootW = 74, RootH = 48;
    private const double TW = 50, TH = 22;                    // track 50×22 (2.27:1)
    private const double TX0 = (RootW - TW) / 2;             // 12
    private const double CY = RootH / 2;                    // 24
    private const double KW = 29, KH = 19;                   // rest knob (pill) 29×19 (1.53:1, 0.86×TH tall)
    private const double Inset = 2;
    private const double OffCX = TX0 + Inset + KW / 2;       // 27.5
    private const double OnCX = TX0 + TW - Inset - KW / 2;   // 46.5
    // iOS 26 DesignLibrary.Switch (user 2026-11-09: 「參數要一樣」): every flip runs the knob's keyframe track — spring
    // to 1.55x for 0.27 s (Spring(duration 0.5, bounce 0)), then linear back to 1.0x over 0.4 s (Ios.SwitchKnobScale), the
    // same in both axes (29x19 -> 45x29.5, which is what the recordings measured as the fast-flick peak). The knob turns
    // to clear glass on the lens lift spring (0.625 / 0.27) and frosts back to the white pill on the unlift spring
    // (0.7 / 0.5) once the keyframes head down. Travel: response 0.47, damping 1. Track colour: the 0.25 s quick spring.
    // Finger down (before ToggleButton flips on release): the white knob swells 1.12x on the flex tracking spring.
    private const double PressGrow = 1.12;

    private static readonly Color OnColor = Color.FromRgb(0x34, 0xC7, 0x59);

    private Panel? _root;
    private Border? _track;
    private LiquidGlassSurface? _lens;
    private Border? _rim;
    private Border? _pill;
    private Color _offColor = Color.FromRgb(0x55, 0x55, 0x5A);

    private readonly GlassMotion.Clock _clock = new();
    private readonly GlassMotion.Spring _travel = new(Ios.SwitchTravel, 0);           // 0 = OFF pos, 1 = ON pos
    private readonly GlassMotion.Spring _lift = new(Ios.LensLift, 0);                 // 0 = white pill, 1 = glass lens
    private readonly GlassMotion.Spring _press = new(Ios.FlexSmall.Tracking, 0);      // 0 = rest, 1 = held swell
    private readonly GlassMotion.Spring _fill = new(Ios.Quick, 0);                    // track colour 0 = off .. 1 = on

    private bool _lifted, _held, _frameRequested;
    private long _kfStart;                 // knob keyframe clock (Stopwatch ticks; 0 = idle)
    private double _kfFrom = 1;            // knob scale when the current keyframe run started

    public LiquidToggle() => ClipToBounds = false;

    private bool Dark => ActualThemeVariant == ThemeVariant.Dark;

    protected override void OnApplyTemplate(TemplateAppliedEventArgs e)
    {
        base.OnApplyTemplate(e);
        _root = e.NameScope.Find<Panel>("PART_Root");
        if (_root is null) return;
        _root.Children.Clear();

        _track = new Border
        {
            Width = TW, Height = TH, CornerRadius = new CornerRadius(TH / 2),
            HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center,
        };
        _root.Children.Add(_track);

        var lensHost = new Canvas { ClipToBounds = false, IsHitTestVisible = false };
        _lens = new LiquidGlassSurface { IsHitTestVisible = false, IsVisible = false };
        LiquidGlassBackdrop.SetIsExcludedFromCapture(_lens, true);   // the lens must not refract itself
        lensHost.Children.Add(_lens);
        _root.Children.Add(lensHost);

        var pillHost = new Canvas { ClipToBounds = false, IsHitTestVisible = false };
        LiquidGlassBackdrop.SetIsExcludedFromCapture(pillHost, true);
        _rim = new Border { IsHitTestVisible = false, Background = null, BorderThickness = new Thickness(1), IsVisible = false };
        _pill = new Border { IsHitTestVisible = false, Background = Brushes.White };
        pillHost.Children.Add(_rim);
        pillHost.Children.Add(_pill);
        _root.Children.Add(pillHost);

        _travel.Snap(IsChecked == true ? 1 : 0);
        _fill.Snap(IsChecked == true ? 1 : 0);
        ApplyTheme();
        ActualThemeVariantChanged += (_, _) => ApplyTheme();
        Kick();
    }

    protected override void OnPropertyChanged(AvaloniaPropertyChangedEventArgs change)
    {
        base.OnPropertyChanged(change);
        if (change.Property == IsCheckedProperty && _root is not null)
        {
            _travel.Use(Ios.SwitchTravel).Retarget(IsChecked == true ? 1 : 0);
            _lifted = true;
            _lift.Use(Ios.LensLift).Retarget(1);
            StartKeyframes();
            Kick();
        }
    }

    protected override void OnPointerPressed(PointerPressedEventArgs e)
    {
        base.OnPointerPressed(e);
        if (_root is null || !e.GetCurrentPoint(this).Properties.IsLeftButtonPressed) return;
        _held = true;                // the white knob swells (flex tracking spring); the flip comes on release
        Kick();
    }

    protected override void OnPointerReleased(PointerReleasedEventArgs e)
    {
        base.OnPointerReleased(e);   // ToggleButton flips IsChecked here if released over the switch
        _held = false;
        Kick();
    }

    protected override void OnPointerCaptureLost(PointerCaptureLostEventArgs e)
    {
        base.OnPointerCaptureLost(e);
        _held = false;
        Kick();
    }

    /// <summary>Glass optics, rim, pill styling and the OFF track colour per theme. The lens has no body colour of its
    /// own: a clear interior, refraction in a band along the rim, a little magnification, a rim highlight, a shadow.</summary>
    private void ApplyTheme()
    {
        bool dark = Dark;
        _offColor = dark ? Color.FromRgb(0x55, 0x55, 0x5A) : Color.FromRgb(0xE4, 0xE4, 0xE6);
        if (_track is not null) _track.Background = new SolidColorBrush(Lerp(_offColor, OnColor, GlassMotion.Clamp01(_travel.X)));

        if (_lens is not null)
        {
            // Faithful circle-map lens (reference build-toggle.ts knob: refractionHeight 5, amount -10, blur 8*(1-p),
            // chromaticAberration true, saturation 1.0). The interior stays 1× — no BackdropZoom, no Snell approximation.
            // Optics are RAMPED by press amount L in PlaceKnob; these are the full-press base values.
            _lens.SnellRefraction = false;
            _lens.BackdropZoom = 1.0;
            _lens.RefractionHeight = 5;
            _lens.RefractionAmount = 10;        // positive magnitude; DrawOperation negates it for the shader
            _lens.DepthEffect = true;
            _lens.ChromaticAberration = true;   // reference knob lens has dispersion on
            _lens.BlurRadius = 0;               // ramped 8*(1-L) in PlaceKnob (frosted at rest → clear at full press)
            _lens.Vibrancy = 1.0;
            _lens.Brightness = 0;
            _lens.TintColor = Color.FromArgb(0, 0, 0, 0);
            _lens.SurfaceColor = Color.FromArgb(0x00, 0xFF, 0xFF, 0xFF);   // reference surfaceColor [0,0,0,0]; the white pill is the only surface
            _lens.HighlightEnabled = true;
            _lens.HighlightOpacity = dark ? 0.38 : 0.34;    // Ambient rim effective peak (layer 1.0 × paintAlpha 0.38); Plus blend over-brightens
            _lens.HighlightWidth = 0.5;                      // renders as a 2px stroke regardless (ceil(w)*2)
            _lens.HighlightBlurRadius = 0.25;
            _lens.HighlightAngle = 45;                       // reference angle = π/4
            _lens.HighlightFalloff = 1.0;
            // Reference knob shadow is very subtle: radius 4 → sigma ≈1.3 (vendored radius==sigma), alpha 0.05.
            _lens.ShadowEnabled = true;
            _lens.ShadowRadius = 1.5;
            _lens.ShadowOffset = new Vector(0, 0.7);
            _lens.ShadowColor = dark ? Color.FromArgb(0x1A, 0, 0, 0) : Color.FromArgb(0x14, 0, 0, 0);
            _lens.ShadowOpacity = 1;
            // Reference knob inner shadow: radius 4 (== sigma, 1:1), offset (0,4), alpha 0.30 (renders ~0.15 after the
            // shader's ×0.5 coverage). Opacity is ramped by press amount L in PlaceKnob.
            _lens.InnerShadowEnabled = true;
            _lens.InnerShadowRadius = 4;
            _lens.InnerShadowOffset = new Vector(0, 4);
            _lens.InnerShadowColor = Color.FromArgb(0x4D, 0, 0, 0);
            _lens.InnerShadowOpacity = 1;
        }
        if (_rim is not null)
            _rim.BorderBrush = new LinearGradientBrush
            {
                StartPoint = new RelativePoint(0, 0, RelativeUnit.Relative),
                EndPoint = new RelativePoint(0, 1, RelativeUnit.Relative),
                GradientStops = dark
                    ? new GradientStops { new GradientStop(Color.FromArgb(0x80, 0xFF, 0xFF, 0xFF), 0),   // bright top
                                          new GradientStop(Color.FromArgb(0x18, 0xFF, 0xFF, 0xFF), 1) }
                    : new GradientStops { new GradientStop(Color.FromArgb(0xF0, 0xFF, 0xFF, 0xFF), 0),
                                          new GradientStop(Color.FromArgb(0x2A, 0x00, 0x00, 0x00), 1) },
            };
        if (_pill is not null)
        {
            _pill.BoxShadow = BoxShadows.Parse(dark ? "0 1 4 0 #40000000" : "0 1 4 0 #2E000000");
            _pill.BorderBrush = dark ? null : new SolidColorBrush(Color.FromArgb(0x12, 0, 0, 0));
            _pill.BorderThickness = new Thickness(dark ? 0 : 0.75);
        }
    }

    internal void Kick() => ScheduleFrame();

    private void ScheduleFrame()
    {
        if (_frameRequested) return;
        var top = TopLevel.GetTopLevel(this);
        if (top is null) return;
        _frameRequested = true;
        top.RequestAnimationFrame(_ => { _frameRequested = false; Tick(); });
    }

    protected override void OnAttachedToVisualTree(VisualTreeAttachmentEventArgs e)
    {
        base.OnAttachedToVisualTree(e);
        Kick();
    }

    /// <summary>The knob's keyframed scale right now (1 when idle).</summary>
    private double KnobScale()
    {
        if (_kfStart == 0) return 1;
        double t = (System.Diagnostics.Stopwatch.GetTimestamp() - _kfStart) / (double)System.Diagnostics.Stopwatch.Frequency;
        if (t >= Ios.SwitchKnobUpS + Ios.SwitchKnobDownS) { _kfStart = 0; return 1; }
        return Ios.SwitchKnobScale(_kfFrom, t);
    }

    /// <summary>A flip: the keyframe track starts from wherever the knob's scale is now.</summary>
    private void StartKeyframes()
    {
        _kfFrom = KnobScale();
        _kfStart = System.Diagnostics.Stopwatch.GetTimestamp();
    }

    private void Tick()
    {
        if (_root is null || _track is null) return;
        double dt = _clock.Tick();
        _travel.Update(dt);
        _travel.Settle(0.0002);
        double cx = OffCX + (OnCX - OffCX) * _travel.X;

        // the lens frosts back into the white pill once the keyframes head down (not while the finger is down)
        double kt = _kfStart == 0 ? double.MaxValue
            : (System.Diagnostics.Stopwatch.GetTimestamp() - _kfStart) / (double)System.Diagnostics.Stopwatch.Frequency;
        if (_lifted && !_held && kt >= Ios.SwitchKnobUpS) { _lifted = false; _lift.Use(Ios.LensUnlift).Retarget(0); }
        _lift.Update(dt);
        _lift.Settle(0.002);
        double L = GlassMotion.Clamp01(_lift.X);
        // finger down: flex tracking spring toward the swell; let go: the flex release spring (a little jelly)
        _press.Use(_held ? Ios.FlexSmall.Tracking : Ios.FlexSmall.Scale).Retarget(_held ? 1 : 0).Update(dt);
        _press.Settle(0.002);
        _fill.Retarget(_travel.Target).Update(dt);
        _fill.Settle(0.001);
        double ks = KnobScale();

        PlaceKnob(cx, L, ks * (1 + (PressGrow - 1) * Math.Max(-0.5, _press.X) * (1 - L)));
        double on = GlassMotion.Clamp01(_fill.X);
        _track.Background = new SolidColorBrush(Lerp(_offColor, OnColor, on));
        if (_pill is not null)   // the solid pill picks up a pale-green cast toward the ON end
            _pill.Background = new SolidColorBrush(Lerp(Color.FromRgb(0xFF, 0xFF, 0xFF), Color.FromRgb(0xEA, 0xF7, 0xEF), on));

        bool moving = _held || _lifted || _lift.X != 0 || _kfStart != 0 || Math.Abs(_travel.X - _travel.Target) > 1e-3
                      || Math.Abs(_travel.V) > 1e-3 || _press.X != 0 || Math.Abs(_fill.X - _fill.Target) > 1e-3;
        if (moving) ScheduleFrame();
        else _clock.Reset();
    }

    /// <param name="scale">the knob's size relative to the rest pill (keyframes x press swell)</param>
    private void PlaceKnob(double cx, double L, double scale)
    {
        double w = KW * scale;
        double h = KH * scale;
        double cr = h / 2 * (1 - 0.10 * L);           // slightly rectangular while lifted, capsule at rest
        double left = cx - w / 2, top = CY - h / 2;

        bool showLens = L > 0.004;
        _lens!.IsVisible = showLens;
        _rim!.IsVisible = showLens;
        if (showLens)
        {
            // Ramp the optics by press amount L (faithful to methods-render-glass-element-pass-toggle.ts H*p / A*p /
            // blur 8*(1-p)): frosted + no refraction at the pill, clear glass lens at full press.
            _lens.RefractionHeight = 5 * L;
            _lens.RefractionAmount = 10 * L;
            _lens.BlurRadius = 8 * (1 - L);
            _lens.InnerShadowOpacity = L;
            _lens.Width = w; _lens.Height = h; _lens.CornerRadius = new CornerRadius(cr); _lens.Opacity = L;
            Canvas.SetLeft(_lens, left); Canvas.SetTop(_lens, top);
            _rim.Width = w; _rim.Height = h; _rim.CornerRadius = new CornerRadius(cr); _rim.Opacity = L;
            Canvas.SetLeft(_rim, left); Canvas.SetTop(_rim, top);
        }

        double whiteA = (1 - L) * (1 - L);    // squared so pill+lens never sit at a flat 50/50
        _pill!.IsVisible = whiteA > 0.004;
        _pill.Width = w; _pill.Height = h; _pill.CornerRadius = new CornerRadius(cr); _pill.Opacity = whiteA;
        Canvas.SetLeft(_pill, left); Canvas.SetTop(_pill, top);
    }

    private static Color Lerp(Color a, Color b, double t)
    {
        byte L(byte x, byte y) => (byte)Math.Round(x + (y - x) * t);
        return Color.FromArgb(0xFF, L(a.R, b.R), L(a.G, b.G), L(a.B, b.B));
    }
}
