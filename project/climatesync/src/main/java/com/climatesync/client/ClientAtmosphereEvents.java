package com.climatesync.client;

import com.climatesync.ClimateSync;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;

/** Clears the client atmosphere cache when leaving a server/world. */
@EventBusSubscriber(modid = ClimateSync.MODID, bus = EventBusSubscriber.Bus.GAME, value = Dist.CLIENT)
public final class ClientAtmosphereEvents {
    private ClientAtmosphereEvents() {
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        ClientAtmosphereCache.clear();
    }
}
