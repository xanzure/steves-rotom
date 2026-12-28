package com.xanzure.stevesrotom.brain

import java.util.zip.GZIPInputStream

/** How a Pokémon might be built, taken from real use. Moves, ability and item are Showdown ids. */
class RealSet(
    val species: String, val ability: String, val item: String, val moves: List<String>,
    private val plus: String, private val minus: String, private val evs: List<Int>, private val ivs: List<Int>,
    val gender: String, val untrained: Boolean = false
) {
    /** Hidden Power is announced without its type. */
    val shownMoves = moves.map { if (it.startsWith("hiddenpower")) "hiddenpower" else it }
    val hiddenPower: String by lazy { BattleMath.hiddenPowerType(STATS.zip(ivs).toMap()) }

    /** Real stats, HP included. */
    fun stats(base: Map<String, Int>, level: Int): Map<String, Int> = STATS.withIndex().associate { (i, stat) ->
        val nature = if (stat == plus) 110 else if (stat == minus) 90 else 100
        stat to BattleMath.statFrom(base[stat] ?: 1, level, ivs[i], evs[i], nature, stat == StatId.HP)
    }

    /** The same set on a Pokémon that nobody trained for the job: effort spread evenly and a neutral nature. */
    fun untrained() = RealSet(species, ability, item, moves, "", "", List(6) { 84 }, ivs, gender, true)

    companion object {
        private val STATS = listOf(StatId.HP, StatId.ATK, StatId.DEF, StatId.SPA, StatId.SPD, StatId.SPE)
        val PERFECT = List(6) { 31 }
    }
}

/**
 * Believable teams made from Smogon's usage statistics, which are in the public domain.
 * The file is written by `export-teams.js` in the arena. Reading it takes a moment, so do it off the game's main thread.
 */
object RealTeams {
    class Team(val sets: List<RealSet>)

    private val all: Pair<List<RealSet>, List<Team>> by lazy {
        val stream = RealTeams::class.java.getResourceAsStream("/stevesrotom/teams.gz") ?: error("teams.gz is missing from the jar")
        val sets = ArrayList<RealSet>()
        val teams = ArrayList<Team>()
        GZIPInputStream(stream).bufferedReader().forEachLine { line ->
            val p = line.split('\t')
            fun numbers(text: String) = text.split(',').map(String::toInt)
            if (p[0] == "team") teams += Team(numbers(p[1]).map(sets::get))
            else sets += RealSet(p[1].intern(), p[2].intern(), p[3].intern(), p[4].split(',').map(String::intern), p[5].intern(), p[6].intern(),
                numbers(p[7]), if (p[8].isEmpty()) RealSet.PERFECT else numbers(p[8]), p[9].intern())
        }
        sets to teams
    }
    val sets get() = all.first
    val teams get() = all.second

    /** For each species, the teams with it. A team is listed with the set it uses. */
    internal val withSpecies: Map<String, List<Pair<Team, RealSet>>> by lazy { teams.flatMap { t -> t.sets.map { t to it } }.groupBy { it.second.species } }

    /** More sets than this for one species only cost time. */
    private const val MOST_SETS = 100
    private val bySpecies = java.util.concurrent.ConcurrentHashMap<String, List<RealSet>>()
    private val loose: Map<String, List<RealSet>> by lazy { sets.groupBy { it.species } }

    /** Real sets for a species, up to a limit, and then the untrained version of each. */
    fun setsFor(species: String): List<RealSet> = bySpecies.getOrPut(species) {
        val sets = (withSpecies[species]?.map { it.second } ?: loose[species].orEmpty()).take(MOST_SETS)
        sets + sets.map { it.untrained() }
    }
}

/** What has been learned about an opponent's Pokémon that has been out. */
class Known(
    val species: String,
    /** Moves it has used, by Showdown id. */
    val moves: List<String> = emptyList(),
    /** Null while unknown. An item that is gone is "". */
    val ability: String? = null, val item: String? = null,
    /** Items it can't be holding, or they would have shown. */
    val notItems: Set<String> = emptySet(),
    /** From [Clues]: how well each of [RealTeams.setsFor] fits, in that order. */
    val odds: List<Double>? = null
)

/** One guess at everything hidden about a Pokémon. */
class GuessedSet(val real: RealSet, val moves: List<String>, val ability: String, val item: String)

