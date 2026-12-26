package com.xanzure.stevesrotom.client

import com.mojang.blaze3d.platform.InputConstants
import com.xanzure.stevesrotom.battle.BattleAssistRenderer
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component

/** Every action is unbound by default; Cobblemon packs have few free keys. */
object RotomKeyMappings {
    private const val CATEGORY = "key.categories.stevesrotom"

    private val TOGGLE_BATTLE_ASSIST = unbound("key.stevesrotom.toggle_battle_assist")
    private val EXPORT_TEAM = unbound("key.stevesrotom.export_team")

    val all = listOf(TOGGLE_BATTLE_ASSIST, EXPORT_TEAM)

    private fun unbound(name: String) =
        KeyMapping(name, InputConstants.Type.KEYSYM, InputConstants.UNKNOWN.value, CATEGORY)

    fun onClientTick(client: Minecraft) {
        if (client.player == null) return
        while (TOGGLE_BATTLE_ASSIST.consumeClick()) toggleBattleAssist(client)
        while (EXPORT_TEAM.consumeClick()) exportTeam(client)
    }

    private fun toggleBattleAssist(client: Minecraft) {
        BattleAssistRenderer.enabled = !BattleAssistRenderer.enabled
        val state = if (BattleAssistRenderer.enabled) "on" else "off"
        client.player?.displayClientMessage(Component.literal("Battle assist $state"), true)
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
