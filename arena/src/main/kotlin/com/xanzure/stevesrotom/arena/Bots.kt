package com.xanzure.stevesrotom.arena

import com.xanzure.stevesrotom.brain.BattleAdvisor
import com.xanzure.stevesrotom.brain.BattleMath
import com.xanzure.stevesrotom.brain.BattleMemory
import com.xanzure.stevesrotom.brain.FoeMon
import com.xanzure.stevesrotom.brain.MoveDex
import com.xanzure.stevesrotom.brain.MoveInfo
import com.xanzure.stevesrotom.brain.OwnMon
import com.xanzure.stevesrotom.brain.StatId
import kotlin.random.Random

/** A player. A new one is made for every battle, so it may keep state. */
fun interface Bot {
    /** Returns one of [Turn.legal]. */
    fun choose(turn: Turn): String
}

val BOTS: Map<String, (MoveDex, Int) -> Bot> = mapOf(
    "random" to { _, seed -> RandomBot(seed) },
    "maxdamage" to { _, _ -> MaxDamageBot() },
    "advisor" to { dex, _ -> AdvisorBot(dex) },
    "advisor-stay" to { dex, _ -> AdvisorBot(dex, followSwitches = false) }
)

/** Picks evenly from everything legal, switches included. */
class RandomBot(seed: Int) : Bot {
    private val random = Random(seed)
    override fun choose(turn: Turn) = turn.legal.randomOrNull(random) ?: "default"
}

/**
 * Always uses the move with the highest expected damage, and never switches by
 * choice. It shares the advisor's damage formula, so any gap between the two comes
 * from strategy rather than from better arithmetic.
 */
class MaxDamageBot : Bot {
    override fun choose(turn: Turn): String {
        val foe = turn.foe
        if (turn.forced) {
            return turn.bench.filter { it.id in turn.switches }
                .maxByOrNull { mon -> if (foe == null) 0.0 else mon.moves.maxOfOrNull { damage(it, mon, foe) } ?: 0.0 }
                ?.let { "switch ${turn.switches[it.id]}" } ?: turn.legal.firstOrNull() ?: "default"
        }
        return turn.moves.filter { it.usable }
            .maxByOrNull { if (foe == null) 0.0 else damage(it.move, turn.active, foe) }
            ?.let { turn.moveChoice(it.move.id) } ?: "default"
    }

    private fun damage(move: MoveInfo, user: OwnMon, foe: FoeMon): Double {
        val hit = if (move.accuracy > 0) move.accuracy / 100.0 else 1.0
        return (BattleMath.damageDealt(move, user, foe)?.expectedPercent ?: 0.0) * hit
    }
}

/**
 * Does exactly what Steve's Rotom would tell the player to do.
 * @param followSwitches false ignores advice to switch, to measure what that advice is worth
 */
class AdvisorBot(dex: MoveDex, private val followSwitches: Boolean = true) : Bot {
    private val memory = BattleMemory()
    private val advisor = BattleAdvisor(dex, memory)
    private var lastActive: OwnMon? = null

    override fun choose(turn: Turn): String {
        val before = lastActive
        turn.events.forEach { event ->
            // Only our Pokémon from the last decision has a Speed we can vouch for here.
            val speed = before?.takeIf { it.id == turn.active.id }
                ?.let { BattleMath.effectiveSpeed(it.stat(StatId.SPE).toDouble(), it.status, it.stage(StatId.SPE)) }
            memory.observeMove(event.move, event.user, event.ours, speed)
        }
        lastActive = turn.active

        val foe = turn.foe
        if (turn.forced) {
            // The overlay gives no advice here, so use its own ranking of switch-ins.
            val bench = turn.bench.filter { it.id in turn.switches }
            val pick = if (foe == null) bench.firstOrNull() else advisor.rankSwitches(bench, foe).firstOrNull()?.pokemon
            return pick?.let { "switch ${turn.switches[it.id]}" } ?: turn.legal.firstOrNull() ?: "default"
        }
        val advice = advisor.analyse(turn.view ?: return turn.legal.firstOrNull() ?: "default")
        if (followSwitches) advice.recommendedSwitch?.let { s -> turn.switches[s.pokemon.id]?.let { return "switch $it" } }
        return advice.bestMoveId?.let(turn::moveChoice) ?: "default"
    }
}
