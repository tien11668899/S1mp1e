using System;

namespace LiquidGlassAvaloniaUI
{
    /// <summary>
    /// iOS 26's flex interaction (_UIFlexInteraction press lift / drag stretch), the same numbers as the launcher's
    /// S1mp1e.Controls.Ios and the game's animation/Ios.java (this library cannot see either). Small variant 44 pt:
    /// liftScalePoints 16, movementScalePts 10, scale spring 0.375 / 0.4, tracking 0.625 / 0.262; large 160 pt: 4, 5,
    /// 0.6 / 0.36, tracking 0.625 / 0.314; movement scale 0.9 .. 1.1. Springs are (damping ratio, response).
    /// </summary>
    internal static class IosFlex
    {
        internal readonly struct Variant
        {
            public Variant(double dimensionPt, double liftPt, double movementPt, double scaleDamping, double scaleResponse,
                           double trackingDamping, double trackingResponse)
            {
                DimensionPt = dimensionPt;
                LiftPt = liftPt;
                MovementPt = movementPt;
                ScaleDamping = scaleDamping;
                ScaleResponse = scaleResponse;
                TrackingDamping = trackingDamping;
                TrackingResponse = trackingResponse;
            }

            public double DimensionPt { get; }
            public double LiftPt { get; }
            public double MovementPt { get; }
            public double ScaleDamping { get; }
            public double ScaleResponse { get; }
            public double TrackingDamping { get; }
            public double TrackingResponse { get; }
            public double LiftScale => 1 + LiftPt / DimensionPt;
        }

        public const double MaxScale = 1.1;

        private static readonly Variant Small = new Variant(44, 16, 10, 0.375, 0.4, 0.625, 0.262);
        private static readonly Variant Large = new Variant(160, 4, 5, 0.6, 0.36, 0.625, 0.314);

        /// <summary>The variant for an element this big (DIP ≈ pt), interpolated between small and large.</summary>
        public static Variant For(double sizePt)
        {
            double t = Math.Max(0, Math.Min(1, (sizePt - Small.DimensionPt) / (Large.DimensionPt - Small.DimensionPt)));
            double L(double a, double b) => a + (b - a) * t;
            return new Variant(L(Small.DimensionPt, Large.DimensionPt), L(Small.LiftPt, Large.LiftPt), L(Small.MovementPt, Large.MovementPt),
                L(Small.ScaleDamping, Large.ScaleDamping), L(Small.ScaleResponse, Large.ScaleResponse),
                0.625, L(Small.TrackingResponse, Large.TrackingResponse));
        }

        /// <summary>Stiffness of a (damping ratio, response) spring with mass 1.</summary>
        public static double Stiffness(double response)
        {
            double w = 2 * Math.PI / Math.Max(1e-3, response);
            return w * w;
        }
    }
}