/**
 * Fills in what a player hasn't seen with something plausible. A real team that resembles
 * what has been seen supplies the Pokémon still hidden and the likeliest sets.
 *
 * Guessing several whole teams and searching each is an idea from Foul Play. The code is our own.
 * @param random gives numbers from 0 up to 1, not including 1
 */
class Guesser(private val random: () -> Double) {

    /** An imagined opponent: one of the real teams, and whether it trains its Pokémon. */
    inner class Opponent(seen: List<Known>, untrainedOdds: Double) {
        private val team: RealTeams.Team
        private val untrained: Boolean
        private val hidden: MutableList<RealSet>

        init {
            // Every Pokémon in common makes a team likelier.
            val weights = java.util.IdentityHashMap<RealTeams.Team, Double>()
            for (mon in seen) RealTeams.withSpecies[mon.species].orEmpty().forEachIndexed { i, (t, set) ->
                // The first of these are also the first in setsFor, which the clues go by.
                val clues = mon.odds?.takeIf { i < it.size / 2 }?.get(i) ?: 1.0
                weights[t] = (weights[t] ?: 1.0) * (1 + 20 * fit(set, clues, mon))
            }
            team = draw(RealTeams.teams) { weights[it] ?: 1.0 }
            untrained = random() < chanceUntrained(seen, untrainedOdds)
            val met = seen.map { it.species }.toSet()
            hidden = team.sets.filter { it.species !in met }.map { if (untrained) it.untrained() else it }.toMutableList()
        }

        /** A Pokémon nobody has seen yet. */
        fun unseen(): RealSet {
            if (hidden.isNotEmpty()) return hidden.removeAt((random() * hidden.size).toInt())
            val any = RealTeams.teams[(random() * RealTeams.teams.size).toInt()].sets
            return any[(random() * any.size).toInt()].let { if (untrained) it.untrained() else it }
        }

        /** A set for a Pokémon that has been out, preferably the one from the imagined team. Null for a species nobody has data on. */
        fun set(mon: Known): GuessedSet? {
            val all = RealTeams.setsFor(mon.species)
            if (all.isEmpty()) return null
            val half = all.size / 2
            val range = if (untrained) half until all.size else 0 until half
            val own = team.sets.firstOrNull { it.species == mon.species }
            val pick = draw(range.toList()) { i ->
                (if (own != null && all[i % half] === own) half.toDouble() else 1.0) * fit(all[i], mon.odds?.get(i) ?: 1.0, mon)
            }
            val real = all[pick]
            val used = real.moves.indices.filter { real.shownMoves[it] in mon.moves }.map { real.moves[it] }
            val others = mon.moves.filter { it !in real.shownMoves }
            val moves = (used + others + real.moves).distinct().take(maxOf(4, mon.moves.size))
            return GuessedSet(real, moves, mon.ability ?: real.ability, mon.item ?: real.item)
        }
    }

    /**
     * Whoever leaves one Pokémon untrained probably leaves them all, so what is learned
     * from one counts for the whole team.
     */
    private fun chanceUntrained(seen: List<Known>, prior: Double): Double {
        var odds = prior / (1 - prior)
        for (mon in seen) {
            val clues = mon.odds ?: continue
            val sets = RealTeams.setsFor(mon.species)
            if (sets.isEmpty()) continue
            val half = sets.size / 2
            fun total(range: IntRange) = range.sumOf { fit(sets[it], clues[it], mon) }
            odds *= total(half until sets.size) / total(0 until half)
        }
        return if (odds.isInfinite()) 1.0 else odds / (1 + odds)
    }

    /** How well a set explains what is known. Each thing it gets wrong makes it far less likely, never impossible. */
    private fun fit(set: RealSet, clues: Double, known: Known): Double {
        var wrong = known.moves.count { it !in set.shownMoves }
        if (known.ability != null && set.ability != known.ability) wrong++
        if (!known.item.isNullOrEmpty() && set.item != known.item) wrong++
        if (known.item.isNullOrEmpty() && set.item in known.notItems) wrong++
        var odds = clues
        repeat(wrong) { odds *= 0.05 }
        return odds
    }

    /** Draws from a list in proportion to a weight. */
    private fun <T> draw(list: List<T>, weight: (T) -> Double): T {
        val weights = DoubleArray(list.size) { weight(list[it]) }
        var left = random() * weights.sum()
        for (i in list.indices) {
            left -= weights[i]
            if (left < 0) return list[i]
        }
        return list.last()
    }
}
