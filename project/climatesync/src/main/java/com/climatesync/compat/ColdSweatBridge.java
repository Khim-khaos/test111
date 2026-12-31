package com.climatesync.compat;

import com.momosoftworks.coldsweat.api.temperature.modifier.BiomeTempModifier;
import com.momosoftworks.coldsweat.api.temperature.modifier.SimpleTempModifier;
import com.momosoftworks.coldsweat.api.temperature.modifier.TempModifier;
import com.momosoftworks.coldsweat.api.util.Temperature;
import com.momosoftworks.coldsweat.util.world.WorldHelper;
import java.lang.reflect.Field;
import java.util.ArrayList;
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

    private static volatile Field lastInputField;
    private static volatile Field lastOutputField;
    private static volatile boolean lastValueFieldsResolved;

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
                return recordedC(modifier, true);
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
            double in = recordedC(modifier, false);
            double out = recordedC(modifier, true);
            builder.append(name)
                    .append("[tr=").append(modifier.getTickRate())
                    .append(", in=").append(c(in))
                    .append(", out=").append(c(out))
                    .append(", d=").append(signed(out - in))
                    .append(']');
        }
        return builder.toString();
    }

    /**
     * Per-modifier contributions for {@code Trait.WORLD}, all in Celsius.
     * <p>
     * Values are taken from the {@code getLastInput}/{@code getLastOutput} pair that
     * {@code TempModifier.apply} records on every tick, so reading them never changes the
     * modifier behaviour. {@code hasX} tells a genuinely absent modifier apart from a
     * modifier that exists but has no recorded value yet.
     */
    public static final class WorldBreakdown {
        public boolean hasBiome;
        public boolean hasShade;
        public boolean hasCave;
        public boolean hasBlock;
        public boolean hasEntities;
        public boolean hasSeason;
        public boolean hasAltitude;
        public boolean hasElevation;
        public boolean hasClimate;
        public double biome = Double.NaN;
        public double shade = Double.NaN;
        public double cave = Double.NaN;
        public double block = Double.NaN;
        public double entities = Double.NaN;
        public double season = Double.NaN;
        public double altitude = Double.NaN;
        public double elevation = Double.NaN;
        public double climate = Double.NaN;
        public double rawWorld = Double.NaN;
        public final List<String> other = new ArrayList<>();
        public String all = "none";
    }

    /**
     * Builds the WORLD modifier breakdown in the order Cold Sweat applies the modifiers.
     */
    public static WorldBreakdown breakdown(List<TempModifier> modifiers) {
        WorldBreakdown result = new WorldBreakdown();
        if (modifiers.isEmpty()) {
            return result;
        }
        StringBuilder all = new StringBuilder();
        for (TempModifier modifier : modifiers) {
            if (all.length() > 0) {
                all.append(", ");
            }
            ResourceLocation id = modifier.getID();
            String name = id != null ? id.toString() : modifier.getClass().getSimpleName();
            double in = recordedC(modifier, false);
            double out = recordedC(modifier, true);
            double delta = out - in;
            all.append(name)
                    .append("[tr=").append(modifier.getTickRate())
                    .append(", in=").append(c(in))
                    .append(", out=").append(c(out))
                    .append(", d=").append(signed(delta))
                    .append(']');

            String simple = modifier.getClass().getSimpleName();
            if (modifier instanceof BiomeTempModifier) {
                result.hasBiome = true;
                result.biome = delta;
                result.rawWorld = out;
            } else if (modifier instanceof SimpleTempModifier
                    && modifier.getNBT() != null
                    && modifier.getNBT().getBoolean("ColdSweatAltitude")) {
                result.hasAltitude = true;
                result.altitude = delta;
            } else {
                switch (simple) {
                    case "ShadeTempModifier" -> {
                        result.hasShade = true;
                        result.shade = delta;
                    }
                    case "CaveBiomeTempModifier" -> {
                        result.hasCave = true;
                        result.cave = delta;
                    }
                    case "BlockTempModifier" -> {
                        result.hasBlock = true;
                        result.block = delta;
                    }
                    case "EntitiesTempModifier" -> {
                        result.hasEntities = true;
                        result.entities = delta;
                    }
                    case "SereneSeasonsTempModifier" -> {
                        result.hasSeason = true;
                        result.season = delta;
                    }
                    case "ElevationTempModifier" -> {
                        result.hasElevation = true;
                        result.elevation = delta;
                    }
                    case "ClimateTempModifier" -> {
                        result.hasClimate = true;
                        result.climate = delta;
                    }
                    default -> result.other.add(name + "[" + signed(delta) + "]");
                }
            }
        }
        result.all = all.toString();
        return result;
    }

    /**
     * Reads the value {@code TempModifier.apply} recorded for {@code Trait.WORLD}.
     * {@code getLastInput}/{@code getLastOutput} return {@code 0.0} when nothing was recorded yet,
     * so the underlying {@code Double[]} entries are checked to tell "not recorded" (NaN) apart
     * from a real zero.
     */
    private static double recordedC(TempModifier modifier, boolean output) {
        if (!lastValueFieldsResolved) {
            try {
                Field input = TempModifier.class.getDeclaredField("lastInput");
                Field out = TempModifier.class.getDeclaredField("lastOutput");
                input.setAccessible(true);
                out.setAccessible(true);
                lastInputField = input;
                lastOutputField = out;
            } catch (Throwable ignored) {
                lastInputField = null;
                lastOutputField = null;
            }
            lastValueFieldsResolved = true;
        }
        try {
            Field field = output ? lastOutputField : lastInputField;
            if (field != null) {
                Double[] values = (Double[]) field.get(modifier);
                if (values == null) {
                    return Double.NaN;
                }
                Double value = values[Temperature.Trait.WORLD.ordinal()];
                return value != null ? value * CELSIUS_PER_MC : Double.NaN;
            }
        } catch (Throwable ignored) {
        }
        double fallback = output
                ? modifier.getLastOutput(Temperature.Trait.WORLD)
                : modifier.getLastInput(Temperature.Trait.WORLD);
        return fallback * CELSIUS_PER_MC;
    }

    private static String c(double value) {
        return Double.isFinite(value) ? String.format(Locale.ROOT, "%.2f", value) : "n/a";
    }

    private static String signed(double value) {
        return Double.isFinite(value) ? String.format(Locale.ROOT, "%+.2f", value) : "n/a";
    }
}
