package com.tac5studios.elementseconomy.mixin;

import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Display.TextDisplay.class)
public interface TextDisplayInvoker {
    @Invoker("setText")
    void elementsEconomy$text(Component value);

    @Invoker("setLineWidth")
    void elementsEconomy$lineWidth(int value);

    @Invoker("setBackgroundColor")
    void elementsEconomy$background(int value);

    @Invoker("setFlags")
    void elementsEconomy$flags(byte value);
}
