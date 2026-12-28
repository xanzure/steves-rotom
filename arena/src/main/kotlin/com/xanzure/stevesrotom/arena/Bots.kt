package com.xanzure.stevesrotom.arena

import com.xanzure.stevesrotom.brain.BattleAdvisor
import com.xanzure.stevesrotom.brain.BattleInference
import com.xanzure.stevesrotom.brain.BattleMemory
import com.xanzure.stevesrotom.brain.Estimates
import com.xanzure.stevesrotom.brain.LiveBattle
import com.xanzure.stevesrotom.brain.Mechanics
import com.xanzure.stevesrotom.brain.MoveDex
import com.xanzure.stevesrotom.brain.Clues
import com.xanzure.stevesrotom.brain.MoveInfo
import com.xanzure.stevesrotom.brain.OwnMon
import com.xanzure.stevesrotom.brain.Position
import com.xanzure.stevesrotom.brain.Search
import com.xanzure.stevesrotom.brain.SimState
import com.xanzure.stevesrotom.brain.WinPlan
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
    // Claude Haiku as a stand-in for a person. Slow, and uses up a Claude plan.
    "haiku" to { _, _ -> HaikuBot() }
)

/** How much the search bots look ahead. Set by --iterations and --depth. */
var searchIterations = 100
var searchDepth = 3

/**
 * Finds a bot by name. "fast" takes settings after a colon, so that two versions can play
 * each other: "fast:depth=4,lines=2000" against "fast:sweep=60".
 */
fun bot(spec: String): (MoveDex, Int) -> Bot {
    val name = spec.substringBefore(':')
    if (name == "fast") {
        val settings = spec.substringAfter(':', "").split(',').filter { it.isNotEmpty() }.associate { it.substringBefore('=') to it.substringAfter('=').toDouble() }
        val unknown = settings.keys - FastSearchBot.SETTINGS.keys
        require(unknown.isEmpty()) { "No setting $unknown. Choose from ${FastSearchBot.SETTINGS}" }
        return { _, seed -> FastSearchBot(seed, FastSearchBot.SETTINGS + settings) }
    }
    if (name == "live") {
        val settings = spec.substringAfter(':', "").split(',').filter { it.isNotEmpty() }.associate { it.substringBefore('=') to it.substringAfter('=').toInt() }
        return { _, seed -> LiveBot(seed, settings["lines"] ?: 5000, settings["guesses"] ?: 16) }
    }
    return BOTS[name] ?: error("No bot called '$name'. Choose from ${BOTS.keys + "fast" + "live"}")
}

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
 * Plays exactly as the mod does: it learns what happens from Cobblemon's messages, and builds the
 * position to search from itself. "fast" gets both from the engine, so the two should be equally strong.
 */
class LiveBot(seed: Int, private val lines: Int, private val guesses: Int, private val inspect: (Turn, SimState) -> Unit = { _, _ -> }) : Bot {
    private val random = SplittableRandom(seed.toLong())
    private val battle = LiveBattle(random::nextDouble)

    override fun choose(turn: Turn): String {
        for (m in turn.messages()) {
            if (m.foe != null) battle.sight(m.foe)
            else if (m.hp != null) battle.observe(battle.tracker.hp(m.hp, m.ours, m.left))
            else battle.tracker.read(m.key, m.args) { id -> Mechanics.info(id).takeIf { id in Mechanics.moveIds } }.forEach(battle::observe)
        }
        val (ours, theirs) = battle.tracker.ours to battle.tracker.theirs
        // As BattleSession does in the mod: what only messages tell has to come from them.
        val active = turn.active.copy(volatiles = ours.volatiles.toSet(), toxicTurns = ours.toxicTurns, firstTurnOut = !ours.hasActed)
        val foe = turn.foe?.let { f ->
            val possible = Mechanics.species(f.species)["abilities"]?.split(',') ?: f.abilities
            f.copy(abilities = battle.tracker.ability(f.id)?.let(::listOf) ?: possible, item = battle.tracker.item(f.id),
                volatiles = theirs.volatiles.toSet(), toxicTurns = theirs.toxicTurns, firstTurnOut = !theirs.hasActed, types = theirs.types ?: f.originalTypes)
        }
        val states = battle.positions(active, turn.moves, turn.bench, foe, turn.foeTeamSize, turn.forced, guesses)
        inspect(turn, states[0])
        if (turn.legal.size < 2) return turn.legal.firstOrNull() ?: "default"
        val tried = Search(3, random).run(0, states, lines, battle.inventions(states[0]))
        val names = turn.moves.filter { it.usable }.associate { it.move.id to turn.moveChoice(it.move.id) } + turn.switches.map { (id, slot) -> ">$id" to "switch $slot" }
        return names.keys.maxByOrNull { tried[it]?.visits ?: -1 }?.let(names::get) ?: "default"
    }
}

