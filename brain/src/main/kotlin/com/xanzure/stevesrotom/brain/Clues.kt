package com.xanzure.stevesrotom.brain

import kotlin.math.ceil
import kotlin.math.exp

/** One way an opponent's Pokémon might be trained. Stats include HP. */
class Candidate(val stats: Map<String, Int>, val ability: String, val item: String)

/**
 * Judges possible sets for the opponent's Pokémon by what has happened in the battle.
 *
 * Three things give a set away: how hard it hits us, how much our hits take off it, and
 * which of us moves first. Each is worked out exactly for every candidate and compared
 * with what was seen. Sets are made less likely and never ruled out, because the real one
 * may only resemble the candidates and there are always effects nobody announced.
 *
 * The idea of filtering sets by damage and speed comes from Foul Play. The code is our own.
 */
class Clues {
    private class Clue(val species: String, val odds: (Candidate) -> Double) {
        private val found = java.util.IdentityHashMap<Candidate, Double>()
        /** Worked out once per candidate, as clues are asked about at every decision. */
        fun of(c: Candidate) = found.getOrPut(c) { odds(c) }
    }

    private val clues = HashMap<String, MutableList<Clue>>()

    /** The situation at the last decision, which this turn's events are read against. */
    private var before: BattleView? = null
    /** True once something has happened that [before] does not show. */
    private var stale = false
    private var ourHp = 0.0
    private var theirPercent = 0.0
    private var first: BattleEvent.Used? = null
    private var weMoved = false
    private var theyMoved = false
    /** The attack that the next loss of HP belongs to. */
    private var attack: BattleEvent.Used? = null
    private var crit = false

    /** The opponents there is something to say about. */
    val subjects: Set<String> get() = clues.keys

    /** Call at every decision, after [observe] has been given everything since the last one. */
    fun onDecision(view: BattleView?) {
        before = view
        stale = false
        first = null
        weMoved = false
        theyMoved = false
        attack = null
        crit = false
        if (view == null) return
        ourHp = view.active.hp
        theirPercent = view.foe.hpPercent
    }

    fun observe(event: BattleEvent) {
        val view = before ?: return
        when (event) {
            is BattleEvent.Changed -> stale = true
            is BattleEvent.Crit -> crit = true
            is BattleEvent.Used -> {
                val earlier = first
                if (earlier == null) {
                    // The order was settled before the first move changed anything.
                    if (!stale) first = event
                } else if (earlier.ours != event.ours) {
                    order(view, earlier, event)
                }
                if (event.ours) weMoved = true else theyMoved = true
                attack = event
                crit = false
            }
            is BattleEvent.Hp -> {
                val mine = event.ours && event.target == view.active.id
                val theirs = !event.ours && event.target == view.foe.id
                val by = attack
                // Only the first hit of a move is judged; later ones may differ.
                if (event.byMove && by != null && by.ours != event.ours && (mine || theirs)) {
                    val user = if (by.ours) view.active.id else view.foe.id
                    if (!stale && by.user == user) if (mine) hitOnUs(view, by.move, event.left) else hitOnThem(view, by.move, event.left)
                    attack = null
                }
                if (mine) ourHp = event.left
                if (theirs) theirPercent = event.left
            }
        }
    }

    /** How well each candidate fits, from 0 to 1 per clue, multiplied together. [species] is what the candidates are. */
    fun odds(id: String, species: String, candidates: List<Candidate>): List<Double> {
        val about = clues[id].orEmpty().filter { it.species == species }
        return candidates.map { c -> about.fold(1.0) { all, clue -> all * clue.of(c) } }
    }

    private fun note(view: BattleView, odds: (Candidate) -> Double) {
        clues.getOrPut(view.foe.id) { ArrayList() } += Clue(view.foe.species, odds)
    }

