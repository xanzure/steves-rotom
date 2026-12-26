package com.xanzure.stevesrotom.brain

import kotlin.math.ceil

/** Statuses, the stat formula, and what a damage estimate means. */
object BattleMath {

    // Showdown ids, confirmed against Cobblemon's status definitions.
    const val BURN = "brn"
    const val PARALYSIS = "par"
    const val POISON = "psn"
    const val TOXIC = "tox"
    const val SLEEP = "slp"
    const val FROZEN = "frz"

    /** The standard stat formula, in whole numbers as the engine does it. [nature] is a percentage. */
    fun statFrom(base: Int, level: Int, iv: Int, ev: Int, nature: Int, isHp: Boolean): Int {
        val core = (2 * base + iv + ev / 4) * level / 100
        // Shedinja has one HP at every level.
        return if (isHp) (if (base == 1) 1 else core + level + 10) else (core + 5) * nature / 100
    }

    /** Hidden Power's type, which comes from whether each IV is odd. */
    fun hiddenPowerType(ivs: Map<String, Int>): String {
        val bits = listOf(StatId.HP, StatId.ATK, StatId.DEF, StatId.SPE, StatId.SPA, StatId.SPD)
            .mapIndexed { i, stat -> ((ivs[stat] ?: 31) and 1) shl i }.sum()
        return HIDDEN_POWER[bits * 15 / 63]
    }

    private val HIDDEN_POWER = listOf(
        "fighting", "flying", "poison", "ground", "rock", "bug", "ghost", "steel",
        "fire", "water", "grass", "electric", "psychic", "ice", "dragon", "dark"
    )

    /**
     * Damage as a percentage of the defender's **maximum** HP. Whether that knocks it
     * out depends on how much it has left, so ask [koAgainst].
     */
    data class Estimate(
        val minPercent: Double,
        val expectedPercent: Double,
        val maxPercent: Double,
        val effectiveness: Double,
        val isPhysical: Boolean
    ) {
        fun koAgainst(remainingPercent: Double): Ko = Ko(
            guaranteed = minPercent >= remainingPercent,
            possible = maxPercent >= remainingPercent,
            hits = if (expectedPercent <= 0.0) null else ceil(remainingPercent / expectedPercent).toInt()
        )
    }

    data class Ko(val guaranteed: Boolean, val possible: Boolean, val hits: Int?)
}
