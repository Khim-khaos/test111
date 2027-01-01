package com.climatesync.compat;

/**
 * Scoped re-entrancy guard for Create: Atmospherics wind sampling.
 * <p>
 * When ClimateSync's fallback base wind asks Create: Atmospherics for its native wind field,
 * this context is active so the ClimateSync wind redirect mixins return the original AW value
 * instead of calling back into ClimateSync. Nested pushes restore the previous state and the
 * context is always cleared in a {@code finally} block.
 */
public final class WindBypassContext {
    private static final ThreadLocal<Boolean> ACTIVE = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private WindBypassContext() {
    }

    /** @return the previous state, to be passed to {@link #restore(Boolean)} */
    public static Boolean push() {
        Boolean previous = ACTIVE.get();
        ACTIVE.set(Boolean.TRUE);
        return previous;
    }

    public static void restore(Boolean previous) {
        if (previous == null || !previous) {
            ACTIVE.remove();
        } else {
            ACTIVE.set(Boolean.TRUE);
        }
    }

    public static boolean isActive() {
        return Boolean.TRUE.equals(ACTIVE.get());
    }
}
