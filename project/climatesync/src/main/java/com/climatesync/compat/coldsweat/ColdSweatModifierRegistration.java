package com.climatesync.compat.coldsweat;

import com.momosoftworks.coldsweat.api.event.core.init.DefaultTempModifiersEvent;
import com.momosoftworks.coldsweat.api.util.Temperature;
import com.momosoftworks.coldsweat.api.util.placement.Matcher;
import com.momosoftworks.coldsweat.api.util.placement.Placement;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Registers {@link ClimateSyncTempModifier} on the official Cold Sweat modifier event.
 * <p>
 * Only loaded after {@code CompatState.hasColdSweat()} returned {@code true}. The listener runs
 * with {@code LOWEST} priority, i.e. after Cold Sweat's own {@code defineDefaultModifiers}
 * ({@code HIGHEST}) and after Create: Atmospherics' {@code ClimateTempModifier}
 * ({@code NORMAL}). The modifier is added with {@code Placement.FIRST} and
 * {@code Matcher.SAME_CLASS} so it is never duplicated and sits before the remaining additive
 * modifiers.
 */
public final class ColdSweatModifierRegistration {
    private ColdSweatModifierRegistration() {
    }

    public static void register() {
        NeoForge.EVENT_BUS.addListener(
                EventPriority.LOWEST, false, DefaultTempModifiersEvent.class,
                ColdSweatModifierRegistration::onDefaultModifiers);
    }

    private static void onDefaultModifiers(DefaultTempModifiersEvent event) {
        LivingEntity entity = event.getEntity();
        if (entity == null) {
            return;
        }
        if (!ClimateSyncTempModifier.isActive(entity, Temperature.Trait.WORLD)) {
            return;
        }
        event.addModifier(
                Temperature.Trait.WORLD,
                new ClimateSyncTempModifier().tickRate(20),
                Placement.FIRST.noDuplicates(Matcher.SAME_CLASS));
    }
}