    private fun them(view: BattleView, c: Candidate, percent: Double): Fighter {
        val maxHp = c.stats.getValue(StatId.HP)
        return Estimates.opponent(view.foe, view, Estimates.Build.TYPICAL, view.foe.knownAbility ?: c.ability, view.foe.item ?: c.item, c.stats - StatId.HP)
            .copy(maxHp = maxHp, hp = ceil(percent / 100 * maxHp).toInt().coerceIn(1, maxHp))
    }

    private fun us(view: BattleView) = Estimates(view, NOTHING).us.copy(hp = ourHp.toInt().coerceAtLeast(1))

    private fun hitOnUs(view: BattleView, move: MoveInfo, left: Double) {
        val lost = ourHp - left
        // At 1 HP a Focus Sash or the like may have cut the damage short.
        if (tellsNothing(move) || lost <= 0 || left == 1.0) return
        val (target, percent, turn, crit) = Moment(us(view), theirPercent, TurnFacts(targetStillToMove = !weMoved, firstTurnOut = view.foe.firstTurnOut), crit)
        note(view) { c ->
            val hit = Damage.of(move, them(view, c, percent), target, view.field, turn, crit)
            if (hit.maxHits > 1) 1.0 else if (hit.blocked != null) UNLIKELY else closeness(lost, if (left <= 0) 0.0 else hit.min.toDouble(), hit.max.toDouble(), hit.max.toDouble())
        }
    }

    private fun hitOnThem(view: BattleView, move: MoveInfo, left: Double) {
        val lost = theirPercent - left
        if (tellsNothing(move) || lost <= 0 || left in 0.01..1.0) return
        val (user, percent, turn, crit) = Moment(us(view), theirPercent, TurnFacts(targetStillToMove = !theyMoved, firstTurnOut = view.active.firstTurnOut), crit)
        note(view) { c ->
            val target = them(view, c, percent)
            val hit = Damage.of(move, user, target, view.field, turn, crit)
            val scale = 100.0 / target.maxHp
            // Their HP is only shown in whole percents, before and after.
            if (hit.maxHits > 1) 1.0 else if (hit.blocked != null) UNLIKELY
            // A knockout only says that the damage was enough.
            else closeness(lost, if (left <= 0) 0.0 else hit.min * scale - 1, hit.max * scale + 1, hit.max * scale)
        }
    }

    private data class Moment(val fighter: Fighter, val theirPercent: Double, val turn: TurnFacts, val crit: Boolean)

    /** 1 inside the range a set could have done, falling quickly the further outside it is. */
    private fun closeness(seen: Double, low: Double, high: Double, size: Double): Double {
        val off = maxOf(low - seen, seen - high, 0.0) / size.coerceAtLeast(1.0)
        return exp(-(off / TOLERANCE) * (off / TOLERANCE)).coerceAtLeast(UNLIKELY)
    }

    /** Damage that doesn't depend on anybody's stats, or on something nobody announces, like Hidden Power's type. */
    private fun tellsNothing(move: MoveInfo) = move.status || move.id == "hiddenpower" || move.data.let { it.has("fixed") || it.has("ohko") }

    private fun order(view: BattleView, earlier: BattleEvent.Used, later: BattleEvent.Used) {
        first = null
        val ours = if (earlier.ours) earlier else later
        val theirs = if (earlier.ours) later else earlier
        if (ours.user != view.active.id || theirs.user != view.foe.id) return
        val us = us(view)
        note(view) { c ->
            val them = them(view, c, view.foe.hpPercent)
            if (Damage.priority(ours.move, us, view.field) != Damage.priority(theirs.move, them, view.field)) 1.0
            else when (Speed.goesFirst(Speed.of(us, them, view.field), Speed.of(them, us, view.field), view.field)) {
                null, earlier.ours -> 1.0
                else -> UNLIKELY
            }
        }
    }

    private companion object {
        /** What a contradiction multiplies a set's odds by. */
        const val UNLIKELY = 0.05
        /** Being off by this share of the damage makes a set about a third as likely. */
        const val TOLERANCE = 0.08
        val NOTHING = BattleInference()
    }
}
