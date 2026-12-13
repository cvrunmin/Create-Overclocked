package io.github.cvrunmin.create_andertech.content.kinetics.battery;

import com.simibubi.create.content.kinetics.KineticNetwork;
import com.simibubi.create.content.kinetics.base.GeneratingKineticBlockEntity;
import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import com.simibubi.create.foundation.blockEntity.behaviour.BlockEntityBehaviour;
import com.simibubi.create.foundation.blockEntity.behaviour.ValueBoxTransform;
import com.simibubi.create.foundation.blockEntity.behaviour.scrollValue.INamedIconOptions;
import com.simibubi.create.foundation.blockEntity.behaviour.scrollValue.ScrollOptionBehaviour;
import com.simibubi.create.foundation.utility.CreateLang;
import io.github.cvrunmin.create_andertech.foundation.CAAllIcons;
import io.github.cvrunmin.create_andertech.foundation.IOverspeedKineticBE;
import io.github.cvrunmin.create_andertech.foundation.MyLang;
import net.createmod.catnip.lang.LangNumberFormat;
import net.createmod.catnip.math.VecHelper;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;

import java.util.List;

public class CrimschistMechanicalBatteryBlockEntity extends GeneratingKineticBlockEntity implements IOverspeedKineticBE {

    /** Stored energy, in SU&middot;min. */
    public static final float ENERGY_CAPACITY = 2949120f;

    /** Both charging and discharging convert between SU and SU&middot;min through 1200 ticks (= 1 minute). */
    private static final float TICKS_PER_MINUTE = 1200f;

    /** Charging scales with the network speed, normalised to this value. */
    private static final float CHARGE_REFERENCE_SPEED = 256f;

    /**
     * A virtual base speed of 1 makes Create's {@code capacity * speed} bookkeeping independent of the
     * actual rotation speed: the network provides {@link #calculateAddedStressCapacity()} SU as-is.
     */
    private static final float VIRTUAL_STRESS_SPEED = 1f;

    private static final int SAVE_INTERVAL = 20;

    private double energy;
    private boolean contributingCapacity;
    private int saveTimer;

    protected ScrollOptionBehaviour<DischargeMode> dischargeMode;

    public CrimschistMechanicalBatteryBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    @Override
    public void addBehaviours(List<BlockEntityBehaviour> behaviours) {
        super.addBehaviours(behaviours);
        dischargeMode = new ScrollOptionBehaviour<>(DischargeMode.class, MyLang.builder().translate("kinetics.mechanicalBattery.dischargeRate").component(), this, new ValueBoxTransform.Sided() {
            @Override
            protected Vec3 getSouthLocation() {
                return VecHelper.voxelSpace(8, 8, 16);
            }

            @Override
            protected boolean isSideActive(BlockState state, Direction direction) {
                var axis = state.getValue(BlockStateProperties.AXIS);
                return direction.getAxis() != axis;
            }
        });
        dischargeMode.withCallback(value -> refreshCapacity());
        behaviours.add(dischargeMode);
    }

    @Override
    public void initialize() {
        super.initialize();
        refreshCapacity();
    }

    @Override
    public void tick() {
        super.tick();
        if (level == null || level.isClientSide)
            return;

        refreshCapacity();
        if (isDischarging())
            tickDischarge();
        else
            tickCharge();
        refreshCapacity();
        if(getCurrentEnergyDisplayLevel() != getExpectedEnergyDisplayLevel()){
            switchToBlockState(getLevel(), getBlockPos(), getBlockState().setValue(CrimschistMechanicalBatteryBlock.LEVEL, getExpectedEnergyDisplayLevel()));
        }

        if (--saveTimer <= 0) {
            saveTimer = SAVE_INTERVAL;
            setChanged();
        }
    }

    private int getCurrentEnergyDisplayLevel(){
        return getBlockState().getValue(CrimschistMechanicalBatteryBlock.LEVEL);
    }

    private int getExpectedEnergyDisplayLevel(){
        return Mth.clamp((int)((getEnergyPercent() - 0.1) / 0.2), 0, 4);
    }

    protected void tickCharge() {
        if (energy >= ENERGY_CAPACITY)
            return;
        if (!hasNetwork() || capacity <= 0)
            return;

        float available = capacity * 0.9f - stress;
        if (available <= 0)
            return;

        float speed = Math.abs(getSpeed());
        if (speed <= 0)
            return;

        int chargingBatteries = countChargingBatteries();
        double gain = (double) available * (speed / CHARGE_REFERENCE_SPEED) / TICKS_PER_MINUTE / chargingBatteries;
        energy = Math.min(ENERGY_CAPACITY, energy + gain);
    }

    protected void tickDischarge() {
        if (energy <= 0)
            return;
        if (!hasNetwork() || Math.abs(getTheoreticalSpeed()) <= 0)
            return;

        double drain = getDischargeMode().providedStress / (double) TICKS_PER_MINUTE;
        energy = Math.max(0, energy - drain);
    }

