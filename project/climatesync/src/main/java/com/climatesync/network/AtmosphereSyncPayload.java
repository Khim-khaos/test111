package com.climatesync.network;

import com.climatesync.atmosphere.AtmosphereSnapshot;
import com.climatesync.atmosphere.PrecipitationType;
import com.climatesync.atmosphere.ProviderStatus;
import com.climatesync.atmosphere.WeatherSource;
import com.climatesync.atmosphere.WindSource;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Server → client snapshot of the ClimateSync atmosphere model.
 * <p>
 * The client never calls the Earth Platform server API: it consumes these synchronized
 * snapshots for its local display/diagnostics cache.
 */
public record AtmosphereSyncPayload(AtmosphereSnapshot snapshot) implements CustomPacketPayload {
    public static final Type<AtmosphereSyncPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("climatesync", "atmosphere_sync"));

    public static final StreamCodec<FriendlyByteBuf, AtmosphereSyncPayload> STREAM_CODEC = StreamCodec.of(
            AtmosphereSyncPayload::encode,
            AtmosphereSyncPayload::decode);

    private static void encode(FriendlyByteBuf buf, AtmosphereSyncPayload payload) {
        AtmosphereSnapshot s = payload.snapshot();
        writeUtf(buf, s.dimension(), 64);
        buf.writeLong(s.samplePosition().asLong());
        buf.writeLong(s.sampledGameTick());
        buf.writeDouble(s.latitude());
        buf.writeDouble(s.longitude());
        buf.writeDouble(s.elevationMeters());
        buf.writeDouble(s.baselineTemperatureC());
        buf.writeDouble(s.seasonalDeltaC());
        buf.writeDouble(s.diurnalDeltaC());
        buf.writeDouble(s.weatherTemperatureDeltaC());
        buf.writeDouble(s.airTemperatureC());
        buf.writeDouble(s.relativeHumidity());
        buf.writeDouble(s.pressureHpa());
        buf.writeDouble(s.windX());
        buf.writeDouble(s.windZ());
        buf.writeDouble(s.windVertical());
        buf.writeDouble(s.windGustSpeed());
        buf.writeDouble(s.cloudCover());
        buf.writeDouble(s.precipitationIntensity());
        buf.writeByte(s.precipitationType().ordinal());
        buf.writeDouble(s.stormIntensity());
        buf.writeByte(s.providerStatus().ordinal());
        buf.writeByte(s.weatherSource().ordinal());
        buf.writeByte(s.windSource().ordinal());
        writeUtf(buf, s.fallbackReason(), 128);
    }

    private static AtmosphereSyncPayload decode(FriendlyByteBuf buf) {
        String dimension = readUtf(buf, 64);
        BlockPos pos = BlockPos.of(buf.readLong());
        long tick = buf.readLong();
        double latitude = buf.readDouble();
        double longitude = buf.readDouble();
        double elevation = buf.readDouble();
        double baseline = buf.readDouble();
        double seasonal = buf.readDouble();
        double diurnal = buf.readDouble();
        double weatherDelta = buf.readDouble();
        double airTemperature = buf.readDouble();
        double humidity = buf.readDouble();
        double pressure = buf.readDouble();
        double windX = buf.readDouble();
        double windZ = buf.readDouble();
        double windVertical = buf.readDouble();
        double windGust = buf.readDouble();
        double cloud = buf.readDouble();
        double precipitation = buf.readDouble();
        PrecipitationType precipitationType = enumOr(PrecipitationType.values(), buf.readUnsignedByte(), PrecipitationType.NONE);
        double storm = buf.readDouble();
        ProviderStatus status = enumOr(ProviderStatus.values(), buf.readUnsignedByte(), ProviderStatus.FALLBACK);
        WeatherSource weatherSource = enumOr(WeatherSource.values(), buf.readUnsignedByte(), WeatherSource.CLIMATESYNC_FALLBACK);
        WindSource windSource = enumOr(WindSource.values(), buf.readUnsignedByte(), WindSource.CLIMATESYNC_LOCAL);
        String reason = readUtf(buf, 128);
        AtmosphereSnapshot snapshot = new AtmosphereSnapshot(
                dimension, pos, tick, latitude, longitude, elevation, baseline, seasonal, diurnal,
                weatherDelta, airTemperature, humidity, pressure, windX, windZ, windVertical,
                windGust, cloud, precipitation, precipitationType, storm, status, weatherSource,
                windSource, reason);
        return new AtmosphereSyncPayload(snapshot);
    }

    private static <E> E enumOr(E[] values, int ordinal, E fallback) {
        return ordinal >= 0 && ordinal < values.length ? values[ordinal] : fallback;
    }

    private static void writeUtf(FriendlyByteBuf buf, String value, int maxLength) {
        String safe = value == null ? "" : value;
        if (safe.length() > maxLength) {
            safe = safe.substring(0, maxLength);
        }
        byte[] bytes = safe.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        buf.writeVarInt(bytes.length);
        buf.writeBytes(bytes);
    }

    private static String readUtf(FriendlyByteBuf buf, int maxLength) {
        int length = Math.min(buf.readVarInt(), maxLength * 4);
        byte[] bytes = new byte[length];
        buf.readBytes(bytes);
        return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
