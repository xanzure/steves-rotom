package com.xanzure.stevesrotom.mixin;

import com.cobblemon.mod.common.client.net.battle.BattleHealthChangeHandler;
import com.cobblemon.mod.common.net.messages.client.battle.BattleHealthChangePacket;
import com.xanzure.stevesrotom.battle.BattleScout;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Reports every change in HP as it is announced. The health bar itself is animated,
 * so reading it would mix one hit up with the next.
 */
@Mixin(BattleHealthChangeHandler.class)
public abstract class BattleHealthChangeHandlerMixin {

    @Inject(method = "handle", at = @At("HEAD"))
    private void stevesrotom$health(BattleHealthChangePacket packet, Minecraft client, CallbackInfo ci) {
        try {
            BattleScout.INSTANCE.observeHealth(packet.getPnx(), packet.getNewHealth());
        } catch (Exception ignored) {
            // Scouting is best-effort; never break the battle over it.
        }
    }
}
