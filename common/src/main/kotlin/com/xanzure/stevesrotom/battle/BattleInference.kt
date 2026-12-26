package com.xanzure.stevesrotom.battle

import com.cobblemon.mod.common.api.moves.MoveTemplate
import com.cobblemon.mod.common.api.pokemon.stats.Stat
import com.cobblemon.mod.common.api.pokemon.stats.Stats
import com.cobblemon.mod.common.client.CobblemonClient
import com.cobblemon.mod.common.client.battle.ClientBattlePokemon
import com.cobblemon.mod.common.pokemon.Pokemon
import java.util.UUID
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
 * Like [BattleScout], everything here is scoped to one battle and dropped when it
 * ends. Servers customise Pokémon heavily, so a figure measured from one Weavile
 * says nothing about the next one.
 */
object BattleInference {

    /** Showdown's damage roll spread, which is the residual uncertainty. */
    private const val MIN_ROLL = 0.85
    private const val MAX_ROLL = 1.0

    /**
     * Reject an inference that implies a stat this far outside the neutral
     * estimate. Beyond these bounds it is far likelier that we mis-attributed the
     * damage than that the opponent really is that extreme.
     */
    private const val SANITY_LOW = 0.4
    private const val SANITY_HIGH = 3.0

    /** A measured stat, bracketed by the unknown damage roll. */
    data class Measured(val low: Int, val high: Int, val samples: Int) {
        val mid: Int get() = (low + high) / 2
    }

    private var battleId: UUID? = null

    /** Opponent uuid -> measured physical / special attacking stat. */
    private val physical = mutableMapOf<UUID, Measured>()
    private val special = mutableMapOf<UUID, Measured>()

    /** Opponent uuid -> what we have learned about their Speed relative to ours. */
    private val fasterThan = mutableMapOf<UUID, Double>()
    private val slowerThan = mutableMapOf<UUID, Double>()

    /** State carried between decision points so damage can be attributed. */
    private var pendingMove: MoveTemplate? = null
    private var pendingAttacker: UUID? = null
    private var lastOurHp: Float? = null
    private var lastOurUuid: UUID? = null
    private var movesThisTurn = 0

    fun sync() {
        val current = CobblemonClient.battle?.battleId
        if (current != battleId) {
            battleId = current
            clear()
            battleId = current
        }
    }

    fun clear() {
        battleId = null
        physical.clear()
        special.clear()
        fasterThan.clear()
        slowerThan.clear()
        pendingMove = null
        pendingAttacker = null
        lastOurHp = null
        lastOurUuid = null
        movesThisTurn = 0
    }

    /**
     * Called by [BattleScout] whenever it attributes a move to a Pokémon.
     *
     * Records the opponent's move so the next HP change can be attributed to it,
     * and notes move order for the Speed comparison. Only a single opponent move
     * between decision points is usable — with two, we cannot tell which did what.
     */
    fun observeMove(template: MoveTemplate, attacker: ClientBattlePokemon, isOurs: Boolean) {
        sync()
        movesThisTurn++
        if (isOurs) {
            // They moved before us this turn, with no priority involved.
            if (pendingMove != null && pendingAttacker != null) {
                recordOrder(pendingAttacker!!, theyWentFirst = true, priority = pendingMove!!.priority)
            }
            return
        }
        if (pendingMove == null) {
            pendingMove = template
            pendingAttacker = attacker.uuid
        } else {
            // A second opponent move before we acted; damage is no longer attributable.
            pendingMove = null
            pendingAttacker = null
        }
    }

    /** Notes that our move landed first, which bounds their Speed from above. */
    fun observeOurMoveFirst(ourPriority: Int, opponent: ClientBattlePokemon?, ourSpeed: Double) {
        if (opponent == null || ourPriority != 0) return
        slowerThan[opponent.uuid] = ourSpeed
    }

    private fun recordOrder(attackerId: UUID, theyWentFirst: Boolean, priority: Int) {
        // Priority moves say nothing about raw Speed.
        if (priority != 0) return
        val ourSpeed = currentOurSpeed() ?: return
        if (theyWentFirst) fasterThan[attackerId] = ourSpeed else slowerThan[attackerId] = ourSpeed
    }

