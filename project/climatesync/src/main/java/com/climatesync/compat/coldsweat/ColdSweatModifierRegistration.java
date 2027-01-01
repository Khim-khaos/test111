package com.climatesync.compat.coldsweat;

import com.momosoftworks.coldsweat.api.event.core.init.DefaultTempModifiersEvent;
import com.momosoftworks.coldsweat.api.event.core.registry.TempModifierRegisterEvent;
import com.momosoftworks.coldsweat.api.util.Temperature;
import com.momosoftworks.coldsweat.api.util.placement.Matcher;
import com.momosoftworks.coldsweat.api.util.placement.Placement;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Registers {@link ClimateSyncTempModifier} on the official Cold Sweat modifier events.
 * <p>
 * Only loaded after {@code CompatState.hasColdSweat()} returned {@code true}. Two listeners are
 * installed:
 * <ul>
 *   <li>{@link TempModifierRegisterEvent} registers the modifier type under
 *       {@code climatesync:climate_sync} so {@code TempModifierRegistry} can resolve its type key
 *       during {@code TempModifier.CODEC} serialization (without it the registry has no holder for
 *       the class and serialization fails with an NPE). The registry is rebuilt on
 *       {@code ServerAboutToStartEvent}, i.e. before any modifier is serialized.</li>
 *   <li>{@link DefaultTempModifiersEvent} adds the modifier instance to the WORLD trait with
 *       {@code LOWEST} priority, i.e. after Cold Sweat's own {@code defineDefaultModifiers}
 *       ({@code HIGHEST}) and after Create: Atmospherics' {@code ClimateTempModifier}
 *       ({@code NORMAL}). The modifier is added with {@code Placement.FIRST} and
 *       {@code Matcher.SAME_CLASS} so it is never duplicated and sits before the remaining
 *       additive modifiers.</li>
 * </ul>
 */
public final class ColdSweatModifierRegistration {
    /** Type key used by {@code TempModifierRegistry} / {@code TempModifier.CODEC}. */
    public static final ResourceLocation MODIFIER_ID =
            ResourceLocation.fromNamespaceAndPath("climatesync", "climate_sync");

    private ColdSweatModifierRegistration() {
    }

    public static void register() {
        NeoForge.EVENT_BUS.addListener(TempModifierRegisterEvent.class,
                ColdSweatModifierRegistration::onRegisterModifiers);
        NeoForge.EVENT_BUS.addListener(
                EventPriority.LOWEST, false, DefaultTempModifiersEvent.class,
                ColdSweatModifierRegistration::onDefaultModifiers);
    }

    private static void onRegisterModifiers(TempModifierRegisterEvent event) {
        event.register(MODIFIER_ID, ClimateSyncTempModifier::new);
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
