package io.github.cvrunmin.create_andertech.index;

import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.ModConfigSpec;

public class CAAllConfigs {
    private static final ModConfigSpec.Builder SERVER_BUILDER = new ModConfigSpec.Builder();

    public static final ModConfigSpec.ConfigValue<Double> BLACKBOX_DIFFERENTIAL_IMPACT = SERVER_BUILDER.define("impact.blackbox_differential", 0.0);
    public static final ModConfigSpec.ConfigValue<Double> MECHANICAL_SPOUT_IMPACT = SERVER_BUILDER.define("impact.mechanical_spout", 4.0);
    public static final ModConfigSpec.ConfigValue<Double> CREATIVE_OC_MOTOR_CAPACITY = SERVER_BUILDER.define("capacity.creative_oc_motor", 131072.0);

    private static final ModConfigSpec SERVER = SERVER_BUILDER.build();

    public static void register(ModContainer container){
        container.registerConfig(ModConfig.Type.SERVER, SERVER);
    }
}
