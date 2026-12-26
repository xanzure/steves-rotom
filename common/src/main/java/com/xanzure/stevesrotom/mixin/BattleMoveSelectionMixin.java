package com.xanzure.stevesrotom.mixin;

import com.cobblemon.mod.common.client.gui.battle.subscreen.BattleMoveSelection;
import com.xanzure.stevesrotom.battle.BattleAssistRenderer;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Draws the battle assistant on top of Cobblemon's move selection.
 * <p>
 * The move menu is a {@code Screen}, not the battle HUD, so a normal
 * overlay hook does not fire here and this needs its own injection.
 */
@Mixin(BattleMoveSelection.class)
public abstract class BattleMoveSelectionMixin {

    @Inject(method = "renderWidget", at = @At("TAIL"))
    private void stevesrotom$renderAssist(GuiGraphics context, int mouseX, int mouseY, float delta, CallbackInfo ci) {
        BattleAssistRenderer.INSTANCE.render(context, (BattleMoveSelection) (Object) this, mouseX, mouseY);
    }
}
