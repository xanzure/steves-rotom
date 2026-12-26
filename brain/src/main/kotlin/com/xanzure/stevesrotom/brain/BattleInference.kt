package com.xanzure.stevesrotom.brain

import kotlin.math.floor

/**
 * Works out the opponent's real numbers by watching what they actually do.
 *
 * The advisor's worst failure was calling a one-shot survivable, because every
 * unknown about the opponent — EV training, held item, ability, nature — was
 * assumed away in the direction that flatters us. The previous fix was to assume
 * the worst instead, which is safe but permanently pessimistic.
 *
 * This is the better answer. When the opponent hits us we know our own defence
 * exactly, we know the move, and we can see precisely how much HP we lost. That
 * is one equation with one unknown, so the damage formula can be run backwards to
 * recover their effective attacking stat.
 *
 * The recovered figure is *effective*, and that is the point: whatever item,
 * ability or training is inflating their damage is folded into the number. We
 * never learn that they hold a Life Orb, but we learn that they hit 30% harder
 * than their base stats say, which is the part that actually matters.
 *
 * Everything here is scoped to one battle and dropped when it
 * ends. Servers customise Pokémon heavily, so a figure measured from one Weavile
 * says nothing about the next one.
 */
class BattleInference {

    private companion object {
        /** Showdown's damage roll spread, which is the residual uncertainty. */
        const val MIN_ROLL = 0.85
        const val MAX_ROLL = 1.0

        /**
         * Reject an inference that implies a stat this far outside the neutral
         * estimate. Beyond these bounds it is far likelier that we mis-attributed
         * the damage than that the opponent really is that extreme.
         */
        const val SANITY_LOW = 0.4
        const val SANITY_HIGH = 3.0
    }

    /** A measured stat, bracketed by the unknown damage roll. */
    data class Measured(val low: Int, val high: Int, val samples: Int) {
        val mid: Int get() = (low + high) / 2
    }

    /** Opponent id -> measured physical / special attacking stat. */
    private val physical = mutableMapOf<String, Measured>()
    private val special = mutableMapOf<String, Measured>()

    /** Opponent id -> what we have learned about their Speed relative to ours. */
    private val fasterThan = mutableMapOf<String, Double>()
    private val slowerThan = mutableMapOf<String, Double>()

    /** State carried between decision points so damage can be attributed. */
    private var pendingMove: MoveInfo? = null
    private var pendingAttacker: String? = null
    private var lastOurHp: Double? = null
    private var lastOurUuid: String? = null
    private var movesThisTurn = 0

    /**
     * Called by [BattleMemory] whenever a move is attributed to a Pokémon.
     *
     * Records the opponent's move so the next HP change can be attributed to it,
     * and notes move order for the Speed comparison. Only a single opponent move
     * between decision points is usable — with two, we cannot tell which did what.
     */
    fun observeMove(move: MoveInfo, userId: String, isOurs: Boolean, ourSpeed: Double?) {
        movesThisTurn++
        if (isOurs) {
            // They moved before us this turn, with no priority involved.
            if (pendingMove != null && pendingAttacker != null) {
                recordOrder(pendingAttacker!!, theyWentFirst = true, priority = pendingMove!!.priority, ourSpeed)
            }
            return
        }
        if (pendingMove == null) {
            pendingMove = move
            pendingAttacker = userId
        } else {
            // A second opponent move before we acted; damage is no longer attributable.
            pendingMove = null
            pendingAttacker = null
        }
    }

    private fun recordOrder(attackerId: String, theyWentFirst: Boolean, priority: Int, ourSpeed: Double?) {
        // Priority moves say nothing about raw Speed.
        if (priority != 0) return
        if (ourSpeed == null) return
        if (theyWentFirst) fasterThan[attackerId] = ourSpeed else slowerThan[attackerId] = ourSpeed
    }

    /**
     * Called at each decision point. Diffs our HP against the previous decision
     * and, if exactly one opponent move is responsible, measures their attack.
     */
    fun onDecision(ours: OwnMon, foe: FoeMon) {

        val previousHp = lastOurHp
        val previousUuid = lastOurUuid
        val move = pendingMove
        val attackerId = pendingAttacker

        // Snapshot for next time before any early return.
        lastOurHp = ours.hp
        lastOurUuid = ours.id
        pendingMove = null
        pendingAttacker = null
        movesThisTurn = 0

        if (previousHp == null || previousUuid != ours.id) return
        if (move == null || attackerId == null) return
        if (move.power <= 0.0) return

        // It may have switched out since; only the one on the field can be measured.
        if (foe.id != attackerId) return

        // Damage taken, less the chip we did to ourselves.
        val residual = BattleMath.residualPercent(ours.status) / 100.0 * ours.maxHp
        val lost = (previousHp - ours.hp) - residual
        if (lost <= 0.0) return

        measure(move, foe, ours, lost)
    }

