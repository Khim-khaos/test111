package com.climatesync.atmosphere;

/**
 * Unified wind vector in SI units (metres per second).
 * <p>
 * {@code x} and {@code z} are the horizontal components (world X / Z), {@code vertical} is the
 * upward component and {@code gustSpeed} is the gust magnitude (horizontal, m/s).
 * A {@code WindState} is never a sum of two independent base winds: it is produced from exactly
 * one base provider and the local ClimateSync profile.
 */
public record WindState(double x, double z, double vertical, double gustSpeed) {
    public static final WindState CALM = new WindState(0.0, 0.0, 0.0, 0.0);

    public WindState {
        x = finiteOrZero(x);
        z = finiteOrZero(z);
        vertical = finiteOrZero(vertical);
        gustSpeed = Math.max(0.0, finiteOrZero(gustSpeed));
    }

    private static double finiteOrZero(double value) {
        return Double.isFinite(value) ? value : 0.0;
    }

    /** Horizontal speed in m/s. */
    public double speed() {
        return Math.hypot(x, z);
    }

    /** Direction the wind blows towards, in radians (atan2(z, x)). */
    public double directionRadians() {
        return Math.atan2(z, x);
    }

    /** Compass bearing the wind comes from, in degrees [0, 360). */
    public double bearingDegrees() {
        double degrees = Math.toDegrees(Math.atan2(-x, z));
        if (degrees < 0.0) {
            degrees += 360.0;
        }
        return degrees % 360.0;
    }

    public boolean isCalm() {
        return speed() < 1.0e-6 && Math.abs(vertical) < 1.0e-6;
    }

    /** Scales the horizontal and gust components by {@code factor}, keeping the vertical one. */
    public WindState scaledHorizontal(double factor) {
        return new WindState(x * factor, z * factor, vertical, gustSpeed * factor);
    }

    /** Builds a horizontal wind state from speed (m/s) and angle the wind blows towards (radians). */
    public static WindState fromSpeedAngle(double speedMps, double angleRadians, double vertical, double gustSpeed) {
        double speed = Double.isFinite(speedMps) ? Math.max(0.0, speedMps) : 0.0;
        double angle = Double.isFinite(angleRadians) ? angleRadians : 0.0;
        return new WindState(Math.cos(angle) * speed, Math.sin(angle) * speed, vertical, gustSpeed);
    }
}
