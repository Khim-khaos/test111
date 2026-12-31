package com.climatesync.compat;

import java.lang.reflect.Method;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Optional bridge to Sable's sublevel projection.
 * <p>
 * Sable is not a compile-time dependency of ClimateSync, so the call is resolved through
 * reflection once and cached. When Sable is absent, or the helper cannot be resolved, the
 * position is returned unchanged (which is also the result for a position outside any
 * sublevel).
 */
public final class SableProjection {
    private static volatile boolean resolved;
    private static volatile Object helper;
    private static volatile Method projectMethod;

    private SableProjection() {
    }

    /**
     * Projects a position out of a Sable sublevel into world coordinates, exactly like
     * Create: Atmospherics does before evaluating temperature.
     */
    public static Vec3 projectOutOfSubLevel(Level level, Vec3 pos) {
        if (level == null || pos == null) {
            return pos;
        }
        resolve();
        Method method = projectMethod;
        Object target = helper;
        if (method == null || target == null) {
            return pos;
        }
        try {
            Object result = method.invoke(target, level, pos);
            if (result instanceof Vec3 projected) {
                return projected;
            }
        } catch (Throwable ignored) {
        }
        return pos;
    }

    private static void resolve() {
        if (resolved) {
            return;
        }
        try {
            Class<?> sable = Class.forName("dev.ryanhcode.sable.Sable");
            Object target = sable.getField("HELPER").get(null);
            Method method = target.getClass().getMethod("projectOutOfSubLevel", Level.class, Vec3.class);
            helper = target;
            projectMethod = method;
        } catch (Throwable ignored) {
            helper = null;
            projectMethod = null;
        }
        resolved = true;
    }
}
