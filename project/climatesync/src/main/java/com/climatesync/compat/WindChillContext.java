package com.climatesync.compat;

/**
 * Scoped context that suppresses Create: Atmospherics' wind chill inside Cold Sweat's
 * {@code aeronauticswinds:climate} modifier in {@code earthplatform:cubic}.
 * <p>
 * {@code ClimateTempModifier.climate(LivingEntity)} samples the wind with
 * {@code WindsSim$Simulation.sampleWind(level, x, y, z)} and subtracts
 * {@code min(10.0, sqrt(wind.x^2 + wind.z^2) * 0.22) * 0.04} from the Cold Sweat temperature
 * whenever the running total drops below {@code 0.4} MC (10 C). Create: Atmospherics' own air
 * temperature ({@code WindsSim$Simulation.temperatureC}, shown by the thermometer) contains no
 * such term, so the two systems disagree below 10 C.
 * <p>
 * The context is a {@link ThreadLocal} with save/restore semantics:
 * <ul>
 *   <li>it is only active between {@link #push()} and {@link #restore(Boolean)};</li>
 *   <li>nested pushes keep the outer state and restore it on exit;</li>
 *   <li>callers must restore in a {@code finally} block so exceptions cannot leak state;</li>
 *   <li>{@link #isActive()} is {@code false} outside an active context, so every other
 *       {@code sampleWind} call (player body temperature, particles, sails, blocks, other
 *       dimensions, the client) keeps the original wind.</li>
 * </ul>
 * Only the wind sample used by this one modifier calculation is affected; the returned function,
 * the greenhouse bonus, the thermal-fluid override and {@code weatherDeltaC} are untouched.
 */
public final class WindChillContext {
    private static final ThreadLocal<Boolean> SUPPRESSED = new ThreadLocal<>();

    private WindChillContext() {
    }

    /**
     * Activates wind chill suppression for the current thread.
     *
     * @return the previously active state, or {@code null} when no context was active;
     *         pass it to {@link #restore(Boolean)} in a {@code finally} block
     */
    public static Boolean push() {
        Boolean previous = SUPPRESSED.get();
        SUPPRESSED.set(Boolean.TRUE);
        return previous;
    }

    /** Restores the state returned by {@link #push()}; {@code null} clears the context. */
    public static void restore(Boolean previous) {
        if (previous == null) {
            SUPPRESSED.remove();
        } else {
            SUPPRESSED.set(previous);
        }
    }

    /** @return whether wind chill is currently suppressed on this thread */
    public static boolean isActive() {
        return SUPPRESSED.get() != null;
    }
}