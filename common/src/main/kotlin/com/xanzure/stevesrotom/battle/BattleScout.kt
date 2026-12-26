package com.xanzure.stevesrotom.battle

import com.cobblemon.mod.common.api.moves.MoveTemplate
import com.cobblemon.mod.common.api.moves.Moves
import com.cobblemon.mod.common.client.CobblemonClient
import com.cobblemon.mod.common.client.battle.ClientBattlePokemon
import net.minecraft.client.Minecraft
import net.minecraft.locale.Language
import java.util.UUID

/**
 * Remembers what the opponent has actually shown us, for the duration of a
 * single battle.
 *
 * **Nothing is cached across battles, ever.** Not per species, not across
 * re-attempts of the same fight. Servers customise movesets heavily, so the same
 * species can turn up with moves it has nowhere else. A remembered moveset would
 * be applied with full confidence and would silently poison every damage estimate
 * built on top of it — and wrong knowledge is worse than no knowledge, because no
 * knowledge at least makes the advisor appropriately cautious.
 *
 * State is therefore keyed to the current battle id and dropped the moment it
 * changes.
 */
object BattleScout {

    private const val USED_MOVE_KEY = "cobblemon.battle.used_move"
    private const val USED_MOVE_ON_KEY = "cobblemon.battle.used_move_on"

    private var battleId: UUID? = null

    /** Pokémon uuid -> the moves we have watched it use this battle. */
    private val revealed = mutableMapOf<UUID, MutableSet<String>>()

    /**
     * Moves our own side has used this battle, by Showdown id. Used for things
     * that persist and should not be repeated — entry hazards especially, since
     * side conditions are not sent to clients and this is the only way to know
     * we already laid them.
     */
    private val usedByUs = mutableSetOf<String>()

    /** Raw lines we could not attribute, kept only to avoid re-parsing. */
    private var lastLine: String? = null

    /**
     * Regexes derived from Cobblemon's own lang templates rather than hardcoded
     * English. `%1$s used %2$s!` becomes `(.+) used (.+)!`, so this keeps working
     * if the server or client is running another language, and fails loudly rather
     * than silently if Cobblemon rewords the message.
     */
    private val patterns: List<Regex> by lazy {
        listOf(USED_MOVE_KEY, USED_MOVE_ON_KEY).mapNotNull { key ->
            val template = Language.getInstance().getOrDefault(key)
            if (template == key) null else templateToRegex(template)
        }
    }

    private fun templateToRegex(template: String): Regex {
        // Split on the %n$s placeholders, quote the literal parts, capture between.
        val parts = template.split(Regex("%\\d+\\\$s"))
        val body = parts.joinToString("(.+?)") { Regex.escape(it) }
        return Regex("^$body$")
    }

    /** Drops everything if the battle changed. Safe to call every frame. */
    fun sync() {
        val current = CobblemonClient.battle?.battleId
        if (current != battleId) {
            battleId = current
            revealed.clear()
            usedByUs.clear()
            lastLine = null
        }
    }

    /** Called for each battle log line as it arrives. */
    fun observe(line: String) {
        if (line == lastLine) return
        lastLine = line
        sync()

        for (pattern in patterns) {
            val match = pattern.find(line.trim()) ?: continue
            val groups = match.groupValues.drop(1)
            if (groups.size < 2) continue
            val actorFragment = groups[0]
            val moveName = groups[1].trim()
            attribute(actorFragment)?.let { mon ->
                revealed.getOrPut(mon.uuid) { mutableSetOf() }.add(moveName)
                val ours = isOurs(mon)
                if (ours) {
                    resolve(moveName)?.let { usedByUs.add(it.name.lowercase()) }
                }
                // Feed the same observation to inference, which uses it both to
                // attribute incoming damage and to compare move order.
                resolve(moveName)?.let { template ->
                    runCatching { BattleInference.observeMove(template, mon, ours) }
                }
            }
            return
        }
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

    /** Move templates this Pokémon has been seen using this battle. */
    fun revealedMoves(mon: ClientBattlePokemon): List<MoveTemplate> {
        sync()
        return revealed[mon.uuid].orEmpty().mapNotNull { resolve(it) }
    }

    fun revealedMoveCount(mon: ClientBattlePokemon): Int {
        sync()
        return revealed[mon.uuid]?.size ?: 0
    }

    /** Whether our side has already used this move (by Showdown id) this battle. */
    fun weHaveUsed(moveId: String): Boolean {
        sync()
        return moveId.lowercase() in usedByUs
    }

    /** True when the Pokémon belongs to the local player's actor. */
    private fun isOurs(mon: ClientBattlePokemon): Boolean {
        val playerId = Minecraft.getInstance().player?.uuid ?: return false
        return runCatching { mon.actor.uuid == playerId }.getOrDefault(false)
    }

    /**
     * Abilities this species could have. Not a reveal — it is Pokédex data, and is
     * shown as a set of possibilities rather than a fact.
     */
    fun possibleAbilities(mon: ClientBattlePokemon): List<String> =
        runCatching {
            mon.species.abilities.map { it.template.name }.distinct()
        }.getOrDefault(emptyList())

    fun clear() {
        battleId = null
        revealed.clear()
        usedByUs.clear()
        lastLine = null
    }
}
