package com.xanzure.stevesrotom.brain

/** Something that happened in the battle, in the order it was shown. */
sealed interface BattleEvent {
    data class Used(val user: String, val ours: Boolean, val move: MoveInfo) : BattleEvent
    /**
     * A Pokémon's HP changed: HP points for ours, percent for theirs.
     * @param byMove true when an attack did it, rather than poison, recoil, weather or healing
     */
    data class Hp(val target: String, val ours: Boolean, val left: Double, val byMove: Boolean) : BattleEvent
    /** The next hit is a critical one. */
    data object Crit : BattleEvent
    /** Stats, status, items, abilities or the field changed, so the last view is out of date. */
    data object Changed : BattleEvent
}

/**
 * Works out the opponent's real numbers from what it does.
 *
 * When it hits us we know our own side, the move and the exact HP lost, so the only
 * unknown is its attacking stat. The exact calculator is searched for the stats that
 * could have caused that damage. The answer is an *effective* stat: training, nature
 * and anything unseen that boosts the hit are folded into it, which is what the next
 * prediction needs.
 *
 * Which of us moves first bounds its Speed in the same way. All of it is about one
 * Pokémon in one battle and is dropped afterwards.
 */
class BattleInference {

    /** The attacking stats that fit every hit so far. */
    data class Measured(val low: Int, val high: Int, val samples: Int, private val basis: String) {
        val mid: Int get() = (low + high) / 2
        /** False once a new ability or item is known, because it was folded into this number. */
        internal fun fits(foe: FoeMon) = basis == basisOf(foe)
    }

    /** Limits on a Speed stat before stages, from move order. */
    data class SpeedBound(val atLeast: Int?, val atMost: Int?) {
        fun clamp(guess: Int): Int = when {
            atLeast != null && guess < atLeast -> atLeast
            atMost != null && guess > atMost -> atMost
            else -> guess
        }
    }

    private val attack = mutableMapOf<Pair<String, String>, Measured>()
    private val speed = mutableMapOf<String, SpeedBound>()

    /** The situation at the last decision, which this turn's events are read against. */
    private var before: BattleView? = null
    /** True once something has happened that [before] does not show. */
    private var stale = false
    private var ourHp = 0.0
    private var first: BattleEvent.Used? = null
    private var weMoved = false
    /** The opponent's attack that the next loss of HP belongs to. */
    private var attackOnUs: MoveInfo? = null
    private var crit = false

    fun onDecision(view: BattleView) {
        before = view
        stale = false
        ourHp = view.active.hp
        first = null
        weMoved = false
        attackOnUs = null
        crit = false
    }

    fun observe(event: BattleEvent) {
        val view = before ?: return
        when (event) {
            is BattleEvent.Changed -> stale = true
            is BattleEvent.Crit -> crit = true
            is BattleEvent.Used -> {
                first?.let { if (it.ours != event.ours) compareSpeed(view, it, event) }
                if (first == null) first = event
                if (event.ours) weMoved = true
                attackOnUs = event.move.takeIf { !event.ours && event.user == view.foe.id }
                crit = false
            }
            is BattleEvent.Hp -> if (event.ours && event.target == view.active.id) {
                val move = attackOnUs
                // Only the first hit of a move is measured; later ones may differ.
                if (event.byMove && move != null) {
                    if (!stale && event.left > 1) measure(view, move, (ourHp - event.left).toInt())
                    attackOnUs = null
                }
                ourHp = event.left
            }
        }
    }

