package com.xanzure.stevesrotom.client

import com.mojang.blaze3d.platform.InputConstants
import com.xanzure.stevesrotom.battle.RotomBrain
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component

/** Unbound by default, because Cobblemon packs have few free keys. Hiding Rotom needs one to bring him back. */
object RotomKeyMappings {
    private const val CATEGORY = "key.categories.stevesrotom"

    private val TOGGLE_BATTLE_ASSIST = unbound("key.stevesrotom.toggle_battle_assist")
    private val EXPORT_TEAM = unbound("key.stevesrotom.export_team")

    private val TOGGLE_AUTOBATTLER = unbound("key.stevesrotom.toggle_autobattler")

    val HIDE = KeyMapping("key.stevesrotom.hide", InputConstants.Type.KEYSYM, InputConstants.KEY_H, CATEGORY)

    val all = listOf(HIDE, TOGGLE_AUTOBATTLER, TOGGLE_BATTLE_ASSIST, EXPORT_TEAM)

    private val down = HashSet<KeyMapping>()

    /** Key presses don't reach key mappings while a screen is open, and the battle menu is one. */
    fun pollInBattle() {
        if (pressed(HIDE)) RotomGui.toggleHidden()
        if (pressed(TOGGLE_AUTOBATTLER)) RotomGui.toggleAutobattler()
        if (pressed(TOGGLE_BATTLE_ASSIST)) RotomGui.toggleNumbers()
    }

    private fun pressed(mapping: KeyMapping): Boolean {
        val key = InputConstants.getKey(mapping.saveString())
        val isDown = key.type == InputConstants.Type.KEYSYM && key != InputConstants.UNKNOWN &&
            InputConstants.isKeyDown(Minecraft.getInstance().window.window, key.value)
        return if (isDown) down.add(mapping) else { down.remove(mapping); false }
    }

    private fun unbound(name: String) =
        KeyMapping(name, InputConstants.Type.KEYSYM, InputConstants.UNKNOWN.value, CATEGORY)

    fun onClientTick(client: Minecraft) {
        if (client.player == null) return
        while (TOGGLE_BATTLE_ASSIST.consumeClick()) toggleBattleAssist(client)
        while (EXPORT_TEAM.consumeClick()) exportTeam(client)
        while (TOGGLE_AUTOBATTLER.consumeClick()) {
            RotomGui.toggleAutobattler()
            client.player?.displayClientMessage(Component.literal("Autobattler ${if (RotomBrain.autobattle) "on" else "off"}"), true)
        }
        RotomBrain.tick()
        RotomGui.tick()
    }

    private fun toggleBattleAssist(client: Minecraft) {
        RotomGui.toggleNumbers()
        val state = if (RotomSettings.current.numbers) "on" else "off"
        client.player?.displayClientMessage(Component.literal("Battle numbers $state"), true)
    }

    private fun exportTeam(client: Minecraft) {
        val file = TeamExporter.export()
        val message = if (file != null) {
            Component.literal("Exported party + PC to ${file.path}")
        } else {
            Component.literal("Nothing to export (no Pokemon synced yet — open your PC once for full boxes)")
        }
        client.player?.displayClientMessage(message, false)
    }
}
