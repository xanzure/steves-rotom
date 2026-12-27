package com.xanzure.stevesrotom.brain

import java.util.SplittableRandom
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Looks several turns ahead with Monte Carlo tree search, on [Simulator].
 *
 * Both players choose at once, so each node keeps separate statistics for each side and
 * both pick by UCB1 ("decoupled UCT"). Luck is handled by replaying: a node stands for the
 * choices that led to it, and every visit rolls new dice. The opponent's team is unknown,
 * so the search is given several guesses at it and spreads its visits over them. A move
 * therefore has to do well against many possible teams.
 *
 * @param depth how many whole turns to look ahead
 */
class Search(
    private val depth: Int, private val random: SplittableRandom,
    /** Balance between trying the best-looking choice and trying others. Values are 0 to 1. */
    private val explore: Double = 0.25,
    /** The same for the opponent. Higher means expecting a less certain player. */
    private val foeExplore: Double = explore,
    /** Plays every line to the full depth, at random once it leaves the tree, instead of judging right there. */
    private val playOut: Boolean = false,
    /** Makes the judge of final positions for one guess: how likely a side is to win, 0 to 1. */
    private val judgeFor: (SimState) -> (SimState, Int) -> Double = { { state, side -> Position.winChance(state, side) } }
) {

    /** How often a choice was tried, and the sum of how well that went. */
    class Stat { var visits = 0; var total = 0.0; val mean get() = total / visits }

    private class Node {
        var visits = 0
        val stats = arrayOf(HashMap<String, Stat>(), HashMap<String, Stat>())
        val children = HashMap<String, Node>()
    }

    private lateinit var judge: (SimState, Int) -> Double
    private val dice = Dice { random.nextInt(it) }

    /**
     * Plays [iterations] lines from [guesses], versions of the same position, and returns what it
     * learned about [side]'s choices. The opponent never chooses to switch to a Pokémon in [ruledOut].
     */
    fun run(side: Int, guesses: List<SimState>, iterations: Int, ruledOut: Set<String> = emptySet()): Map<String, Stat> {
        val root = Node()
        val judges = guesses.map(judgeFor)
        this.ruledOut = ruledOut
        repeat(iterations) { i ->
            judge = judges[i % guesses.size]
            explore(root, Simulator(guesses[i % guesses.size].copy(), dice), side, depth)
        }
        return root.stats[0]
    }
    private var ruledOut: Set<String> = emptySet()

    /** Plays one line through the tree and returns how good it was for [side]. */
    private fun explore(node: Node, sim: Simulator, side: Int, turnsLeft: Int): Double {
        val state = sim.state
        if (state.winner != null || turnsLeft == 0) return judge(state, side)
        val ours = pick(node, 0, sim.choices(side))
        val theirs = pick(node, 1, sim.choices(1 - side).let { all -> if (ruledOut.isEmpty() || state.sides[1 - side].request != Request.MOVE) all else all.filter { it !in ruledOut } })
        val turn = state.turn
        if (side == 0) sim.play(ours, theirs) else sim.play(theirs, ours)

        // Replacing a fainted Pokémon is part of the same turn.
        val left = if (state.turn > turn) turnsLeft - 1 else turnsLeft
        val key = "$ours|$theirs"
        val child = node.children[key]
        val value = if (child != null) explore(child, sim, side, left) else {
            node.children[key] = Node()
            if (playOut) finish(sim, left)
            judge(state, side)
        }
        node.visits++
        learn(node, 0, ours, value)
        learn(node, 1, theirs, 1 - value)
        return value
    }

    private fun finish(sim: Simulator, turnsLeft: Int) {
        val end = sim.state.turn + turnsLeft
        fun any(side: Int) = sim.choices(side).let { all -> all.filter { it !in ruledOut }.ifEmpty { all } }.let { if (it.isEmpty()) null else it[random.nextInt(it.size)] }
        while (sim.state.winner == null && (sim.state.turn < end || sim.state.sides.any { it.request != Request.MOVE })) sim.play(any(0), any(1))
    }

    private fun learn(node: Node, who: Int, choice: String?, value: Double) {
        if (choice == null) return
        val stat = node.stats[who].getOrPut(choice) { Stat() }
        stat.visits++
        stat.total += value
    }

    /** UCB1 over the choices there are this time. Anything untried comes first, in random order. */
    private fun pick(node: Node, who: Int, options: List<String>): String? {
        if (options.size < 2) return options.firstOrNull()
        val stats = node.stats[who]
        var untried = 0
        var fresh = ""
        for (o in options) if (o !in stats && random.nextInt(++untried) == 0) fresh = o
        if (untried > 0) return fresh
        val spread = ln(node.visits.toDouble())
        return options.maxBy { o -> stats.getValue(o).let { it.mean + (if (who == 0) explore else foeExplore) * sqrt(spread / it.visits) } }
    }
}

