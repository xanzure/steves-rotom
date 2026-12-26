package com.xanzure.stevesrotom.battle

import com.cobblemon.mod.common.api.moves.MoveTemplate
import com.cobblemon.mod.common.api.pokemon.stats.Stat
import com.cobblemon.mod.common.api.pokemon.stats.Stats
import com.cobblemon.mod.common.api.types.ElementalType
import com.cobblemon.mod.common.client.battle.ClientBattlePokemon
import com.cobblemon.mod.common.pokemon.Pokemon
import kotlin.math.floor

/**
 * Stat and damage maths.
 *
 * Our own side is exact — [Pokemon.getStat] resolves real IVs, EVs and nature
 * through Cobblemon's own stat provider. The opponent is an estimate: only their
 * species, level, status and stat stages are sent to clients, so their IVs, EVs,
 * nature, ability and held item are genuinely unknowable.
 *
 * ### Why estimates are asymmetric
 *
 * An earlier version assumed an untrained, itemless, ability-less opponent and
 * never considered a critical hit. Every one of those assumptions errs in the
 * same direction — towards "you will survive" — and they stack. Against a trained
 * gym Pokémon the combined underestimate was large enough to call a one-shot
 * survivable.
 *
 * So incoming damage is now modelled with [Stance.WORST]: fully trained, a
 * beneficial nature, headroom for an unseen item or ability, the top damage roll,
 * and a critical hit. That is deliberately harsh. Being told to play around a hit
 * that does not land costs a turn; being told you survive one that kills costs the
 * battle.
 *
 * Outgoing damage keeps both bounds: the low bound assumes the opponent invested
 * in HP, the high bound assumes they did not.
 */
object BattleMath {

    /** Assumed opponent IV when we cannot see the real one. */
    private const val ASSUMED_IV = 31

    private const val EV_UNTRAINED = 0
    private const val EV_TRAINED = 252

    /**
     * Headroom for what we simply cannot see: a held item (Life Orb is +30%,
     * Choice Band +50%), or an offensive ability. Not a fudge factor — a stand-in
     * for a real, common, and invisible source of damage.
     */
    private const val UNKNOWN_MULTIPLIER = 1.3

    /** Critical hits are 1.5x in current generations. */
    private const val CRIT_MULTIPLIER = 1.5

    /** Showdown's damage roll spread. */
    private const val MIN_ROLL = 0.85
    private const val MAX_ROLL = 1.0

    /**
     * How charitable to be about an opponent we cannot inspect.
     *
     * [LIKELY] is the honest middle: untrained, neutral, average roll.
     * [WORST] is what we gate survival on.
     */
    enum class Stance { LIKELY, WORST }

    /**
     * Standard stat formula, Gen 3 onwards.
     * HP uses a different constant tail to the other five stats.
     */
    fun statFrom(base: Int, level: Int, iv: Int, ev: Int, natureMod: Double, isHp: Boolean): Int {
        val core = floor((2.0 * base + iv + floor(ev / 4.0)) * level / 100.0)
        return if (isHp) {
            (core + level + 10).toInt()
        } else {
            floor((core + 5) * natureMod).toInt()
        }
    }

    fun estimateStat(
        target: ClientBattlePokemon,
        stat: Stat,
        natureMod: Double = 1.0,
        ev: Int = EV_UNTRAINED
    ): Int {
        val base = target.species.baseStats[stat] ?: return 1
        return statFrom(base, target.level, ASSUMED_IV, ev, natureMod, stat == Stats.HP)
            .coerceAtLeast(1)
    }

    /** Stat stage multiplier. Stages run -6..+6 and are visible for both sides. */
    fun boostMultiplier(stage: Int): Double {
        val s = stage.coerceIn(-6, 6)
        return if (s >= 0) (2.0 + s) / 2.0 else 2.0 / (2.0 - s)
    }

    private fun stageOf(mon: ClientBattlePokemon?, stat: Stat): Int =
        mon?.statChanges?.get(stat) ?: 0

