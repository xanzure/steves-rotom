package com.xanzure.stevesrotom.mixin;

import com.cobblemon.mod.common.client.gui.battle.BattleGUI;
import com.xanzure.stevesrotom.client.RotomGui;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Puts Rotom inside Cobblemon's battle screen, so he is hidden and shown with it. */
@Mixin(BattleGUI.class)
public abstract class BattleGUIMixin {

    @Shadow private float opacity;

    @Inject(method = "render", at = @At("TAIL"))
    private void stevesrotom$render(GuiGraphics context, int mouseX, int mouseY, float delta, CallbackInfo ci) {
        RotomGui.INSTANCE.render(context, Math.min(1F, opacity));
    }

    @Inject(method = "mouseClicked", at = @At("HEAD"), cancellable = true)
    private void stevesrotom$click(double mouseX, double mouseY, int button, CallbackInfoReturnable<Boolean> cir) {
        if (RotomGui.INSTANCE.click(mouseX, mouseY, button)) cir.setReturnValue(true);
    }

    @Inject(method = "mouseDragged", at = @At("HEAD"), cancellable = true)
    private void stevesrotom$drag(double mouseX, double mouseY, int button, double deltaX, double deltaY, CallbackInfoReturnable<Boolean> cir) {
        if (RotomGui.INSTANCE.drag(mouseX, mouseY)) cir.setReturnValue(true);
    }
}
