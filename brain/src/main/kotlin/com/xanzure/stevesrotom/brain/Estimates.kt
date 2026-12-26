package com.xanzure.stevesrotom.brain

import com.xanzure.stevesrotom.brain.BattleMath.Estimate
import kotlin.math.ceil

/**
 * Applies the exact calculators to a battle where the opponent is only partly known.
 *
 * Our own side goes in as it is. The opponent's training, ability and item are
 * hidden, so each question is answered for several versions of it that fit what has
 * been seen, and the answers become the low, expected and high ends of an estimate.
 */
class Estimates(val view: BattleView, private val inference: BattleInference) {

    /** How the hidden half of the opponent is filled in. */
    enum class Build {
        /** Trained to take hits: full HP and defences. */
        BULKY,
        /** Effort spread evenly, neutral nature. A wild Pokémon has none and average IVs. */
        TYPICAL,
        /** Nothing in HP or defences. */
        FRAIL,
        /** Trained to deal damage, with a helpful nature. */
        STRONG
    }

    enum class Stance { LIKELY, WORST }

    private val foe = view.foe
    private val field = view.field
    /** Empty string stands for "an ability that does not matter". */
    private val abilities = foe.abilities.ifEmpty { listOf("") }

    val us: Fighter = fighter(view.active)

    fun fighter(mon: OwnMon) = Fighter(
        mon.species, mon.types, mon.level, ceil(mon.hp).toInt(), mon.maxHp, mon.stats, mon.boosts, mon.status,
        mon.ability, mon.item, mon.volatiles, mon.weightKg, mon.gender, mon.friendship, mon.tera, mon.originalTypes,
        view.ourSide, view.ourFainted, mon.toxicTurns
    )

    fun them(
        build: Build = Build.TYPICAL,
        ability: String = foe.knownAbility ?: "",
        item: String = foe.item ?: UNSEEN,
        stats: Map<String, Int> = emptyMap()
    ): Fighter = opponent(foe, view, build, ability, item, speedFrom(inference) + stats)

    private fun speedFrom(inference: BattleInference): Map<String, Int> {
        val guess = stat(foe, StatId.SPE, Build.TYPICAL)
        return mapOf(StatId.SPE to (inference.speedBound(foe)?.clamp(guess) ?: guess))
    }

    /** Damage our [user] would deal, or null for a move that never deals any. */
    fun dealt(move: MoveInfo, user: OwnMon = view.active): Estimate? {
        if (move.status) return null
        val attacker = if (user === view.active) us else fighter(user)
        val turn = TurnFacts(
            targetStillToMove = movesFirst(move, attacker, null),
            firstTurnOut = user.firstTurnOut
        )
        fun against(build: Build) = abilities.map { ability ->
            val target = them(build, ability)
            target to Damage.of(move, attacker, target, field, turn)
        }
        fun percent(target: Fighter, result: Damage.Result, damage: Double) =
            afterSurvival(damage, target, result, attacker) / target.maxHp * 100.0

        val typical = against(Build.TYPICAL)
        return Estimate(
            minPercent = against(Build.BULKY).minOf { (t, r) -> percent(t, r, r.min.toDouble()) },
            expectedPercent = typical.map { (t, r) -> percent(t, r, r.average) }.average(),
            maxPercent = against(Build.FRAIL).maxOf { (t, r) -> percent(t, r, r.max.toDouble()) },
            effectiveness = typical.maxOf { (_, r) -> if (r.blocked != null) 0.0 else r.effectiveness },
            isPhysical = typical.first().second.physical
        )
    }

    /**
     * Damage the opponent's [move] would deal to [defender]. [Stance.WORST] assumes
     * full training and, while its item is unknown, a Life Orb. Once we have been hit
     * the measured stat replaces the assumption, item and all.
     */
    fun taken(move: MoveInfo, defender: OwnMon, stance: Stance, crit: Boolean = false): Estimate? {
        if (move.status) return null
        val target = if (defender === view.active) us else fighter(defender)
        val worst = stance == Stance.WORST
        val stat = if (move.physical) StatId.ATK else StatId.SPA
        val measured = inference.attackStat(foe, stat, pessimistic = worst)
        val build = if (worst) Build.STRONG else Build.TYPICAL
        // Body Press hits with Defence, so "trained to attack" means trained in that.
        val other = move.data["atkStat"]?.takeIf { worst }?.let { mapOf(it to stat(foe, it, Build.BULKY)) }.orEmpty()
        val attackers = when {
            measured != null -> listOf(them(build, stats = mapOf(stat to measured)))
            else -> abilities.map { them(build, it, foe.item ?: if (worst) "lifeorb" else UNSEEN, other) }
        }
        val turn = TurnFacts(firstTurnOut = foe.firstTurnOut)
        val results = attackers.map { it to Damage.of(move, it, target, field, turn, crit) }
        fun percent(user: Fighter, r: Damage.Result, damage: Double) = afterSurvival(damage, target, r, user) / target.maxHp * 100.0
        return Estimate(
            minPercent = inference.measured(foe, stat)?.takeIf { !worst }?.let { range ->
                val weakest = them(build, stats = mapOf(stat to range.low))
                Damage.of(move, weakest, target, field, turn, crit).let { percent(weakest, it, it.min.toDouble()) }
            } ?: results.minOf { (u, r) -> percent(u, r, r.min.toDouble()) },
            expectedPercent = results.map { (u, r) -> percent(u, r, r.average) }.average(),
            maxPercent = results.maxOf { (u, r) -> percent(u, r, r.max.toDouble()) },
            effectiveness = results.maxOf { (_, r) -> if (r.blocked != null) 0.0 else r.effectiveness },
            isPhysical = results.first().second.physical
        )
    }