    /**
     * A damage estimate as a percentage of the defender's **maximum** HP.
     *
     * Knockout questions are not answered here, because they depend on how much
     * HP the defender has left — see [koAgainst].
     */
    data class Estimate(
        val minPercent: Double,
        val expectedPercent: Double,
        val maxPercent: Double,
        val effectiveness: Double,
        val isPhysical: Boolean
    ) {
        /**
         * Whether this kills a defender sitting on [remainingPercent] of its max HP.
         *
         * This is the fix for the advisor's worst early bug: it compared damage
         * against 100% and so could never tell that a damaged opponent was
         * finishable, which made it set up in front of Pokémon it could have killed.
         */
        fun koAgainst(remainingPercent: Double): Ko = Ko(
            guaranteed = minPercent >= remainingPercent,
            possible = maxPercent >= remainingPercent,
            hits = if (expectedPercent <= 0.0) null
            else kotlin.math.ceil(remainingPercent / expectedPercent).toInt()
        )
    }

    data class Ko(val guaranteed: Boolean, val possible: Boolean, val hits: Int?)

    /**
     * Damage we would deal with [move], from our real [attacker] into the estimated
     * [defender].
     *
     * The low bound assumes the defender invested in HP and the roll was poor; the
     * high bound assumes neither. Returns null for status moves.
     */
    fun damageDealt(
        move: MoveTemplate,
        attacker: Pokemon,
        attackerActive: ClientBattlePokemon?,
        defender: ClientBattlePokemon
    ): Estimate? {
        if (move.power <= 0.0) return null

        val effectiveness = TypeChart.against(move.elementalType, defender.species)
        val physical = move.damageCategory.name.equals("physical", true)
        if (effectiveness == 0.0) return Estimate(0.0, 0.0, 0.0, 0.0, physical)

        val atkStat = if (physical) Stats.ATTACK else Stats.SPECIAL_ATTACK
        val defStat = if (physical) Stats.DEFENCE else Stats.SPECIAL_DEFENCE

        val attack = attacker.getStat(atkStat) * boostMultiplier(stageOf(attackerActive, atkStat))
        val stab = if (attacker.types.any { sameType(it, move.elementalType) }) 1.5 else 1.0
        val burn = if (physical && isBurned(attacker)) 0.5 else 1.0
        val multiplier = stab * effectiveness * burn

        // Conservative bound: they invested in the relevant defence and in HP.
        val defHigh = estimateStat(defender, defStat, 1.1, EV_TRAINED) *
            boostMultiplier(stageOf(defender, defStat))
        val hpHigh = estimateStat(defender, Stats.HP, ev = EV_TRAINED)
        // Optimistic bound: untrained.
        val defLow = estimateStat(defender, defStat) * boostMultiplier(stageOf(defender, defStat))
        val hpLow = estimateStat(defender, Stats.HP)

        val low = rawDamage(attacker.level, move.power, attack, defHigh, multiplier, MIN_ROLL)
        val mid = rawDamage(attacker.level, move.power, attack, defLow, multiplier, (MIN_ROLL + MAX_ROLL) / 2)
        val high = rawDamage(attacker.level, move.power, attack, defLow, multiplier, MAX_ROLL)

        return Estimate(
            minPercent = low / hpHigh.coerceAtLeast(1) * 100.0,
            expectedPercent = mid / hpLow.coerceAtLeast(1) * 100.0,
            maxPercent = high / hpLow.coerceAtLeast(1) * 100.0,
            effectiveness = effectiveness,
            isPhysical = physical
        )
    }

