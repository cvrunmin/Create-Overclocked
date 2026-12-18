package io.github.cvrunmin.create_andertech.content.kinetics.battery;

import com.simibubi.create.content.kinetics.KineticNetwork;
import com.simibubi.create.content.kinetics.base.GeneratingKineticBlockEntity;
import com.simibubi.create.content.kinetics.base.IRotate;
import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import com.simibubi.create.foundation.blockEntity.behaviour.BlockEntityBehaviour;
import com.simibubi.create.foundation.blockEntity.behaviour.ValueBoxTransform;
import com.simibubi.create.foundation.blockEntity.behaviour.scrollValue.INamedIconOptions;
import com.simibubi.create.foundation.blockEntity.behaviour.scrollValue.ScrollOptionBehaviour;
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
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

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
    private int sendTimer;
    private boolean changesWaitingForSending;

    /**
     * Position of the battery that owns the activation of this battery's group. Every active battery
     * records the source here, including the source itself. {@code null} means the group is inactive.
     */
    @Nullable
    private BlockPos activationSource;

    /**
     * Positions of the other group members that currently receive a redstone signal. Only maintained
     * and used by the source battery; these are the candidates for the next source.
     */
    private final Set<BlockPos> signaledMembers = new HashSet<>();

    /** Last observed redstone state of this position, used for edge detection. */
    private boolean lastSignal;

    /** Suppresses the local POWERED write while a wrench rotation is being prepared. */
    private boolean suppressPoweredSync;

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
        if (level == null || level.isClientSide)
            return;

        if (activationSource != null && !isInSameChunk(activationSource)) {
            // Groups never cross chunk borders; drop legacy records from another chunk.
            activationSource = null;
            signaledMembers.clear();
        }
        signaledMembers.removeIf(pos -> !isInSameChunk(pos));

        boolean signal = level.hasNeighborSignal(worldPosition);
        boolean signalChanged = signal != lastSignal;
        lastSignal = signal;

        if (signalChanged) {
            if (signal)
                onSignalAcquired();
            else
                onSignalLost();
        } else if (activationSource == null) {
            CrimschistMechanicalBatteryBlockEntity active = findActiveMember();
            if (active != null)
                joinActiveGroup(active, signal);
            else if (signal)
                becomeGroupSource();
        } else if (!isGroupSource() && signal) {
            // The group is already active and this member already receives a signal.
            CrimschistMechanicalBatteryBlockEntity source = getGroupSourceEntity();
            if (source != null && source.isGroupSource()) {
                source.signaledMembers.add(worldPosition);
                source.setChanged();
            } else {
                becomeGroupSource();
            }
        }

        syncPoweredState();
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
        if (getCurrentEnergyDisplayLevel() != getExpectedEnergyDisplayLevel()) {
            switchToBlockState(getLevel(), getBlockPos(), getBlockState().setValue(CrimschistMechanicalBatteryBlock.LEVEL, getExpectedEnergyDisplayLevel()));
            sendData();
        }

        if (--sendTimer <= 0) {
            sendTimer = SAVE_INTERVAL;
            if(changesWaitingForSending){
                sendData();
            }
        }
    }

    public void markDirty(){
        changesWaitingForSending = true;
    }

    @Override
    public void sendData() {
        super.sendData();
        changesWaitingForSending = false;
    }

    /**
     * Called by the block's {@code neighborChanged}. No per-tick polling is needed: redstone changes
     * always produce a neighbour update on the receiving block.
     */
    public void onNeighborChanged() {
        if (level == null || level.isClientSide)
            return;

        boolean signal = level.hasNeighborSignal(worldPosition);
        if (signal == lastSignal)
            return;

        lastSignal = signal;
        setChanged();
        if (signal)
            onSignalAcquired();
        else
            onSignalLost();
        syncPoweredState();
    }

    /**
     * Step 1: the group is inactive, so this battery becomes the source and every other battery in
     * the group records this position.
     *
     * <p>Step 2: the group is already active, so this battery records itself in the source.</p>
     */
    private void onSignalAcquired() {
        if (activationSource == null) {
            CrimschistMechanicalBatteryBlockEntity active = findActiveMember();
            if (active != null)
                joinActiveGroup(active, true);
            else
                becomeGroupSource();
            return;
        }

        if (isGroupSource())
            return;

        CrimschistMechanicalBatteryBlockEntity source = getGroupSourceEntity();
        if (source == null) {
            // The recorded source is gone; take over the group instead of losing the activation.
            becomeGroupSource();
            return;
        }
        source.signaledMembers.add(worldPosition);
        source.setChanged();
    }

    private void onSignalLost() {
        if (activationSource == null)
            return;

        if (isGroupSource()) {
            List<CrimschistMechanicalBatteryBlockEntity> group = collectGroup();
            Set<BlockPos> records = new HashSet<>(signaledMembers);
            records.retainAll(positionsOf(group));
            BlockPos nextSource = pickSignaledMember(records);
            if (nextSource == null)
                deactivateMembers(group);
            else
                handOffTo(nextSource, group, records);
            signaledMembers.clear();
            return;
        }

        CrimschistMechanicalBatteryBlockEntity source = getGroupSourceEntity();
        if (source != null) {
            source.signaledMembers.remove(worldPosition);
            source.setChanged();
        }
    }

    /**
     * Picks one recorded member that still has a redstone signal and removes checked records on the way.
     * The returned position has already been removed from {@code records}.
     */
    @Nullable
    private BlockPos pickSignaledMember(Set<BlockPos> records) {
        Iterator<BlockPos> iterator = records.iterator();
        while (iterator.hasNext()) {
            BlockPos pos = iterator.next();
            iterator.remove();
            if (!isInSameChunk(pos))
                continue;
            if (!(level.getBlockEntity(pos) instanceof CrimschistMechanicalBatteryBlockEntity battery))
                continue;
            if (battery.activationSource == null || !battery.activationSource.equals(worldPosition))
                continue;
            if (!level.hasNeighborSignal(pos))
                continue;
            return pos;
        }
        return null;
    }

    private void becomeGroupSource() {
        Direction.Axis axis = getCurrentAxis();
        if (axis != null)
            becomeGroupSource(axis);
    }

    private void becomeGroupSource(Direction.Axis axis) {
        setGroupSource(collectGroup(axis), this);
    }

    /**
     * Makes {@code source} the activation source of all given members and records their current
     * signal receivers.
     */
    private void setGroupSource(List<CrimschistMechanicalBatteryBlockEntity> group,
                                CrimschistMechanicalBatteryBlockEntity source) {
        BlockPos sourcePos = source.worldPosition;
        for (CrimschistMechanicalBatteryBlockEntity battery : group) {
            battery.activationSource = sourcePos;
            battery.signaledMembers.clear();
            battery.setChanged();
        }

        source.signaledMembers.clear();
        for (CrimschistMechanicalBatteryBlockEntity battery : group) {
            if (battery != source && level.hasNeighborSignal(battery.worldPosition))
                source.signaledMembers.add(battery.worldPosition);
            battery.syncPoweredState();
        }
        source.setChanged();
    }

    private void joinActiveGroup(CrimschistMechanicalBatteryBlockEntity activeMember, boolean hasSignal) {
        CrimschistMechanicalBatteryBlockEntity source = activeMember.getGroupSourceEntity();
        if (source == null || !source.isGroupSource()) {
            if (hasSignal)
                becomeGroupSource();
            else
                normalizeGroup(collectGroup());
            return;
        }

        Direction.Axis axis = getCurrentAxis();
        if (axis == null) {
            if (hasSignal)
                becomeGroupSource();
            return;
        }

        List<CrimschistMechanicalBatteryBlockEntity> group = collectGroup(axis);
        boolean sourceInGroup = false;
        for (CrimschistMechanicalBatteryBlockEntity member : group) {
            if (member.worldPosition.equals(source.worldPosition)) {
                sourceInGroup = true;
                break;
            }
        }
        if (sourceInGroup)
            setGroupSource(group, source);
        else
            normalizeGroup(group);
    }

    /**
     * Rebuilds activation for a freshly merged contiguous group: elect a signaled member, or
     * deactivate the whole group if nobody receives redstone.
     */
    private void normalizeGroup(List<CrimschistMechanicalBatteryBlockEntity> group) {
        if (level == null || level.isClientSide || group.isEmpty())
            return;
        CrimschistMechanicalBatteryBlockEntity signaled = null;
        for (CrimschistMechanicalBatteryBlockEntity member : group) {
            if (level.hasNeighborSignal(member.worldPosition)) {
                signaled = member;
                break;
            }
        }
        if (signaled != null)
            setGroupSource(group, signaled);
        else
            deactivateMembers(group);
    }

    /**
     * Moves the source from this battery to {@code newSourcePos} and retargets every given member.
     */
    private void handOffTo(BlockPos newSourcePos, List<CrimschistMechanicalBatteryBlockEntity> members,
                           Set<BlockPos> remainingSignals) {
        if (!(level.getBlockEntity(newSourcePos) instanceof CrimschistMechanicalBatteryBlockEntity newSource)) {
            deactivateMembers(members);
            return;
        }

        Set<BlockPos> remaining = new HashSet<>(remainingSignals);
        remaining.retainAll(positionsOf(members));
        remaining.remove(newSourcePos);
        remaining.remove(worldPosition);

        for (CrimschistMechanicalBatteryBlockEntity member : members) {
            member.activationSource = newSourcePos;
            member.signaledMembers.clear();
            member.setChanged();
        }

        newSource.activationSource = newSourcePos;
        newSource.signaledMembers.clear();
        newSource.signaledMembers.addAll(remaining);
        newSource.setChanged();

        for (CrimschistMechanicalBatteryBlockEntity member : members)
            member.syncPoweredState();
        newSource.syncPoweredState();
    }

    private void deactivateMembers(List<CrimschistMechanicalBatteryBlockEntity> members) {
        for (CrimschistMechanicalBatteryBlockEntity member : members) {
            member.activationSource = null;
            member.signaledMembers.clear();
            member.syncPoweredState();
            member.setChanged();
        }
    }

    /**
     * Removes this battery from its old group and re-evaluates the resulting axial segments. Removing a
     * non-source in the middle can split the group; the segment that no longer contains the old source
     * must elect its own source or deactivate immediately.
     */
    private void leaveActiveGroup(Direction.Axis axis) {
        if (activationSource == null)
            return;

        if (isGroupSource()) {
            distributeRemainingSegments(axis);
        } else {
            BlockPos oldSourcePos = activationSource;
            CrimschistMechanicalBatteryBlockEntity source = getGroupSourceEntity();
            if (source != null) {
                source.signaledMembers.remove(worldPosition);
                source.setChanged();
            }
            redistributeOrphanSegments(oldSourcePos, axis);
            if (source != null)
                pruneSignaledMembers(source, oldSourcePos);
        }

        activationSource = null;
        signaledMembers.clear();
    }

    /**
     * Each axial segment around this position that does not contain the old source becomes its own
     * group: elect a signaled member, or deactivate if nobody receives redstone.
     */
    private void redistributeOrphanSegments(BlockPos oldSourcePos, Direction.Axis axis) {
        if (level == null || level.isClientSide)
            return;

        for (List<CrimschistMechanicalBatteryBlockEntity> segment : collectGroupSegments(axis)) {
            boolean containsOldSource = false;
            CrimschistMechanicalBatteryBlockEntity signaled = null;
            for (CrimschistMechanicalBatteryBlockEntity battery : segment) {
                if (battery.worldPosition.equals(oldSourcePos))
                    containsOldSource = true;
                if (signaled == null && level.hasNeighborSignal(battery.worldPosition))
                    signaled = battery;
            }
            if (containsOldSource)
                continue;

            if (signaled != null)
                setGroupSource(segment, signaled);
            else
                deactivateMembers(segment);
        }
    }

    private void pruneSignaledMembers(CrimschistMechanicalBatteryBlockEntity source, BlockPos oldSourcePos) {
        if (level == null)
            return;
        source.signaledMembers.removeIf(pos -> {
            if (pos.equals(worldPosition))
                return true;
            if (!(level.getBlockEntity(pos) instanceof CrimschistMechanicalBatteryBlockEntity battery))
                return true;
            if (battery.activationSource == null || !battery.activationSource.equals(oldSourcePos))
                return true;
            return !level.hasNeighborSignal(pos);
        });
        source.setChanged();
    }

    /**
     * Called from the block's {@code updateAfterWrenched}, before the new state is applied. The old
     * group is split/settled along the old axis, then this battery joins or forms a group along the
     * new axis. The returned state carries the resulting POWERED value.
     */
    public BlockState onWrenchedRotation(BlockState newState) {
        if (level == null || level.isClientSide
                || !newState.hasProperty(CrimschistMechanicalBatteryBlock.AXIS))
            return newState;

        Direction.Axis oldAxis = getCurrentAxis();
        Direction.Axis newAxis = newState.getValue(CrimschistMechanicalBatteryBlock.AXIS);
        if (oldAxis == null || oldAxis == newAxis)
            return newState;

        suppressPoweredSync = true;
        try {
            leaveActiveGroup(oldAxis);

            CrimschistMechanicalBatteryBlockEntity active = findActiveMember(newAxis);
            boolean signal = level.hasNeighborSignal(worldPosition);
            if (active != null)
                joinActiveGroup(active, signal);
            else if (signal)
                becomeGroupSource(newAxis);

            return newState.setValue(CrimschistMechanicalBatteryBlock.POWERED, activationSource != null);
        } finally {
            suppressPoweredSync = false;
        }
    }

    @Nullable
    private CrimschistMechanicalBatteryBlockEntity findActiveMember() {
        Direction.Axis axis = getCurrentAxis();
        return axis == null ? null : findActiveMember(axis);
    }

    @Nullable
    private CrimschistMechanicalBatteryBlockEntity findActiveMember(Direction.Axis axis) {
        if (level == null)
            return null;

        for (Direction direction : axisDirections(axis)) {
            BlockPos pos = worldPosition.relative(direction);
            if (!isInSameChunk(pos) || !level.isLoaded(pos))
                continue;
            BlockState neighborState = level.getBlockState(pos);
            if (!(neighborState.getBlock() instanceof CrimschistMechanicalBatteryBlock))
                continue;
            if (neighborState.getValue(CrimschistMechanicalBatteryBlock.AXIS) != axis)
                continue;
            if (level.getBlockEntity(pos) instanceof CrimschistMechanicalBatteryBlockEntity battery
                    && battery.activationSource != null)
                return battery;
        }
        return null;
    }

    private List<CrimschistMechanicalBatteryBlockEntity> collectGroup() {
        Direction.Axis axis = getCurrentAxis();
        return axis == null ? new ArrayList<>() : collectGroup(axis);
    }

    private List<CrimschistMechanicalBatteryBlockEntity> collectGroup(Direction.Axis axis) {
        List<CrimschistMechanicalBatteryBlockEntity> group = new ArrayList<>();
        if (level == null)
            return group;

        group.add(this);
        for (List<CrimschistMechanicalBatteryBlockEntity> segment : collectGroupSegments(axis))
            group.addAll(segment);
        return group;
    }

    @Nullable
    private Direction.Axis getCurrentAxis() {
        BlockState state = getBlockState();
        return state.hasProperty(CrimschistMechanicalBatteryBlock.AXIS)
                ? state.getValue(CrimschistMechanicalBatteryBlock.AXIS)
                : null;
    }

    /**
     * Splits the (former) group next to this position into its two axial segments. Used when this
     * battery leaves the group by being removed or rotated, because the two sides may no longer
     * be connected through this position.
     */
    private List<List<CrimschistMechanicalBatteryBlockEntity>> collectGroupSegments(Direction.Axis axis) {
        List<List<CrimschistMechanicalBatteryBlockEntity>> segments = new ArrayList<>();
        if (level == null)
            return segments;

        for (Direction direction : axisDirections(axis)) {
            List<CrimschistMechanicalBatteryBlockEntity> segment = new ArrayList<>();
            BlockPos pos = worldPosition.relative(direction);
            while (level.isLoaded(pos) && isInSameChunk(pos)) {
                BlockState state = level.getBlockState(pos);
                if (!(state.getBlock() instanceof CrimschistMechanicalBatteryBlock))
                    break;
                if (state.getValue(CrimschistMechanicalBatteryBlock.AXIS) != axis)
                    break;
                if (level.getBlockEntity(pos) instanceof CrimschistMechanicalBatteryBlockEntity battery)
                    segment.add(battery);
                pos = pos.relative(direction);
            }
            if (!segment.isEmpty())
                segments.add(segment);
        }
        return segments;
    }

    private void distributeRemainingSegments(Direction.Axis axis) {
        for (List<CrimschistMechanicalBatteryBlockEntity> segment : collectGroupSegments(axis)) {
            Set<BlockPos> records = new HashSet<>(signaledMembers);
            records.retainAll(positionsOf(segment));
            BlockPos nextSource = pickSignaledMember(records);
            if (nextSource == null)
                deactivateMembers(segment);
            else
                handOffTo(nextSource, segment, records);
        }
    }

    private static Set<BlockPos> positionsOf(List<CrimschistMechanicalBatteryBlockEntity> members) {
        Set<BlockPos> positions = new HashSet<>();
        for (CrimschistMechanicalBatteryBlockEntity member : members)
            positions.add(member.worldPosition);
        return positions;
    }

    private static Direction[] axisDirections(Direction.Axis axis) {
        return new Direction[]{
                Direction.fromAxisAndDirection(axis, Direction.AxisDirection.POSITIVE),
                Direction.fromAxisAndDirection(axis, Direction.AxisDirection.NEGATIVE)
        };
    }

    @Nullable
    private CrimschistMechanicalBatteryBlockEntity getGroupSourceEntity() {
        if (activationSource == null)
            return null;
        if (activationSource.equals(worldPosition))
            return this;
        if (level == null || !isInSameChunk(activationSource) || !level.isLoaded(activationSource))
            return null;
        return level.getBlockEntity(activationSource) instanceof CrimschistMechanicalBatteryBlockEntity source ? source : null;
    }

    private boolean isInSameChunk(BlockPos targetPos) {
        return ChunkPos.asLong(targetPos) == ChunkPos.asLong(worldPosition);
    }

    public boolean isGroupSource() {
        return activationSource != null && activationSource.equals(worldPosition);
    }

    private void syncPoweredState() {
        if (level == null || level.isClientSide || suppressPoweredSync)
            return;
        BlockState state = getBlockState();
        if (!state.hasProperty(CrimschistMechanicalBatteryBlock.POWERED))
            return;
        boolean active = activationSource != null;
        if (state.getValue(CrimschistMechanicalBatteryBlock.POWERED) != active) {
            level.setBlock(worldPosition, state.setValue(CrimschistMechanicalBatteryBlock.POWERED, active), Block.UPDATE_CLIENTS);
            sendData();
        }
    }

    public void updateGeneratedRotation() {

    }

    private int getCurrentEnergyDisplayLevel() {
        return getBlockState().getValue(CrimschistMechanicalBatteryBlock.LEVEL);
    }

    private int getExpectedEnergyDisplayLevel() {
        return Mth.clamp((int) ((getEnergyPercent() - 0.1) / 0.2), 0, 4);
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
        markDirty();
    }

    protected void tickDischarge() {
        if (energy <= 0)
            return;
        if (!hasNetwork() || Math.abs(getTheoreticalSpeed()) <= 0)
            return;

        double drain = getDischargeMode().providedStress / (double) TICKS_PER_MINUTE;
        energy = Math.max(0, energy - drain);
        markDirty();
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
     * The recorded activation source decides between charging (inactive) and discharging (active).
     * On the client the synced {@link CrimschistMechanicalBatteryBlock#POWERED} state is used instead.
     */
    public boolean isDischarging() {
        if (level != null && level.isClientSide) {
            BlockState state = getBlockState();
            return state.hasProperty(CrimschistMechanicalBatteryBlock.POWERED)
                    && state.getValue(CrimschistMechanicalBatteryBlock.POWERED);
        }
        return activationSource != null;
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
        compound.putBoolean("LastSignal", lastSignal);
        if (activationSource != null)
            compound.putLong("ActivationSource", activationSource.asLong());
        if (!signaledMembers.isEmpty()) {
            long[] positions = new long[signaledMembers.size()];
            int index = 0;
            for (BlockPos pos : signaledMembers)
                positions[index++] = pos.asLong();
            compound.putLongArray("SignaledMembers", positions);
        }
        super.write(compound, registries, clientPacket);
    }

    @Override
    protected void read(CompoundTag compound, HolderLookup.Provider registries, boolean clientPacket) {
        super.read(compound, registries, clientPacket);
        energy = compound.getDouble("Energy");
        lastSignal = compound.getBoolean("LastSignal");
        activationSource = compound.contains("ActivationSource") ? BlockPos.of(compound.getLong("ActivationSource")) : null;
        signaledMembers.clear();
        for (long position : compound.getLongArray("SignaledMembers"))
            signaledMembers.add(BlockPos.of(position));
    }

    @Override
    public void remove() {
        if (level != null && !level.isClientSide && activationSource != null) {
            Direction.Axis axis = getCurrentAxis();
            if (axis != null)
                leaveActiveGroup(axis);
            else {
                activationSource = null;
                signaledMembers.clear();
            }
        }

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
