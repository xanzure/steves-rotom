package com.xanzure.stevesrotom.battle

import com.cobblemon.mod.common.client.CobblemonClient
import com.cobblemon.mod.common.client.battle.ClientBattleActor
import com.cobblemon.mod.common.client.battle.ClientBattlePokemon
import com.xanzure.stevesrotom.brain.BattleTracker
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.contents.TranslatableContents

/**
 * Hands battle messages and HP changes to the current battle's tracker and memory.
 * It keeps nothing itself; its job is working out which Pokémon a message means.
 */
object BattleScout {

    private const val OWNED = "cobblemon.battle.owned_pokemon"

    /** Called for each battle log line as it arrives, before it is turned into plain text. */
    fun observe(message: Component) {
        val contents = message.contents as? TranslatableContents ?: return
        if (!contents.key.startsWith("cobblemon.")) return
        val memory = BattleSession.memory()
        val key = contents.key.removePrefix("cobblemon.")
        val args = contents.args.map(::argument)
        BattleSession.tracker.read(key, args, BattleSession::moveNamed).forEach(memory::observe)
        RotomBrain.message(key, args)
    }

    /** Called when a health bar is told to move: HP points for our own side, a 0-1 fraction for theirs. */
    fun observeHealth(pnx: String, health: Float) {
        val (_, slot) = CobblemonClient.battle?.getPokemonFromPNX(pnx) ?: return
        val mon = slot.battlePokemon ?: return
        val memory = BattleSession.memory()
        val left = if (mon.isHpFlat) health.toDouble() else health * 100.0
        BattleSession.announcedHp[mon] = left
        memory.observe(BattleSession.tracker.hp(mon.uuid.toString(), isOurs(mon.actor), left))
        RotomBrain.hp(mon.uuid.toString(), isOurs(mon.actor), left)
    }

    private fun argument(value: Any?): BattleTracker.Arg {
        val component = value as? Component ?: return BattleTracker.Arg(idOf(value.toString()))
        val contents = component.contents as? TranslatableContents
        if (contents?.key == OWNED) {
            val owner = (contents.args.getOrNull(0) as? Component)?.string ?: contents.args.getOrNull(0).toString()
            val name = (contents.args.getOrNull(1) as? Component)?.string ?: contents.args.getOrNull(1).toString()
            val actor = actors().firstOrNull { it.displayName.string == owner }
            return BattleTracker.Arg(idOf(name), actor?.let { named(it, name) }?.uuid?.toString(), actor?.let(::isOurs))
        }
        // Wild Pokémon are named without an owner, and so are the two trainers.
        val text = component.string
        val wild = actors().filter { !isOurs(it) }.firstNotNullOfOrNull { named(it, text) }
        val actor = actors().firstOrNull { it.displayName.string == text }
        return BattleTracker.Arg(
            contents?.let { idOf(it.key.substringAfterLast('.')) } ?: idOf(text),
            wild?.uuid?.toString(), wild?.let { false } ?: actor?.let(::isOurs)
        )
    }

    private fun actors(): List<ClientBattleActor> = CobblemonClient.battle?.sides?.flatMap { it.actors }.orEmpty()

    private fun named(actor: ClientBattleActor, name: String): ClientBattlePokemon? =
        actor.activePokemon.mapNotNull { it.battlePokemon }.firstOrNull { it.displayName.string.trim() == name.trim() }

    /** True when the actor is the local player. */
    fun isOurs(actor: ClientBattleActor): Boolean = actor.uuid == Minecraft.getInstance().player?.uuid

    private fun idOf(text: String) = text.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }
}