    protected int countChargingBatteries() {
        KineticNetwork network = getOrCreateNetwork();
        if (network == null)
            return 1;

        int count = 0;
        for (KineticBlockEntity member : network.members.keySet()) {
            if (member instanceof CrimschistMechanicalBatteryBlockEntity battery && !battery.isDischarging()
                    && battery.energy < ENERGY_CAPACITY)
                count++;
        }
        return Math.max(count, 1);
    }

    /**
     * Adds or removes this battery's stress contribution whenever its state, speed or stored energy crosses
     * the boundary where it can actually provide stress.
     */
    protected void refreshCapacity() {
        if (level == null || level.isClientSide || !hasNetwork())
            return;

        KineticNetwork network = getOrCreateNetwork();
        if (network == null)
            return;

        if (isSource()) {
            float provided = calculateAddedStressCapacity();
            Float current = network.sources.get(this);
            if (!contributingCapacity || current == null || current != provided) {
                notifyStressCapacityChange(provided);
                contributingCapacity = true;
            }
            return;
        }

        this.lastCapacityProvided = 0;
        if (network.sources.remove(this) != null)
            network.updateCapacity();
        contributingCapacity = false;
    }

    /**
     * The redstone state decides between charging (unpowered) and discharging (powered).
     */
    public boolean isDischarging() {
        BlockState state = getBlockState();
        return state.hasProperty(CrimschistMechanicalBatteryBlock.POWERED)
                && state.getValue(CrimschistMechanicalBatteryBlock.POWERED);
    }

    public DischargeMode getDischargeMode() {
        return dischargeMode.get();
    }

    public double getEnergy() {
        return energy;
    }

    public double getEnergyPercent() {
        return energy / ENERGY_CAPACITY;
    }

    @Override
    public boolean isSource() {
        return isDischarging() && energy > 0 && Math.abs(getTheoreticalSpeed()) > 0;
    }

    @Override
    public float getGeneratedSpeed() {
        return isSource() ? VIRTUAL_STRESS_SPEED : 0;
    }

    @Override
    public float calculateAddedStressCapacity() {
        float provided = isSource() ? getDischargeMode().providedStress : 0;
        this.lastCapacityProvided = provided;
        return provided;
    }

    @Override
    public float calculateStressApplied() {
        this.lastStressApplied = 0;
        return 0;
    }

    @Override
    public void onSpeedChanged(float previousSpeed) {
        super.onSpeedChanged(previousSpeed);
        refreshCapacity();
    }

    @Override
    protected void write(CompoundTag compound, HolderLookup.Provider registries, boolean clientPacket) {
        compound.putDouble("Energy", energy);
        super.write(compound, registries, clientPacket);
    }

    @Override
    protected void read(CompoundTag compound, HolderLookup.Provider registries, boolean clientPacket) {
        super.read(compound, registries, clientPacket);
        energy = compound.getDouble("Energy");
    }

    @Override
    public void remove() {
        if (level != null && !level.isClientSide && hasNetwork()) {
            KineticNetwork network = getOrCreateNetwork();
            if (network != null && network.sources.remove(this) != null)
                network.updateCapacity();
        }
        this.lastCapacityProvided = 0;
        contributingCapacity = false;
        super.remove();
    }

    @Override
    public boolean addToGoggleTooltip(List<Component> tooltip, boolean isPlayerSneaking) {
        super.addToGoggleTooltip(tooltip, isPlayerSneaking);
        CreateLang.translate("gui.goggles.generator_stats")
                .forGoggles(tooltip);
        MyLang.builder().translate("tooltip.battery.storedStress")
                .style(ChatFormatting.GRAY)
                .forGoggles(tooltip);
        MyLang.builder().text(LangNumberFormat.format(getEnergy())).translate("generic.unit.storedStress")
                .style(ChatFormatting.AQUA)
                .forGoggles(tooltip, 1);
        return true;
    }

    public enum DischargeMode implements INamedIconOptions {
        EFFICIENT(CAAllIcons.I_DISCHARGE_EFFICIENT, "create_andertech.mechanical_battery.discharge_mode.efficient", 147456f),
        BALANCED(CAAllIcons.I_DISCHARGE_BALANCE, "create_andertech.mechanical_battery.discharge_mode.balanced", 1474560f),
        PERFORMANCE(CAAllIcons.I_DISCHARGE_PERFORMANCE, "create_andertech.mechanical_battery.discharge_mode.performance", 2949120f)
        ;
        private final CAAllIcons icon;
        private final String translationKey;
        private final float providedStress;

        DischargeMode(CAAllIcons icon, String translationKey, float providedStress) {
            this.icon = icon;
            this.translationKey = translationKey;
            this.providedStress = providedStress;
        }

        @Override
        public CAAllIcons getIcon() {
            return icon;
        }

        @Override
        public String getTranslationKey() {
            return translationKey;
        }

        public float getProvidedStress() {
            return providedStress;
        }
    }
}
