package com.xanzure.stevesrotom.battle

import com.cobblemon.mod.common.api.moves.MoveTemplate
import com.cobblemon.mod.common.api.moves.Moves
import com.cobblemon.mod.common.api.pokemon.stats.Stat
import com.cobblemon.mod.common.api.pokemon.stats.Stats
import com.cobblemon.mod.common.api.types.ElementalType
import com.cobblemon.mod.common.client.CobblemonClient
import com.cobblemon.mod.common.client.battle.ClientBattlePokemon
import com.cobblemon.mod.common.client.battle.SingleActionRequest
import com.cobblemon.mod.common.pokemon.Pokemon
import com.xanzure.stevesrotom.brain.BattleAdvisor
import com.xanzure.stevesrotom.brain.BattleMath
import com.xanzure.stevesrotom.brain.BattleMemory
import com.xanzure.stevesrotom.brain.BattleView
import com.xanzure.stevesrotom.brain.FoeMon
import com.xanzure.stevesrotom.brain.MoveDex
import com.xanzure.stevesrotom.brain.MoveInfo
import com.xanzure.stevesrotom.brain.MoveSlot
import com.xanzure.stevesrotom.brain.OwnMon
import com.xanzure.stevesrotom.brain.StatId
import net.minecraft.client.Minecraft
import java.util.UUID

/**
 * Connects the brain to the live client: turns Cobblemon's battle state into a
 * [BattleView], and keeps one [BattleMemory] per battle.
 */
object BattleSession {

    private var battleId: UUID? = null
    private var memory = BattleMemory()
    private var advisor: BattleAdvisor? = null
    private var lastView: BattleView? = null
    private var lastRevealed = -1
    private var lastAdvice: BattleAdvisor.Advice? = null

    /** The memory for the current battle; everything is dropped when the battle changes. */
    fun memory(): BattleMemory {
        val current = CobblemonClient.battle?.battleId
        if (current != battleId || advisor == null) {
            battleId = current
            memory = BattleMemory()
            advisor = BattleAdvisor(MoveDex(Moves.all().map(::moveInfo)), memory)
            lastView = null
            lastAdvice = null
        }
        return memory
    }

    /**
     * Called every frame from the render path. The brain runs only when something
     * changed, which matters for more than speed: each run counts as a decision
     * point when working out the opponent's stats.
     */
    fun analyse(request: SingleActionRequest): BattleAdvisor.Advice? {
        val view = viewOf(request) ?: return null
        val revealed = memory().revealedMoves(view.foe).size
        if (view == lastView && revealed == lastRevealed) return lastAdvice
        val advice = advisor?.analyse(view)
        lastView = view
        lastRevealed = revealed
        lastAdvice = advice
        if (advice != null) BattleRecorder.record(advice)
        return advice
    }

    fun viewOf(request: SingleActionRequest): BattleView? {
        val battle = CobblemonClient.battle ?: return null
        val actor = request.activePokemon.actor
        val active = request.activePokemon.battlePokemon ?: return null
        val pokemon = actor.pokemon.firstOrNull { it.uuid == active.uuid } ?: return null
        val moveSet = request.moveSet ?: return null

        val ourSide = battle.sides.firstOrNull { side -> side.actors.any { it.uuid == actor.uuid } } ?: return null
        val theirSide = battle.sides.firstOrNull { it !== ourSide } ?: return null
        val foe = theirSide.activeClientBattlePokemon.mapNotNull { it.battlePokemon }.firstOrNull() ?: return null

        return BattleView(
            active = ownMon(pokemon, active),
            moves = moveSet.moves.map { MoveSlot(moveInfo(Moves.getByNameOrDummy(it.id)), it.pp, it.disabled) },
            bench = actor.pokemon.filter { it.uuid != active.uuid && it.currentHealth > 0 }.map { ownMon(it, null) },
            foe = foeMon(foe),
            foeTeamSize = runCatching { foe.actor.pokemon.size }.getOrNull()
        )
    }

    /** Our active Pokémon's effective Speed right now, for comparing move order. */
    fun ourSpeed(): Double? {
        val battle = CobblemonClient.battle ?: return null
        val playerId = Minecraft.getInstance().player?.uuid ?: return null
        val actor = battle.sides.flatMap { it.actors }.firstOrNull { it.uuid == playerId } ?: return null
        val active = actor.activePokemon.firstOrNull()?.battlePokemon ?: return null
        val pokemon = actor.pokemon.firstOrNull { it.uuid == active.uuid } ?: return null
        val mon = ownMon(pokemon, active)
        return BattleMath.effectiveSpeed(mon.stat(StatId.SPE).toDouble(), mon.status, mon.stage(StatId.SPE))
    }

    fun moveInfo(template: MoveTemplate) = MoveInfo(
        id = template.name,
        name = template.displayName.string,
        type = typeId(template.elementalType),
        physical = template.damageCategory.name.equals("physical", true),
        power = template.power,
        accuracy = template.accuracy,
        priority = template.priority
    )

    /** @param active the same Pokémon's on-field state, or null when it is on the bench */
    private fun ownMon(pokemon: Pokemon, active: ClientBattlePokemon?) = OwnMon(
        id = pokemon.uuid.toString(),
        name = active?.displayName?.string ?: pokemon.species.name,
        types = pokemon.types.map(::typeId),
        level = pokemon.level,
        hp = when {
            active == null -> pokemon.currentHealth.toDouble()
            active.isHpFlat -> active.hpValue.toDouble()
            else -> active.hpValue.toDouble() * pokemon.maxHealth
        },
        maxHp = pokemon.maxHealth,
        stats = STATS.entries.associate { (id, stat) -> id to pokemon.getStat(stat) },
        status = runCatching { pokemon.status?.status?.showdownName }.getOrNull() ?: statusOf(active),
        boosts = boostsOf(active),
        moves = pokemon.moveSet.getMoves().map { moveInfo(it.template) }
    )

    private fun foeMon(mon: ClientBattlePokemon) = FoeMon(
        id = mon.uuid.toString(),
        name = mon.displayName.string,
        types = mon.species.types.map(::typeId),
        level = mon.level,
        baseStats = STATS.entries.associate { (id, stat) -> id to (mon.species.baseStats[stat] ?: 0) },
        // Opponents are sent as a 0-1 fraction; only our own side carries real HP.
        hpPercent = when {
            !mon.isHpFlat -> mon.hpValue * 100.0
            mon.maxHp <= 0f -> 0.0
            else -> mon.hpValue / mon.maxHp * 100.0
        },
        status = statusOf(mon),
        boosts = boostsOf(mon)
    )

    private fun statusOf(mon: ClientBattlePokemon?): String? =
        runCatching { mon?.status?.showdownName }.getOrNull()

    private fun boostsOf(mon: ClientBattlePokemon?): Map<String, Int> =
        mon?.statChanges?.entries?.associate { it.key.showdownId to it.value }.orEmpty()

    private fun typeId(type: ElementalType) = type.showdownId.lowercase()

    private val STATS: Map<String, Stat> = mapOf(
        StatId.HP to Stats.HP, StatId.ATK to Stats.ATTACK, StatId.DEF to Stats.DEFENCE,
        StatId.SPA to Stats.SPECIAL_ATTACK, StatId.SPD to Stats.SPECIAL_DEFENCE, StatId.SPE to Stats.SPEED
    )
}