    private fun measure(view: BattleView, move: MoveInfo, lost: Int) {
        val data = move.data
        // These do not depend on the user's own attacking stat.
        if (lost <= 0 || move.status || data.has("fixed") || data.has("ohko") || data.has("atkFrom") || data.has("atkStat")) return
        val foe = view.foe
        val target = Estimates(view, BattleInference()).us.copy(hp = ourHp.toInt())
        val turn = TurnFacts(targetStillToMove = !weMoved, firstTurnOut = foe.firstTurnOut)
        val key = if (move.physical) StatId.ATK else StatId.SPA
        fun hit(stat: Int) = Damage.of(
            move, Estimates.opponent(foe, view, Estimates.Build.TYPICAL, foe.knownAbility ?: "", foe.item ?: Estimates.UNSEEN, mapOf(key to stat)),
            target, view.field, turn, crit
        )
        val guess = Estimates.stat(foe, key, Estimates.Build.TYPICAL)
        if (hit(guess).let { it.blocked != null || it.physical != move.physical }) return

        // Damage only rises with the stat, so both ends can be found by halving.
        val limit = guess * 3
        val low = firstWhere(1, limit) { hit(it).rolls.last() >= lost } ?: return
        val high = (firstWhere(1, limit) { hit(it).rolls.first() > lost } ?: (limit + 1)) - 1
        // Far outside what training allows means something else is going on, so ignore it.
        if (low > high || low > limit * 0.9 || low < guess * 0.4) return

        val found = Measured(low, high, 1, basisOf(foe))
        val known = attack[foe.id to key]?.takeIf { it.fits(foe) }
        attack[foe.id to key] = if (known != null && maxOf(known.low, low) <= minOf(known.high, high)) {
            found.copy(low = maxOf(known.low, low), high = minOf(known.high, high), samples = known.samples + 1)
        } else found // the newer reading wins a contradiction
    }

    private fun compareSpeed(view: BattleView, first: BattleEvent.Used, second: BattleEvent.Used) {
        val ours = if (first.ours) first else second
        val theirs = if (first.ours) second else first
        this.first = null
        if (stale || ours.user != view.active.id || theirs.user != view.foe.id || "trickroom" in view.field.rooms) return
        val foe = view.foe
        fun them(stat: Int) = Estimates.opponent(
            foe, view, Estimates.Build.TYPICAL, foe.knownAbility ?: "", foe.item ?: Estimates.UNSEEN, mapOf(StatId.SPE to stat)
        )
        val us = Estimates(view, BattleInference()).us
        val someone = them(100)
        if (Damage.priority(ours.move, us, view.field) != Damage.priority(theirs.move, someone, view.field)) return
        val limit = Speed.of(us, someone, view.field)
        val old = speed[foe.id] ?: SpeedBound(null, null)
        var next = if (first.ours) {
            val above = firstWhere(1, 5000) { Speed.of(them(it), us, view.field) > limit } ?: return
            old.copy(atMost = minOf(old.atMost ?: Int.MAX_VALUE, above - 1))
        } else {
            val reach = firstWhere(1, 5000) { Speed.of(them(it), us, view.field) >= limit } ?: return
            old.copy(atLeast = maxOf(old.atLeast ?: 0, reach))
        }
        // Contradiction: keep only what we just saw.
        if (next.atLeast != null && next.atMost != null && next.atLeast!! > next.atMost!!) {
            next = if (first.ours) SpeedBound(null, next.atMost) else SpeedBound(next.atLeast, null)
        }
        speed[foe.id] = next
    }

    /** The smallest value in the range for which [test] holds, given that it stays true from there on. */
    private inline fun firstWhere(from: Int, to: Int, test: (Int) -> Boolean): Int? {
        var low = from
        var high = to + 1
        while (low < high) {
            val middle = (low + high) / 2
            if (test(middle)) high = middle else low = middle + 1
        }
        return low.takeIf { it <= to }
    }

    /** The measured attacking stat, or null. [pessimistic] gives the top of the range. */
    fun attackStat(foe: FoeMon, stat: String, pessimistic: Boolean): Int? =
        measured(foe, stat)?.let { if (pessimistic) it.high else it.mid }

    fun measured(foe: FoeMon, stat: String): Measured? = attack[foe.id to stat]?.takeIf { it.fits(foe) }

    fun speedBound(foe: FoeMon): SpeedBound? = speed[foe.id]

    private companion object {
        fun basisOf(foe: FoeMon) = "${foe.knownAbility}/${foe.item}"
    }
}
