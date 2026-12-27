package com.xanzure.stevesrotom.arena

import com.xanzure.stevesrotom.brain.BattleAdvisor
import com.xanzure.stevesrotom.brain.BattleInference
import com.xanzure.stevesrotom.brain.BattleMemory
import com.xanzure.stevesrotom.brain.Estimates
import com.xanzure.stevesrotom.brain.MoveDex
import com.xanzure.stevesrotom.brain.MoveInfo
import com.xanzure.stevesrotom.brain.OwnMon
import com.xanzure.stevesrotom.brain.Search
import java.util.SplittableRandom
import kotlin.random.Random

/** A player. A new one is made for every battle, so it may keep state. */
fun interface Bot {
    /** Returns one of [Turn.legal], or a request for the engine to search (see [SearchBot]). */
    fun choose(turn: Turn): String
}

val BOTS: Map<String, (MoveDex, Int) -> Bot> = mapOf(
    "random" to { _, seed -> RandomBot(seed) },
    "maxdamage" to { _, _ -> MaxDamageBot() },
    "advisor" to { dex, _ -> AdvisorBot(dex) },
    "advisor-stay" to { dex, _ -> AdvisorBot(dex, followSwitches = false) },
    "search" to { _, _ -> SearchBot("guess") },
    // Four times the lines of "search", to measure what more thinking is worth.
    "search-4x" to { _, _ -> SearchBot("guess", 4) },
    // Sees the opponent's real team. Only an upper limit, never a result to quote.
    "search-cheat" to { _, _ -> SearchBot("cheat") },
    // The same search on our own simulator, which gets through far more lines.
    "fast" to { _, seed -> FastSearchBot(seed, "guess") },
    "fast-cheat" to { _, seed -> FastSearchBot(seed, "cheat") }
)

/** How much the search bots look ahead. Set by --iterations and --depth. */
var searchIterations = 100
var searchDepth = 3

var fastIterations = 5_000
var fastDepth = 3
/** How many different guesses at the opponent's team one decision is spread over. */
var fastGuesses = 16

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
        val estimates = turn.view?.let { Estimates(it, BattleInference()) }
        if (turn.forced) {
            return turn.bench.filter { it.id in turn.switches }
                .maxByOrNull { mon -> mon.moves.maxOfOrNull { damage(it, mon, estimates) } ?: 0.0 }
                ?.let { "switch ${turn.switches[it.id]}" } ?: turn.legal.firstOrNull() ?: "default"
        }
        return turn.moves.filter { it.usable }
            .maxByOrNull { damage(it.move, turn.active, estimates) }
            ?.let { turn.moveChoice(it.move.id) } ?: "default"
    }

    private fun damage(move: MoveInfo, user: OwnMon, estimates: Estimates?): Double {
        val hit = if (move.accuracy > 0) move.accuracy / 100.0 else 1.0
        return (estimates?.dealt(move, user)?.expectedPercent ?: 0.0) * hit
    }
}

/**
 * Searches ahead on copies of the battle. Only the engine has those, so this just
 * asks worker.js to search and play what it finds.
 * @param mode "guess" plays fair. "cheat" sees the opponent's real team: it is only
 * an upper limit, never a result to quote.
 */
class SearchBot(private val mode: String, private val effort: Int = 1) : Bot {
    override fun choose(turn: Turn) = "search ${searchIterations * effort} $searchDepth $mode"
}

/**
 * Searches with the brain's own [Search] and [Simulator]. worker.js only supplies the guesses.
 * @param mode as for [SearchBot]
 */
class FastSearchBot(seed: Int, private val mode: String) : Bot {
    private val random = SplittableRandom(seed.toLong())

    override fun choose(turn: Turn): String {
        if (turn.legal.size < 2) return turn.legal.firstOrNull() ?: "default"
        // Our own Pokémon keep their names in every guess, so this tells which side we are.
        val guesses = turn.guesses(fastGuesses, mode)
        val side = guesses[0].sides.indexOfFirst { s -> s.mons.any { it.id == turn.active.id } }
        val names = turn.moves.filter { it.usable }.associate { it.move.id to turn.moveChoice(it.move.id) } + turn.switches.map { (id, slot) -> ">$id" to "switch $slot" }
        val tried = Search(fastDepth, random).run(side, guesses, fastIterations)
        return names.keys.maxByOrNull { tried[it]?.visits ?: -1 }?.let(names::get) ?: "default"
    }
}

/**
 * Does exactly what Steve's Rotom would tell the player to do.
 * @param followSwitches false ignores advice to switch, to measure what that advice is worth
 */
class AdvisorBot(dex: MoveDex, private val followSwitches: Boolean = true) : Bot {
    private val memory = BattleMemory()
    private val advisor = BattleAdvisor(dex, memory)

    override fun choose(turn: Turn): String {
        turn.events.forEach(memory::observe)

        if (turn.forced) {
            // The overlay gives no advice here, so use its own ranking of switch-ins.
            val bench = turn.bench.filter { it.id in turn.switches }
            val pick = turn.view?.let { advisor.rankSwitches(it.copy(bench = bench)).firstOrNull()?.pokemon } ?: bench.firstOrNull()
            return pick?.let { "switch ${turn.switches[it.id]}" } ?: turn.legal.firstOrNull() ?: "default"
        }
        val advice = advisor.analyse(turn.view ?: return turn.legal.firstOrNull() ?: "default")
        if (followSwitches) advice.recommendedSwitch?.let { s -> turn.switches[s.pokemon.id]?.let { return "switch $it" } }
        return advice.bestMoveId?.let(turn::moveChoice) ?: "default"
    }
}
