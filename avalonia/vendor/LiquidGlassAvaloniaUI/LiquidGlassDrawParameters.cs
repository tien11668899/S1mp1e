using Avalonia;
using Avalonia.Media;

namespace LiquidGlassAvaloniaUI
{
    internal enum LiquidGlassDrawPass
    {
        Lens,
        InteractiveHighlight,
        Highlight
    }

    internal struct LiquidGlassDrawParameters
    {
        public CornerRadius CornerRadius { get; set; }
        /// <summary>Superellipse exponent of the corners (2 = circular; ~2.8 = iOS continuous corner). See <see cref="LiquidGlassShapes"/>.</summary>
        public double CornerExponent { get; set; }

        public double BackdropZoom { get; set; }
        public Vector BackdropOffset { get; set; }

        public double RefractionHeight { get; set; }
        public double RefractionAmount { get; set; }
        public bool DepthEffect { get; set; }
        public bool ChromaticAberration { get; set; }

        public bool SnellRefraction { get; set; }
        public double SnellThickness { get; set; }
        public double SnellIor { get; set; }
        public double SnellOffset { get; set; }
        public double SnellDispersion { get; set; }

        public double BlurRadius { get; set; }
        public double Vibrancy { get; set; }
        public double Brightness { get; set; }
        public double Contrast { get; set; }
        public double ExposureEv { get; set; }
        public double GammaPower { get; set; }
        public double BackdropOpacity { get; set; }

        public Color TintColor { get; set; }
        public Color SurfaceColor { get; set; }

        public bool ProgressiveBlurEnabled { get; set; }
        public double ProgressiveBlurStart { get; set; }
        public double ProgressiveBlurEnd { get; set; }
        public Color ProgressiveTintColor { get; set; }
        public double ProgressiveTintIntensity { get; set; }

        public bool HighlightEnabled { get; set; }
        public double HighlightWidth { get; set; }
        public double HighlightBlurRadius { get; set; }
        public double HighlightOpacity { get; set; }
        public double HighlightAngleDegrees { get; set; }
        public double HighlightFalloff { get; set; }
        public double HighlightBackRim { get; set; }   // set from HighlightBackRim (default 1.0 = symmetric rim); <1 = directional (dim far edge)

        public double InteractiveProgress { get; set; }
        public Point InteractivePosition { get; set; }

        public bool ShadowEnabled { get; set; }
        public double ShadowRadius { get; set; }
        public Vector ShadowOffset { get; set; }
        public Color ShadowColor { get; set; }
        public double ShadowOpacity { get; set; }

        public bool InnerShadowEnabled { get; set; }
        public double InnerShadowRadius { get; set; }
        public Vector InnerShadowOffset { get; set; }
        public Color InnerShadowColor { get; set; }
        public double InnerShadowOpacity { get; set; }

        // S1mp1e: two merged rounded boxes (button + menu) instead of the control's own outline (see LiquidGlassSurface).
        public bool MorphEnabled { get; set; }
        public Rect MorphRectA { get; set; }
        public double MorphRadiusA { get; set; }
        public Rect MorphRectB { get; set; }
        public double MorphRadiusB { get; set; }
        public double MorphSmoothing { get; set; }
    }
}