    /**
     * Damage an opponent's [move] would deal to us.
     *
     * Under [Stance.WORST] this assumes a trained, beneficially-natured attacker
     * holding something we cannot see, rolling high, and landing a critical hit
     * (which also ignores our defensive boosts). That is the number survival
     * decisions are gated on.
     */
    fun damageTaken(
        move: MoveTemplate,
        attacker: ClientBattlePokemon,
        defender: Pokemon,
        defenderActive: ClientBattlePokemon?,
        stance: Stance = Stance.WORST,
        crit: Boolean = false
    ): Estimate? {
        if (move.power <= 0.0) return null

        val effectiveness = TypeChart.against(move.elementalType, defender.types)
        val physical = move.damageCategory.name.equals("physical", true)
        if (effectiveness == 0.0) return Estimate(0.0, 0.0, 0.0, 0.0, physical)

        val atkStat = if (physical) Stats.ATTACK else Stats.SPECIAL_ATTACK
        val defStat = if (physical) Stats.DEFENCE else Stats.SPECIAL_DEFENCE

        val worst = stance == Stance.WORST
        val natureMod = if (worst) 1.1 else 1.0
        val ev = if (worst) EV_TRAINED else EV_UNTRAINED

        // If we have watched this Pokémon attack, use what we measured instead of
        // what we assumed. A measured figure already contains their item, ability
        // and training, so the guesswork multipliers below are skipped for it.
        val measured = BattleInference.attackStat(attacker, atkStat, pessimistic = worst)
        val baseAttack = measured?.toDouble() ?: estimateStat(attacker, atkStat, natureMod, ev).toDouble()
        val attack = baseAttack * boostMultiplier(stageOf(attacker, atkStat))

        // A critical hit ignores the defender's positive defensive stages.
        val defStage = stageOf(defenderActive, defStat)
        val effectiveDefStage = if (crit && defStage > 0) 0 else defStage
        val defence = defender.getStat(defStat) * boostMultiplier(effectiveDefStage)

        val stab = if (attacker.species.types.any { sameType(it, move.elementalType) }) 1.5 else 1.0
        val burn = if (physical && statusOf(attacker) == BURN) 0.5 else 1.0
        // Item/ability headroom is part of the worst case; a crit is asked for
        // separately, so the survival gate is not permanently pinned to a 1-in-24
        // event while still being able to warn about one. Once the stat has been
        // measured the headroom is dropped — it is already inside the measurement,
        // and applying it again would double-count the same item.
        val unseen = if (worst && measured == null) UNKNOWN_MULTIPLIER else 1.0
        val critMod = if (crit) CRIT_MULTIPLIER else 1.0
        val multiplier = stab * effectiveness * burn * unseen * critMod

        val hp = defender.maxHealth.coerceAtLeast(1)
        fun pct(roll: Double) =
            rawDamage(attacker.level, move.power, attack, defence, multiplier, roll) / hp * 100.0

        return Estimate(
            minPercent = pct(MIN_ROLL),
            expectedPercent = pct((MIN_ROLL + MAX_ROLL) / 2.0),
            maxPercent = pct(MAX_ROLL),
            effectiveness = effectiveness,
            isPhysical = physical
        )
    }

    private fun rawDamage(
        level: Int,
        power: Double,
        attack: Double,
        defence: Double,
        multiplier: Double,
        roll: Double
    ): Double {
        val base = floor(floor(floor(2.0 * level / 5.0 + 2.0) * power * attack / defence) / 50.0) + 2.0
        return base * multiplier * roll
    }

    private fun sameType(a: ElementalType, b: ElementalType) =
        a.showdownId.equals(b.showdownId, ignoreCase = true)

    // ---- Status ------------------------------------------------------------
    // Showdown ids, confirmed against Cobblemon's status definitions.
    const val BURN = "brn"
    const val PARALYSIS = "par"
    const val POISON = "psn"
    const val TOXIC = "tox"
    const val SLEEP = "slp"
    const val FROZEN = "frz"

    fun statusOf(pokemon: Pokemon): String? =
        runCatching { pokemon.status?.status?.showdownName }.getOrNull()

    fun statusOf(mon: ClientBattlePokemon?): String? =
        runCatching { mon?.status?.showdownName }.getOrNull()

    private fun isBurned(pokemon: Pokemon): Boolean = statusOf(pokemon) == BURN

    fun isIncapacitated(status: String?): Boolean = status == SLEEP || status == FROZEN

    /**
     * Speed after paralysis and stat stages. Move order feeds every downstream
     * decision, so missing the paralysis halving silently inverts the advice.
     */
    fun effectiveSpeed(base: Double, status: String?, stage: Int): Double {
        val boosted = base * boostMultiplier(stage)
        return if (status == PARALYSIS) boosted * 0.5 else boosted
    }

    /** Residual damage per turn from status, as a percentage of max HP. */
    fun residualPercent(status: String?): Double = when (status) {
        BURN, POISON, TOXIC -> 100.0 / 16.0
        else -> 0.0
    }

    /** Current HP as a percentage of maximum. Works for either side. */
    fun hpPercent(mon: ClientBattlePokemon): Double =
        when {
            // Opponents are sent as a 0-1 fraction; only our own side carries real HP.
            !mon.isHpFlat -> mon.hpValue * 100.0
            mon.maxHp <= 0f -> 0.0
            else -> mon.hpValue / mon.maxHp * 100.0
        }

    /** Current HP as a percentage, for one of our own party members. */
    fun hpPercent(pokemon: Pokemon): Double =
        if (pokemon.maxHealth <= 0) 0.0
        else pokemon.currentHealth.toDouble() / pokemon.maxHealth * 100.0
}
