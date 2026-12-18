package io.github.cvrunmin.create_andertech.content.kinetics.battery;

import com.simibubi.create.content.kinetics.base.RotatedPillarKineticBlock;
import com.simibubi.create.foundation.block.IBE;
import io.github.cvrunmin.create_andertech.index.AllBlockEntityTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;

/**
 * Crimschist-grade kinetic stress battery.
 *
 * <p>Batteries that are adjacent along their rotation axis and share the same axis form one group.
 * If any battery of a group receives a redstone signal, every battery of that group is activated
 * (i.e. switched into discharge mode). Group activation and the source hand-off live in the block
 * entity; the {@link #POWERED} property mirrors the resulting active state for models and rendering.</p>
 */
public class CrimschistMechanicalBatteryBlock extends RotatedPillarKineticBlock
        implements IBE<CrimschistMechanicalBatteryBlockEntity> {

    public static final BooleanProperty POWERED = BlockStateProperties.POWERED;
    public static final IntegerProperty LEVEL = IntegerProperty.create("level", 0, 4);

    public CrimschistMechanicalBatteryBlock(Properties properties) {
        super(properties);
        registerDefaultState(defaultBlockState().setValue(POWERED, false).setValue(LEVEL, 0));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        super.createBlockStateDefinition(builder);
        builder.add(POWERED, LEVEL);
    }

    @Override
    public Direction.Axis getRotationAxis(BlockState state) {
        return state.getValue(AXIS);
    }

    @Override
    public boolean hasShaftTowards(LevelReader world, BlockPos pos, BlockState state, Direction face) {
        return face.getAxis() == state.getValue(AXIS);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return super.getStateForPlacement(context)
                .setValue(POWERED, context.getLevel().hasNeighborSignal(context.getClickedPos()));
    }

    @Override
    public void neighborChanged(BlockState state, Level level, BlockPos pos, Block neighborBlock,
                                BlockPos neighborPos, boolean isMoving) {
        if (level.isClientSide)
            return;
        withBlockEntityDo(level, pos, CrimschistMechanicalBatteryBlockEntity::onNeighborChanged);
    }

    @Override
    public BlockState updateAfterWrenched(BlockState newState, UseOnContext context) {
        BlockState result = super.updateAfterWrenched(newState, context);
        if (context.getLevel().isClientSide)
            return result;
        if (context.getLevel().getBlockEntity(context.getClickedPos()) instanceof CrimschistMechanicalBatteryBlockEntity battery)
            return battery.onWrenchedRotation(result);
        return result;
    }

    @Override
    public Class<CrimschistMechanicalBatteryBlockEntity> getBlockEntityClass() {
        return CrimschistMechanicalBatteryBlockEntity.class;
    }

    @Override
    public BlockEntityType<? extends CrimschistMechanicalBatteryBlockEntity> getBlockEntityType() {
        return AllBlockEntityTypes.MECHANICAL_BATTERY.get();
    }
}
