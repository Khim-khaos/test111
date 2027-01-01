package com.climatesync.client;

import com.climatesync.atmosphere.AtmosphereSnapshot;
import com.climatesync.atmosphere.ProviderStatus;
import com.climatesync.atmosphere.WeatherSource;
import com.climatesync.atmosphere.WindSource;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Client-side cache of server-synchronized atmosphere snapshots.
 * <p>
 * The client never queries the Earth Platform server API; it only stores snapshots sent by
 * {@code AtmosphereSync} for display/diagnostics.
 */
public final class ClientAtmosphereCache {
    private static final Map<String, AtmosphereSnapshot> LATEST = new ConcurrentHashMap<>();
    private static volatile AtmosphereSnapshot lastReceived;
    private static volatile long lastReceivedAtMillis;

    private ClientAtmosphereCache() {
    }

    public static void accept(AtmosphereSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        LATEST.put(snapshot.dimension(), snapshot);
        lastReceived = snapshot;
        lastReceivedAtMillis = System.currentTimeMillis();
    }

    public static AtmosphereSnapshot latest(String dimension) {
        return dimension == null ? lastReceived : LATEST.get(dimension);
    }

    public static AtmosphereSnapshot lastReceived() {
        return lastReceived;
    }

    public static long lastReceivedAtMillis() {
        return lastReceivedAtMillis;
    }

    public static void clear() {
        LATEST.clear();
        lastReceived = null;
        lastReceivedAtMillis = 0L;
    }

    /** A neutral disabled snapshot for diagnostics when nothing has been received yet. */
    public static AtmosphereSnapshot placeholder(String dimension) {
        return new AtmosphereSnapshot(dimension, net.minecraft.core.BlockPos.ZERO, 0L, 0.0, 0.0, 0.0,
                0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1013.25, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
                com.climatesync.atmosphere.PrecipitationType.NONE, 0.0, ProviderStatus.UNSUPPORTED,
                WeatherSource.CLIMATESYNC_FALLBACK, WindSource.CLIMATESYNC_LOCAL, "no_snapshot_received",
                ProviderStatus.UNSUPPORTED, ProviderStatus.UNSUPPORTED, "unknown", "none", false,
                "unavailable", 0.0, 0.0, 1.0, 1.0, 0.0, Integer.MIN_VALUE, "no_snapshot_received");
    }
}
