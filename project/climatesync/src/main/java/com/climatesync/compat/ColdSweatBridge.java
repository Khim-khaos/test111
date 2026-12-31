package com.climatesync.compat;

import com.momosoftworks.coldsweat.api.temperature.modifier.BiomeTempModifier;
import com.momosoftworks.coldsweat.api.temperature.modifier.TempModifier;
import com.momosoftworks.coldsweat.api.util.Temperature;
import com.momosoftworks.coldsweat.util.world.WorldHelper;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;

/**
 * Diagnostics-only access to Cold Sweat's temperature values.
 * <p>
 * Only loaded after {@link CompatState#hasColdSweat()} returned {@code true}.
 * <p>
 * Cold Sweat has two different "world temperature" paths:
 * <ul>
 *   <li>{@link #worldTemperatureC(Level, BlockPos)} uses {@code WorldHelper.getTemperatureAt},
 *       which evaluates the WORLD modifiers on a {@code DummyPlayer} (a throwaway entity that
 *       is not a {@code ServerPlayer}). Cold Sweat: Altitude only suppresses its elevation
 *       modifier for real {@code ServerPlayer}s, so this path can differ from the HUD value.</li>
 *   <li>{@link #worldTraitC(LivingEntity)} reads the actual {@code Trait.WORLD} of the entity,
 *       i.e. exactly the value {@code Overlays$TickOverlays} converts to Celsius for the HUD.</li>
 * </ul>
 */
public final class ColdSweatBridge {
    /** Cold Sweat expresses absolute temperature in Minecraft units where 1 MC = 25 C. */
    private static final double CELSIUS_PER_MC = 25.0;

    private ColdSweatBridge() {
    }

    /**
     * @return the dummy-player world temperature at {@code pos} in Celsius
     *         ({@code WorldHelper.getTemperatureAt}); this is <b>not</b> the HUD value
     */
    public static double worldTemperatureC(Level level, BlockPos pos) {
        return WorldHelper.getTemperatureAt(level, pos) * CELSIUS_PER_MC;
    }

    /**
     * @return the entity's actual WORLD trait in Celsius; on the server this is the value
     *         Cold Sweat syncs to the client, from which the HUD is drawn
     */
    public static double worldTraitC(LivingEntity entity) {
        return Temperature.get(entity, Temperature.Trait.WORLD) * CELSIUS_PER_MC;
    }

    /**
     * @return the entity's WORLD modifiers in their actual application order (the returned
     *         list is only read; no modifier is added, removed or modified)
     */
    public static List<TempModifier> worldModifiers(LivingEntity entity) {
        return Temperature.getModifiers(entity, Temperature.Trait.WORLD);
    }

    /**
     * Output of Cold Sweat's biome modifier: the raw world temperature (biome + Earth Platform
     * climate) before local modifiers such as shade, blocks, entities or weather.
     *
     * @return the value in Celsius, or {@code NaN} when the biome modifier is not present
     */
    public static double rawWorldC(List<TempModifier> modifiers) {
        for (TempModifier modifier : modifiers) {
            if (modifier instanceof BiomeTempModifier) {
                return modifier.getLastOutput(Temperature.Trait.WORLD) * CELSIUS_PER_MC;
            }
        }
        return Double.NaN;
    }

    /**
     * Describes each WORLD modifier's own contribution using the input/output values that
     * {@code TempModifier.apply} already records on every tick. Reading them does not change
     * the modifier behaviour in any way.
     *
     * @return a comma-separated list {@code id[tickRate, in -> out, delta]} in Celsius
     */
    public static String modifierBreakdown(List<TempModifier> modifiers) {
        if (modifiers.isEmpty()) {
            return "none";
        }
        StringBuilder builder = new StringBuilder();
        for (TempModifier modifier : modifiers) {
            if (builder.length() > 0) {
                builder.append(", ");
            }
            ResourceLocation id = modifier.getID();
            String name = id != null ? id.toString() : modifier.getClass().getSimpleName();
            double in = modifier.getLastInput(Temperature.Trait.WORLD) * CELSIUS_PER_MC;
            double out = modifier.getLastOutput(Temperature.Trait.WORLD) * CELSIUS_PER_MC;
            builder.append(name)
                    .append("[tr=").append(modifier.getTickRate())
                    .append(", in=").append(c(in))
                    .append(", out=").append(c(out))
                    .append(", d=").append(signed(out - in))
                    .append(']');
        }
        return builder.toString();
    }

    private static String c(double value) {
        return Double.isFinite(value) ? String.format(Locale.ROOT, "%.2f", value) : "n/a";
    }

    private static String signed(double value) {
        return Double.isFinite(value) ? String.format(Locale.ROOT, "%+.2f", value) : "n/a";
    }
}
