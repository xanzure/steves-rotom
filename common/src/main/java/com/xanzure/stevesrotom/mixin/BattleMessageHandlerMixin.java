package com.xanzure.stevesrotom.mixin;

import com.cobblemon.mod.common.client.net.battle.BattleMessageHandler;
import com.cobblemon.mod.common.net.messages.client.battle.BattleMessagePacket;
import com.xanzure.stevesrotom.battle.BattleRecorder;
import com.xanzure.stevesrotom.battle.BattleScout;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Feeds battle log lines to {@link BattleScout}, which works out from them what has
 * been used, revealed and set up.
 * <p>
 * Hooked here rather than on the message queue because the packet still carries
 * {@link Component}s at this point. By the time the queue sees them they have been
 * split into {@code FormattedCharSequence} glyph runs, which are far harder to
 * read back as text.
 */
@Mixin(BattleMessageHandler.class)
public abstract class BattleMessageHandlerMixin {

    @Inject(method = "handle", at = @At("HEAD"))
    private void stevesrotom$scout(BattleMessagePacket packet, Minecraft client, CallbackInfo ci) {
        for (Component message : packet.getMessages()) {
            try {
                String text = message.getString();
                BattleScout.INSTANCE.observe(message);
                // Also logged, so what actually happened sits next to what was predicted.
                BattleRecorder.INSTANCE.recordEvent(text);
            } catch (Exception ignored) {
                // Scouting is best-effort; never break the battle log over it.
            }
        }
    }
}
