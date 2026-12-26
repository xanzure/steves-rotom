package com.xanzure.stevesrotom.battle

import com.cobblemon.mod.common.api.moves.MoveTemplate
import com.cobblemon.mod.common.api.moves.Moves
import com.cobblemon.mod.common.client.CobblemonClient
import com.cobblemon.mod.common.client.battle.ClientBattlePokemon
import com.xanzure.stevesrotom.brain.UsedMoveParser
import net.minecraft.client.Minecraft
import net.minecraft.locale.Language

/**
 * Reads which Pokémon used which move out of the battle log and passes it on to
 * the current battle's memory. It keeps nothing itself.
 */
object BattleScout {

    private const val USED_MOVE_KEY = "cobblemon.battle.used_move"
    private const val USED_MOVE_ON_KEY = "cobblemon.battle.used_move_on"

    /** Raw lines we could not attribute, kept only to avoid re-parsing. */
    private var lastLine: String? = null

    private val parser by lazy {
        UsedMoveParser(listOf(USED_MOVE_KEY, USED_MOVE_ON_KEY).mapNotNull { key ->
            Language.getInstance().getOrDefault(key).takeIf { it != key }
        })
    }

    /** Called for each battle log line as it arrives. */
    fun observe(line: String) {
        if (line == lastLine) return
        lastLine = line

        val used = parser.parse(line) ?: return
        val mon = attribute(used.user) ?: return
        val template = resolve(used.move) ?: return
        BattleSession.memory().observeMove(
            BattleSession.moveInfo(template), mon.uuid.toString(), isOurs(mon), BattleSession.ourSpeed()
        )
    }

    /**
     * Matches the name fragment from a battle message back to an active Pokémon.
     * Messages wrap the name ("Foe Weavile", "someone's Weavile"), so this checks
     * for containment rather than equality.
     */
    private fun attribute(fragment: String): ClientBattlePokemon? {
        val battle = CobblemonClient.battle ?: return null
        val candidates = battle.sides
            .flatMap { it.actors }
            .flatMap { it.activePokemon }
            .mapNotNull { it.battlePokemon }
        return candidates.firstOrNull { mon ->
            val name = mon.displayName.string.trim()
            name.isNotEmpty() && fragment.contains(name, ignoreCase = true)
        }
    }

    /**
     * Display-name to template lookups, cached because resolving by display name
     * has to scan the whole move registry and this is reached from a render path.
     * Keyed by name only, so it is safe to keep across battles — it holds no
     * knowledge about any particular Pokémon.
     */
    private val nameLookup = mutableMapOf<String, MoveTemplate?>()

    private fun resolve(name: String): MoveTemplate? = nameLookup.getOrPut(name) {
        Moves.getByName(name.lowercase().replace(" ", ""))
            ?: Moves.all().firstOrNull { it.displayName.string.equals(name, ignoreCase = true) }
    }

    /** True when the Pokémon belongs to the local player's actor. */
    private fun isOurs(mon: ClientBattlePokemon): Boolean {
        val playerId = Minecraft.getInstance().player?.uuid ?: return false
        return runCatching { mon.actor.uuid == playerId }.getOrDefault(false)
    }
}