    /**
     * Runs the damage formula backwards to recover the attacking stat.
     *
     * `damage = (floor(floor(floor(2L/5+2) * power * A / D) / 50) + 2) * modifier * roll`
     *
     * Everything except `A` and `roll` is known, so solving for `A` at each end of
     * the roll spread brackets the real value. A high roll implies a weaker
     * attacker and a low roll a stronger one, which is why the bounds invert.
     */
    private fun measure(
        move: MoveInfo,
        attacker: FoeMon,
        defender: OwnMon,
        observedDamage: Double
    ) {
        val physicalMove = move.physical
        val defStat = if (physicalMove) StatId.DEF else StatId.SPD
        val atkStat = if (physicalMove) StatId.ATK else StatId.SPA

        val effectiveness = TypeChart.against(move.type, defender.types)
        if (effectiveness <= 0.0) return

        val stab = if (move.type in attacker.types) 1.5 else 1.0
        val burn = if (physicalMove && attacker.status == BattleMath.BURN) 0.5 else 1.0
        val modifier = stab * effectiveness * burn
        if (modifier <= 0.0) return

        val defence = defender.stat(defStat) *
            BattleMath.boostMultiplier(defender.stage(defStat))
        val levelTerm = floor(2.0 * attacker.level / 5.0 + 2.0)
        if (levelTerm <= 0.0 || move.power <= 0.0) return

        // The forward formula floors three times, so one observed damage figure is
        // consistent with a band of attack stats even at a fixed roll:
        //
        //     base  = floor(inner / 50) + 2
        //     inner = floor(levelTerm * power * A / D)
        //
        // From an integer base we know only that
        //     50*(base-2) <= inner < 50*(base-1)
        // and that inner <= levelTerm*power*A/D < inner+1.
        //
        // Ignoring that upper slack under-reports the attacker by up to a whole
        // base unit — 50 in inner terms — which a round-trip test caught failing
        // on 7.6% of cases, always in the direction of flattering the opponent.
        val scale = defence / (levelTerm * move.power)
        val baseAtMaxRoll = observedDamage / (modifier * MAX_ROLL)
        val baseAtMinRoll = observedDamage / (modifier * MIN_ROLL)

        val innerMin = (baseAtMaxRoll - 2.0) * 50.0
        val innerMax = (baseAtMinRoll - 1.0) * 50.0 + 1.0
        if (innerMin <= 0.0 || innerMax <= 0.0) return

        val low = (innerMin * scale).let { if (it.isFinite() && it > 0) it.toInt() else return }
        val high = (innerMax * scale).let { if (it.isFinite() && it > 0) kotlin.math.ceil(it).toInt() else return }
        if (low > high) return

        // Sanity-check against the neutral estimate before trusting it.
        val neutral = BattleMath.estimateStat(attacker, atkStat).toDouble()
        val midpoint = (low + high) / 2.0
        if (midpoint < neutral * SANITY_LOW || midpoint > neutral * SANITY_HIGH) return

        val target = if (physicalMove) physical else special
        val existing = target[attacker.id]
        target[attacker.id] = if (existing == null) {
            Measured(low, high, 1)
        } else {
            // Intersect with what we already knew; repeated hits narrow the range.
            val newLow = maxOf(existing.low, low)
            val newHigh = minOf(existing.high, high)
            if (newLow <= newHigh) Measured(newLow, newHigh, existing.samples + 1)
            else Measured(low, high, 1)   // contradiction: trust the newer reading
        }
    }

    /**
     * The measured attacking stat for this Pokémon, if we have seen it attack.
     * [pessimistic] returns the top of the range, for survival decisions.
     */
    fun attackStat(mon: FoeMon, stat: String, pessimistic: Boolean): Int? {
        val measured = when (stat) {
            StatId.ATK -> physical[mon.id]
            StatId.SPA -> special[mon.id]
            else -> null
        } ?: return null
        return if (pessimistic) measured.high else measured.mid
    }

    fun measuredFor(mon: FoeMon): Pair<Measured?, Measured?> {
        return physical[mon.id] to special[mon.id]
    }

    /**
     * A Speed bound learned from move order, or null if we have not seen enough.
     * Returns the value our Speed was when the comparison was made.
     */
    fun speedBound(mon: FoeMon): SpeedBound? {
        val faster = fasterThan[mon.id]
        val slower = slowerThan[mon.id]
        if (faster == null && slower == null) return null
        return SpeedBound(atLeast = faster, atMost = slower)
    }

    data class SpeedBound(val atLeast: Double?, val atMost: Double?)
}