    private fun currentOurSpeed(): Double? {
        val battle = CobblemonClient.battle ?: return null
        val playerId = net.minecraft.client.Minecraft.getInstance().player?.uuid ?: return null
        val actor = battle.sides.flatMap { it.actors }.firstOrNull { it.uuid == playerId } ?: return null
        val active = actor.activePokemon.firstOrNull()?.battlePokemon ?: return null
        val real = actor.pokemon.firstOrNull { it.uuid == active.uuid } ?: return null
        return BattleMath.effectiveSpeed(
            real.getStat(Stats.SPEED).toDouble(),
            BattleMath.statusOf(real),
            active.statChanges[Stats.SPEED] ?: 0
        )
    }

    /**
     * Called at each decision point. Diffs our HP against the previous decision
     * and, if exactly one opponent move is responsible, measures their attack.
     */
    fun onDecision(ourActive: ClientBattlePokemon, ourPokemon: Pokemon, ourStatus: String?) {
        sync()

        val previousHp = lastOurHp
        val previousUuid = lastOurUuid
        val move = pendingMove
        val attackerId = pendingAttacker

        // Snapshot for next time before any early return.
        lastOurHp = ourActive.hpValue
        lastOurUuid = ourActive.uuid
        pendingMove = null
        pendingAttacker = null
        movesThisTurn = 0

        if (previousHp == null || previousUuid != ourActive.uuid) return
        if (move == null || attackerId == null) return
        if (move.power <= 0.0) return

        val attacker = findOpponent(attackerId) ?: return

        // Damage taken, less the chip we did to ourselves.
        val residual = BattleMath.residualPercent(ourStatus) / 100.0 * ourPokemon.maxHealth
        val lost = (previousHp - ourActive.hpValue) - residual
        if (lost <= 0.0) return

        measure(move, attacker, ourPokemon, ourActive, lost.toDouble())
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
        move: MoveTemplate,
        attacker: ClientBattlePokemon,
        defender: Pokemon,
        defenderActive: ClientBattlePokemon,
        observedDamage: Double
    ) {
        val physicalMove = move.damageCategory.name.equals("physical", true)
        val defStat = if (physicalMove) Stats.DEFENCE else Stats.SPECIAL_DEFENCE
        val atkStat = if (physicalMove) Stats.ATTACK else Stats.SPECIAL_ATTACK

        val effectiveness = TypeChart.against(move.elementalType, defender.types)
        if (effectiveness <= 0.0) return

        val stab = if (attacker.species.types.any {
                it.showdownId.equals(move.elementalType.showdownId, true)
            }) 1.5 else 1.0
        val burn = if (physicalMove && BattleMath.statusOf(attacker) == BattleMath.BURN) 0.5 else 1.0
        val modifier = stab * effectiveness * burn
        if (modifier <= 0.0) return

        val defence = defender.getStat(defStat) *
            BattleMath.boostMultiplier(defenderActive.statChanges[defStat] ?: 0)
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
        val existing = target[attacker.uuid]
        target[attacker.uuid] = if (existing == null) {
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
    fun attackStat(mon: ClientBattlePokemon, stat: Stat, pessimistic: Boolean): Int? {
        sync()
        val measured = when (stat) {
            Stats.ATTACK -> physical[mon.uuid]
            Stats.SPECIAL_ATTACK -> special[mon.uuid]
            else -> null
        } ?: return null
        return if (pessimistic) measured.high else measured.mid
    }

    fun measuredFor(mon: ClientBattlePokemon): Pair<Measured?, Measured?> {
        sync()
        return physical[mon.uuid] to special[mon.uuid]
    }

    /**
     * A Speed bound learned from move order, or null if we have not seen enough.
     * Returns the value our Speed was when the comparison was made.
     */
    fun speedBound(mon: ClientBattlePokemon): SpeedBound? {
        sync()
        val faster = fasterThan[mon.uuid]
        val slower = slowerThan[mon.uuid]
        if (faster == null && slower == null) return null
        return SpeedBound(atLeast = faster, atMost = slower)
    }

    data class SpeedBound(val atLeast: Double?, val atMost: Double?)

    private fun findOpponent(id: UUID): ClientBattlePokemon? {
        val battle = CobblemonClient.battle ?: return null
        return battle.sides
            .flatMap { it.actors }
            .flatMap { it.activePokemon }
            .mapNotNull { it.battlePokemon }
            .firstOrNull { it.uuid == id }
    }
}