/**
 * How much each part of a position counts.
 * @param alive points for a Pokémon that has not fainted, on top of 100 for full health
 * @param boost, status, hazards multiply the weights in [Weights]
 * @param boostNeedsHealth 1 counts a boost in proportion to its owner's remaining health, 0 in full
 */
class Values(
    val alive: Double = Weights.POKEMON_ALIVE, val boost: Double = 1.0, val status: Double = 1.0, val hazards: Double = 1.0,
    val boostNeedsHealth: Double = 0.0, val scale: Double = Position.SCALE
)

/** Judges a position without playing on. */
object Position {
    private val DEFAULT = Values()

    /** A side ahead by this many points is judged about 73% likely to win. A healthy Pokémon is 130. */
    const val SCALE = 130.0

    /** How likely [side] is to win from here, 0 to 1. [extra] is points in its favour from elsewhere. */
    fun winChance(state: SimState, side: Int, extra: Double = 0.0, values: Values = DEFAULT): Double = when (state.winner) {
        null -> 1 / (1 + exp((points(state.sides[1 - side], values) - points(state.sides[side], values) - extra) / values.scale))
        side -> 1.0
        SimState.TIE -> 0.5
        else -> 0.0
    }

    private fun points(side: SimSide, values: Values): Double {
        var total = 0.0
        var reserves = 0
        for (mon in side.mons) {
            if (!mon.alive) continue
            val health = mon.hp.toDouble() / mon.maxHp
            total += values.alive + Weights.POKEMON_HP * health
            total += values.status * when (mon.status) {
                null -> 0.0
                BattleMath.FROZEN -> Weights.FROZEN
                BattleMath.SLEEP -> Weights.ASLEEP
                BattleMath.PARALYSIS -> Weights.PARALYZED
                BattleMath.TOXIC -> Weights.TOXIC
                BattleMath.POISON -> Weights.POISONED
                else -> Weights.BURNED
            }
            if (mon !== side.active) { reserves++; continue }
            if (mon.has("leechseed")) total += Weights.LEECH_SEED
            if (mon.has("substitute")) total += Weights.SUBSTITUTE
            if (mon.has("confusion")) total += Weights.CONFUSION
            val boost = values.boost * (1 - values.boostNeedsHealth * (1 - health))
            for ((stat, stages) in mon.boosts) total += boost * stages * when (stat) {
                StatId.ATK, StatId.SPA, StatId.SPE -> Weights.OFFENSIVE_BOOST
                StatId.DEF, StatId.SPD -> Weights.DEFENSIVE_BOOST
                else -> 0.0
            }
        }
        for ((id, layers) in side.conditions) total += when (id) {
            "stealthrock" -> values.hazards * Weights.STEALTH_ROCK * reserves
            "spikes" -> values.hazards * Weights.SPIKES * layers * reserves
            "toxicspikes" -> values.hazards * Weights.TOXIC_SPIKES * layers * reserves
            "stickyweb" -> values.hazards * Weights.STICKY_WEB * reserves
            "reflect" -> Weights.REFLECT
            "lightscreen" -> Weights.LIGHT_SCREEN
            "auroraveil" -> Weights.AURORA_VEIL
            "tailwind" -> Weights.TAILWIND
            else -> 0.0
        }
        return total
    }
}
