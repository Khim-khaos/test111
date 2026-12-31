package com.climatesync.compat;

/**
 * Scoped context that carries the central precipitation flag into Earth Platform's diurnal
 * calculation for the duration of a single Cold Sweat {@code BiomeTempModifier} calculation.
 * <p>
 * Earth Platform's {@code ColdSweatBiomeTempMixin} calls
 * {@code EarthTemperature.coldSweatDiurnal(celsius, dayTime, biome.hasPrecipitation())} for
 * each of the 49 grid samples of {@code BiomeTempModifier}. Create: Atmospherics, in contrast,
 * evaluates the diurnal term once at the player's central position (after Sable projection).
 * To make both systems use the same rule, the central flag is pushed here while
 * {@code BiomeTempModifier.calculate} runs and read back by the
 * {@code EarthTemperature.coldSweatDiurnal} argument hook.
 * <p>
 * The context is a {@link ThreadLocal} with save/restore semantics:
 * <ul>
 *   <li>it is only active between {@link #push(boolean)} and {@link #restore(Boolean)};</li>
 *   <li>nested pushes keep the outer value and restore it on exit;</li>
 *   <li>callers must restore in a {@code finally} block so exceptions cannot leak state;</li>
 *   <li>outside an active context {@link #effectiveWet(boolean)} returns the argument unchanged,
 *       so every other call to {@code coldSweatDiurnal} keeps its original behaviour.</li>
 * </ul>
 */
public final class DiurnalSyncContext {
    private static final ThreadLocal<Boolean> CENTRAL_WET = new ThreadLocal<>();

    private DiurnalSyncContext() {
    }

    /**
     * Activates the central precipitation flag for the current thread.
     *
     * @return the previously active value, or {@code null} when no context was active;
     *         pass it to {@link #restore(Boolean)} in a {@code finally} block
     */
    public static Boolean push(boolean centralWet) {
        Boolean previous = CENTRAL_WET.get();
        CENTRAL_WET.set(centralWet);
        return previous;
    }

    /** Restores the state returned by {@link #push(boolean)}; {@code null} clears the context. */
    public static void restore(Boolean previous) {
        if (previous == null) {
            CENTRAL_WET.remove();
        } else {
            CENTRAL_WET.set(previous);
        }
    }

    /**
     * Replaces the per-biome precipitation flag with the central one while a context is
     * active. Outside a context the original value is returned untouched.
     */
    public static boolean effectiveWet(boolean original) {
        Boolean central = CENTRAL_WET.get();
        return central != null ? central : original;
    }

    /** @return whether a scoped context is currently active on this thread (diagnostics only) */
    public static boolean isActive() {
        return CENTRAL_WET.get() != null;
    }
}
