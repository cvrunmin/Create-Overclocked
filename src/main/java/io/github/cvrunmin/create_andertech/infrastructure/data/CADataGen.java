package io.github.cvrunmin.create_andertech.infrastructure.data;

import com.tterrag.registrate.providers.ProviderType;
import io.github.cvrunmin.create_andertech.CreateAndertech;
import io.github.cvrunmin.create_andertech.index.AllCreativeTabs;
import io.github.cvrunmin.create_andertech.index.AllExtraModels;
import io.github.cvrunmin.create_andertech.index.AllTags;
import io.github.cvrunmin.create_andertech.index.CAAllParticleTypes;
import net.minecraft.core.HolderLookup;
import net.minecraft.data.DataGenerator;
import net.minecraft.data.PackOutput;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.common.data.ParticleDescriptionProvider;
import net.neoforged.neoforge.data.event.GatherDataEvent;

import java.util.HexFormat;
import java.util.Iterator;
import java.util.concurrent.CompletableFuture;

import static io.github.cvrunmin.create_andertech.CreateAndertech.REGISTRATE;

public class CADataGen {

    public static void gatherDataHighPriority(GatherDataEvent event){
        if (!event.getMods().contains(CreateAndertech.MODID))
            return;
        REGISTRATE.addDataGenerator(ProviderType.BLOCK_TAGS, provider -> {
            provider.addTag(AllTags.EXPLOSIVE_TO_TRANSMUTER).add(Blocks.TNT);
        });
        REGISTRATE.addDataGenerator(ProviderType.LANG, provider -> {
            provider.add(AllCreativeTabs.MAIN_TAB.get(), "Create Andertech");
            provider.add(CreateAndertech.MODID + ".gui.goggles.vat_contents", "Vat Contents:");
            provider.add(CreateAndertech.MODID + ".infusion_vat.content_interaction_state.label", "Content Interaction");
            provider.add(CreateAndertech.MODID + ".infusion_vat.content_interaction_state.ingredient", "Ingredient Only");
            provider.add(CreateAndertech.MODID + ".infusion_vat.content_interaction_state.all", "All");
            provider.add(CreateAndertech.MODID + ".infusion_vat.content_interaction_state.product", "Product Only");
            provider.add(CreateAndertech.MODID + ".tooltip.speedRequirement.overspeed", "Overspeed");
            provider.add(CreateAndertech.MODID + ".tooltip.noTank", "No Fluid Container");
            provider.add(CreateAndertech.MODID + ".tooltip.noTank.hint", "It appears that there is _no_ fluid container _above_ this %1$s.");

            provider.add(CreateAndertech.MODID + ".tooltip.burner.instable_magic_number", "Magic Number: %1$d");

            provider.add(CreateAndertech.MODID + ".differential.header", "Blackbox Differential");
            provider.add(CreateAndertech.MODID + ".differential.port.neg", "Negative Side");
            provider.add(CreateAndertech.MODID + ".differential.port.pos", "Positive Side");
            provider.add(CreateAndertech.MODID + ".differential.port.cog", "Large Cog");
            provider.add(CreateAndertech.MODID + ".differential.mode.none", "Covered");
            provider.add(CreateAndertech.MODID + ".differential.mode.in", "Input");
            provider.add(CreateAndertech.MODID + ".differential.mode.out", "Output");
            provider.add(CreateAndertech.MODID + ".tooltip.differential.misconfigured", "Misconfigured Differential");
            provider.add(CreateAndertech.MODID + ".tooltip.differential.misconfigured.hint", "It appears that this %1$s has _too many_ outputs, or _no_ inputs.");

            provider.add(CreateAndertech.MODID + ".kinetics.mechanicalBattery.dischargeRate", "Discharge Rate");
            provider.add(CreateAndertech.MODID + ".mechanical_battery.discharge_mode.efficient", "Efficient");
            provider.add(CreateAndertech.MODID + ".mechanical_battery.discharge_mode.balanced", "Balanced");
            provider.add(CreateAndertech.MODID + ".mechanical_battery.discharge_mode.performance", "Performance");
            provider.add(CreateAndertech.MODID + ".tooltip.battery.storedStress", "Stored Stress:");
            provider.add(CreateAndertech.MODID + ".generic.unit.storedStress", "su min");

            provider.add(CreateAndertech.MODID + ".recipe.infusing", "Infusing");
            provider.add(CreateAndertech.MODID + ".recipe.assembly.stirring", "Stir");

            provider.add(CreateAndertech.MODID + ".subtitles.entity.chronendic_blaze.ambient", "Chronendic Blaze breathes");
            provider.add(CreateAndertech.MODID + ".subtitles.entity.chronendic_blaze.hurt", "Chronendic Blaze hurts");
            provider.add(CreateAndertech.MODID + ".subtitles.entity.chronendic_blaze.death", "Chronendic Blaze dies");
        });
        REGISTRATE.addDataGenerator(ProviderType.BLOCKSTATE, AllExtraModels::genBlockStates);
    }

    public static void gatherData(GatherDataEvent event){
        if (!event.getMods().contains(CreateAndertech.MODID))
            return;
        DataGenerator generator = event.getGenerator();
        PackOutput output = generator.getPackOutput();
        CompletableFuture<HolderLookup.Provider> lookupProvider = event.getLookupProvider();
        var entriesProvider = new AdditionalEntriesProvider(output, lookupProvider);
        lookupProvider = entriesProvider.getRegistryProvider();
        generator.addProvider(event.includeServer(), entriesProvider);

        generator.addProvider(event.includeServer(), new StandardRecipeGen(output, lookupProvider));
        generator.addProvider(event.includeServer(), new CADeployingRecipeGen(output, lookupProvider));
        generator.addProvider(event.includeServer(), new CACuttingRecipeGen(output, lookupProvider));
        generator.addProvider(event.includeServer(), new CAPressingRecipeGen(output, lookupProvider));
        generator.addProvider(event.includeServer(), new CAMixingRecipeGen(output, lookupProvider));
        generator.addProvider(event.includeServer(), new CAInfusingRecipeGen(output, lookupProvider));
        generator.addProvider(event.includeServer(), new CASequencedAssemblyRecipeGen(output, lookupProvider));
        generator.addProvider(event.includeServer(), new CAItemApplicationRecipeGen(output, lookupProvider));

        generator.addProvider(event.includeClient(), new ParticleDescriptionProvider(output, event.getExistingFileHelper()) {
            @Override
            protected void addDescriptions() {
                spriteSet(CAAllParticleTypes.ADVANCED_AIR_FLOW.get(), ResourceLocation.withDefaultNamespace("generic"), 8, true);
                spriteSet(CAAllParticleTypes.CYLINDER_MOTION_ENCHANT_GLYPH.get(), () -> new Iterator<ResourceLocation>() {
                    private final ResourceLocation baseName = ResourceLocation.withDefaultNamespace("sga");
                    private int counter = 0;
                    @Override
                    public boolean hasNext() {
                        return counter < 26;
                    }

                    @Override
                    public ResourceLocation next() {
                        var texture = baseName.withSuffix("_" + (char)('a' + this.counter));
                        this.counter++;
                        return texture;
                    }
                });
            }
        });
        generator.addProvider(event.includeClient(), new CASoundDefProvider(output, event.getExistingFileHelper()));
    }
}