/** Searches with the brain's own [Search] and [Simulator]. worker.js only supplies the guesses. */
class FastSearchBot(seed: Int, settings: Map<String, Double>) : Bot {
    private val random = SplittableRandom(seed.toLong())
    private val depth = settings.getValue("depth").toInt()
    private val lines = settings.getValue("lines").toInt()
    private val guesses = settings.getValue("guesses").toInt()
    private val mode = listOf("guess", "cheat", "peek-species", "peek-moves", "peek-items", "peek-all", "peek-seen", "real", "real-style", "real-peek-build", "real-peek-set", "real-clues")[settings.getValue("cheat").toInt()]
    private val explore = settings.getValue("explore")
    private val foeExplore = settings.getValue("foeexplore")
    private val scale = settings.getValue("scale")
    private val surprises = settings.getValue("surprises") > 0
    /** Opponents that have been out. */
    private val met = HashSet<String>()
    private val sweep = settings.getValue("sweep")
    private val answer = settings.getValue("answer")

    private val clues = Clues()
    private val plain = settings.getValue("plain")
    private val source = listOf("samples", "stats", "both")[settings.getValue("from").toInt()]
    private val sets = HashMap<String, Turn.RealSets>()

    override fun choose(turn: Turn): String {
        turn.foe?.let { met += it.id }
        turn.source = source
        turn.plain = plain
        if (mode == "real-clues") {
            turn.events.forEach(clues::observe)
            clues.onDecision(turn.view)
        }
        if (turn.legal.size < 2) return turn.legal.firstOrNull() ?: "default"
        val states = turn.guesses(guesses, mode, clues.subjects.associateWith { id ->
            val real = sets.getOrPut(id) { turn.sets(id) }
            Turn.Odds(real.species, clues.odds(id, real.species, real.sets))
        })
        // Our own Pokémon keep their names in every guess, so this tells which side we are.
        val side = states[0].sides.indexOfFirst { s -> s.mons.any { it.id == turn.active.id } }
        val ruledOut = if (surprises) emptySet() else states[0].sides[1 - side].mons.map { it.id }.filter { it !in met }.map { ">$it" }.toSet()
        val names = turn.moves.filter { it.usable }.associate { it.move.id to turn.moveChoice(it.move.id) } + turn.switches.map { (id, slot) -> ">$id" to "switch $slot" }
        val search = if (sweep == 0.0 && answer == 0.0) Search(depth, random, explore, foeExplore) { { state, who -> Position.winChance(state, who, scale = scale) } } else Search(depth, random, explore, foeExplore) { WinPlan(it, sweep, answer)::winChance }
        val tried = search.run(side, states, lines, ruledOut)
        return names.keys.maxByOrNull { tried[it]?.visits ?: -1 }?.let(names::get) ?: "default"
    }

    companion object {
        /**
         * depth: turns to look ahead. lines: how many to play out. guesses: different guesses at the
         * opponent's team. cheat: 1 sees the real team instead, 2 only unseen
         * species, 3 only moves, 4 only items and abilities, 5 all three, 6 all
         * three but only for Pokémon already seen. Never a result to quote.
         * 7 is no cheat: it guesses from real teams (see from). 0 uses hand-written guesses. 8 does too, but is told the opponent's true style.
         * 9 and 10 add the true item, ability and training of Pokémon already seen, 10 also their moves.
         * 11 is 7 plus clues from damage, speed and items that never show, and no cheat.
         * from: what 7 to 11 learn from: 0 sample teams, 1 usage statistics, 2 both.
         * plain: how likely an opponent is not to train its Pokémon. With 11, clues then settle it.
         * surprises: 1 lets the search expect switches
         * to Pokémon not seen yet, which are pure invention.
         * explore: how much to try choices that look worse.
         * foeexplore: the same for the opponent.
         * scale: points ahead that count as 73% likely to win.
         * sweep, answer: points for [WinPlan]'s two parts, 0 to go without.
         */
        val SETTINGS = mapOf("depth" to 3.0, "lines" to 5000.0, "guesses" to 16.0, "cheat" to 11.0, "surprises" to 0.0, "explore" to 0.25, "foeexplore" to 0.12, "scale" to Position.SCALE, "sweep" to 0.0, "answer" to 0.0, "from" to 1.0, "plain" to 0.5)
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
