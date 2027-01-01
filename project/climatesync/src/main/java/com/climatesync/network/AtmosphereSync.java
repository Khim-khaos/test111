package com.climatesync.network;

import com.climatesync.ClimateSync;
import com.climatesync.client.ClientAtmosphereCache;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * Registers the ClimateSync snapshot payload on the mod event bus.
 * <p>
 * The client handler only runs on the physical client; the server never touches
 * {@link ClientAtmosphereCache}.
 */
@EventBusSubscriber(modid = ClimateSync.MODID, bus = EventBusSubscriber.Bus.MOD)
public final class AtmosphereSync {
    private AtmosphereSync() {
    }

    @SubscribeEvent
    public static void registerPayloads(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar("1");
        registrar.playToClient(
                AtmosphereSyncPayload.TYPE,
                AtmosphereSyncPayload.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(() -> ClientAtmosphereCache.accept(payload.snapshot())));
    }
}
