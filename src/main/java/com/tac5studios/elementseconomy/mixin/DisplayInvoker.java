package com.tac5studios.elementseconomy.mixin;

import com.mojang.math.Transformation;
import net.minecraft.world.entity.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Display.class)
public interface DisplayInvoker {
    @Invoker("setBillboardConstraints")
    void elementsEconomy$billboard(Display.BillboardConstraints value);

    @Invoker("setViewRange")
    void elementsEconomy$viewRange(float value);

    @Invoker("setTransformation")
    void elementsEconomy$transform(Transformation value);
}
