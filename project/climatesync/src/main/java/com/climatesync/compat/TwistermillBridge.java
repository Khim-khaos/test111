package com.climatesync.compat;

import com.climatesync.ClimateSyncConfig;
import com.climatesync.atmosphere.AtmosphereEngine;
import com.climatesync.atmosphere.WindState;
import com.proventure.twistermill.weather.WindSample;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

/**
 * Bridge that feeds Create: Twistermill with the unified ClimateSync wind in
 * {@code earthplatform:cubic}.
 * <p>
 * Twistermill 0.2.0-beta.5 selects its wind backend through {@code TwisterWeatherService}:
 * when Project Atmosphere is installed it uses {@code AtmosphereWindProvider}, which rejects
 * every dimension except the Overworld ({@code unsupported-dimension}). In cubic ClimateSync
 * therefore answers {@code AtmosphereWindProvider#sample} through a narrow {@code @Pseudo}
 * mixin ({@code TwistermillAtmosphereWindProviderMixin}) with the same {@link WindState} that
 * Create: Atmospherics consumes. In the Overworld the original Project Atmosphere backend is
 * called unchanged.
 * <p>
 * Unit conversion mirrors Twistermill's own {@code AtmosphereWindProvider#fromRawWind}:
 * {@code mph = m/s * 2.236936}, mapped Weather2 wind speed
 * {@code 0.1 + 2.9 * clamp(mph / 65, 0, 1)} (0 below 0.1 mph), angle in degrees [0, 360)
 * converted from the direction the wind blows towards ({@code atan2(z, x)}).
 * {@code stormTarget}/{@code stormMultiplier} are not replaced: Project Atmosphere has no live
 * cubic storm simulation, so cubic storms stay at the neutral multiplier 1.0.
 */
public final class TwistermillBridge {
    /** Backend name reported to Twistermill diagnostics; never "atmosphere" for cubic fallback data. */
    public static final String BACKEND = "climatesync";

    private static final AtomicLong CUBIC_SAMPLES = new AtomicLong();
    private static final AtomicLong ORIGINAL_FALLBACKS = new AtomicLong();

    private TwistermillBridge() {
    }

    /**
     * @return a converted ClimateSync wind sample for a server-side cubic level, or {@code null}
     *         when the original Twistermill/Project Atmosphere path must be used
     */
    public static WindSample sample(ServerLevel level, BlockPos worldPos, Vec3 worldCenter) {
        if (level == null || !ClimateSyncConfig.integrationEnabled()
                || !ClimateSyncConfig.twistermillEnabled()
                || !AtmosphereEngine.isActive(level)) {
            ORIGINAL_FALLBACKS.incrementAndGet();
            return null;
        }
        double x;
        double y;
        double z;
        if (worldCenter != null
                && Double.isFinite(worldCenter.x)
                && Double.isFinite(worldCenter.y)
                && Double.isFinite(worldCenter.z)) {
            x = worldCenter.x;
            y = worldCenter.y;
            z = worldCenter.z;
        } else if (worldPos != null) {
            x = worldPos.getX() + 0.5;
            y = worldPos.getY() + 0.5;
            z = worldPos.getZ() + 0.5;
        } else {
            ORIGINAL_FALLBACKS.incrementAndGet();
            return null;
        }
        WindState wind = AtmosphereEngine.getWindState(level, x, y, z);
        if (wind == null) {
            ORIGINAL_FALLBACKS.incrementAndGet();
            return null;
        }
        CUBIC_SAMPLES.incrementAndGet();
        return fromWindState(wind);
    }

    /** Converts a ClimateSync {@link WindState} into Twistermill's {@link WindSample}. */
    public static WindSample fromWindState(WindState wind) {
        if (wind == null) {
            return WindSample.invalid(BACKEND, "wind-missing");
        }
        double speedMps = wind.speed();
        if (!Double.isFinite(speedMps) || speedMps < 0.0) {
            return WindSample.invalid(BACKEND, "raw-speed-invalid");
        }
        double mph = speedMps * 2.236936;
        float mappedSpeed = mph <= 0.1
                ? 0.0f
                : (float) (0.1 + 2.9 * Math.clamp(mph / 65.0, 0.0, 1.0));
        mappedSpeed = Math.clamp(mappedSpeed, 0.0f, 3.0f);
        double wrapped = Math.toDegrees(wind.directionRadians()) % 360.0;
        if (wrapped < 0.0) {
            wrapped += 360.0;
        }
        float angleDegrees = (float) wrapped;
        if (angleDegrees >= 360.0f || angleDegrees == 0.0f) {
            angleDegrees = 0.0f;
        }
        return new WindSample(true, mappedSpeed, angleDegrees, (float) speedMps, BACKEND);
    }

    public static long cubicSamples() {
        return CUBIC_SAMPLES.get();
    }

    public static long originalFallbacks() {
        return ORIGINAL_FALLBACKS.get();
    }
}
