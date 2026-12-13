package io.github.cvrunmin.create_andertech.content.kinetics.battery;

import com.simibubi.create.content.kinetics.base.KineticBlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.world.level.block.state.BlockState;

public class CrimschistMechanicalBatteryRenderer extends KineticBlockEntityRenderer<CrimschistMechanicalBatteryBlockEntity> {
    public CrimschistMechanicalBatteryRenderer(BlockEntityRendererProvider.Context context) {
        super(context);
    }

    @Override
    protected BlockState getRenderedBlockState(CrimschistMechanicalBatteryBlockEntity be) {
        return shaft(getRotationAxisOf(be));
    }
}