    /** Sturdy and Focus Sash leave 1 HP when a single hit would take a full bar. */
    private fun afterSurvival(damage: Double, target: Fighter, result: Damage.Result, user: Fighter): Double {
        if (target.hp < target.maxHp || result.maxHits > 1 || damage < target.maxHp) return damage
        val m = Matchup(user, target, field, false)
        return if (m.targetAbility == "sturdy" || m.targetItem == "focussash") target.maxHp - 1.0 else damage
    }

    val ourSpeed: Int get() = Speed.of(us, them(), view.field)
    val theirSpeed: Int get() = Speed.of(them(), us, view.field)

    /**
     * Whether we act before the opponent, who is assumed to pick an ordinary move
     * unless [theirMove] says otherwise. Ties count as moving second.
     */
    fun movesFirst(move: MoveInfo, user: Fighter = us, theirMove: MoveInfo? = null): Boolean {
        val target = them()
        val ours = Damage.priority(move, user, field)
        val theirs = theirMove?.let { Damage.priority(it, target, field) } ?: 0
        if (ours != theirs) return ours > theirs
        return Speed.goesFirst(Speed.of(user, target, field), Speed.of(target, user, field), field) == true
    }

    /** HP lost at the end of this turn as a percentage, negative when it heals. */
    fun ourResidual(): Double = (us.hp - EndOfTurn.hpAfter(us, them(), field).first) * 100.0 / us.maxHp
    fun theirResidual(): Double = them().let { (it.hp - EndOfTurn.hpAfter(it, us, field).first) * 100.0 / it.maxHp }

    /** HP a healing move would really restore, as a percentage of our maximum. */
    fun healed(move: MoveInfo): Double = cap(Healing.restored(move, us, them(), field))

    /** Drain, recoil and item costs of attacking with [move], as a percentage of our maximum HP. */
    fun ownCost(move: MoveInfo, estimate: Estimate?): Double {
        val target = them()
        val dealt = ((estimate?.expectedPercent ?: 0.0) / 100.0 * target.maxHp).toInt().coerceAtMost(target.hp)
        return cap(Healing.fromAttacking(move, us, target, field, dealt))
    }

    private fun cap(change: Int) = change.coerceIn(-us.hp, us.maxHp - us.hp) * 100.0 / us.maxHp

    /** Percentage of its HP [mon] loses to hazards by coming in. */
    fun entryCost(mon: OwnMon): Double = fighter(mon).let { Healing.entryHazards(it, field) * 100.0 / it.maxHp }

    companion object {
        /** An item nobody has seen: enough for Knock Off, but with no effect of its own. */
        const val UNSEEN = "unseen"

        /** An opponent's stat for one assumed [build], before stages. */
        fun stat(foe: FoeMon, id: String, build: Build): Int {
            val helps = when (build) {
                Build.BULKY -> id == StatId.HP || id == StatId.DEF || id == StatId.SPD
                Build.STRONG -> id == StatId.ATK || id == StatId.SPA
                else -> false
            }
            // 510 effort points over six stats.
            val ev = if (!foe.trained) 0 else if (helps) 252 else if (build == Build.TYPICAL) 84 else 0
            val iv = if (!foe.trained && build == Build.TYPICAL) 15 else 31
            return BattleMath.statFrom(foe.baseStats[id] ?: 1, foe.level, iv, ev, if (helps) 110 else 100, id == StatId.HP).coerceAtLeast(1)
        }

        internal fun opponent(
            foe: FoeMon, view: BattleView, build: Build, ability: String, item: String, stats: Map<String, Int> = emptyMap()
        ): Fighter {
            val maxHp = stat(foe, StatId.HP, build)
            val full = listOf(StatId.ATK, StatId.DEF, StatId.SPA, StatId.SPD, StatId.SPE).associateWith { stat(foe, it, build) } + stats
            return Fighter(
                foe.species, foe.types, foe.level, ceil(foe.hpPercent / 100.0 * maxHp).toInt().coerceIn(1, maxHp), maxHp,
                full, foe.boosts, foe.status, ability, item, foe.volatiles, foe.weightKg, foe.gender,
                tera = foe.tera, originalTypes = foe.originalTypes, side = view.theirSide,
                faintedAllies = view.theirFainted, toxicTurns = foe.toxicTurns
            )
        }
    }
}
