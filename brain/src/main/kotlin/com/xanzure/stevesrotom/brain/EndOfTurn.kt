package com.xanzure.stevesrotom.brain

import com.xanzure.stevesrotom.brain.Matchup.Companion.RAIN
import com.xanzure.stevesrotom.brain.Matchup.Companion.SUN

/**
 * HP gained and lost when the turn ends: weather, status, Leftovers and so on.
 * Both Pokémon are followed together, because Leech Seed moves HP between them.
 */
object EndOfTurn {

    /** HP for each side once the turn has ended, in the engine's order of effects. */
    fun hpAfter(first: Fighter, second: Fighter, field: Field): Pair<Int, Int> {
        val a = Body(first, second, field)
        val b = Body(second, first, field)
        a.other = b
        b.other = a
        val faster = if (Speed.of(second, first, field) > Speed.of(first, second, field)) listOf(b, a) else listOf(a, b)
        for (effect in STEPS) faster.forEach { if (it.hp > 0) it.effect() }
        return a.hp to b.hp
    }

    private class Body(val f: Fighter, foe: Fighter, val field: Field) {
        val m = Matchup(f, foe, field, false)
        val ability = m.userAbility
        val item = m.userItem
        var hp = f.hp
        var status = f.status
        private var berryLeft = canEat(foe)
        lateinit var other: Body

        fun part(n: Int) = (f.maxHp / n).coerceAtLeast(1)

        /** Returns the HP actually lost. */
        fun hurt(amount: Int): Int {
            if (hp <= 0 || ability == "magicguard") return 0
            val lost = amount.coerceIn(1, hp)
            hp -= lost
            return lost
        }

        fun heal(amount: Int) {
            if (hp > 0 && "healblock" !in f.volatiles) hp = (hp + amount.coerceAtLeast(1)).coerceAtMost(f.maxHp)
        }

        private fun canEat(foe: Fighter) = foe.ability !in setOf("unnerve", "asone", "asoneglastrier", "asonespectrier")

        /** Eats a healing berry once HP is low enough. */
        fun snack() {
            if (hp <= 0 || !berryLeft || "healblock" in f.volatiles) return
            val low = hp <= f.maxHp / 2.0
            val veryLow = hp <= f.maxHp / 4.0 || (low && ability == "gluttony")
            val amount = when (item) {
                "sitrusberry" -> if (low) part(4) else return
                "oranberry" -> if (low) 10 else return
                "figyberry", "wikiberry", "magoberry", "aguavberry", "iapapaberry" -> if (veryLow) part(3) else return
                else -> return
            }
            berryLeft = false
            heal(if (ability == "ripen") amount * 2 else amount)
            if (ability == "cheekpouch") heal(part(3))
        }

        fun rooted(amount: Int) = if (item == "bigroot") Chain.modify(amount, 5324) else amount
    }

    private val STEPS: List<Body.() -> Unit> = listOf(
        // Weather
        {
            when (m.openWeather) {
                "sandstorm" -> if (f.types.none { it in setOf("rock", "ground", "steel") } &&
                    ability !in setOf("sandveil", "sandrush", "sandforce", "overcoat") && item != "safetygoggles") hurt(part(16))
                "hail" -> if (!f.hasType("ice") && ability !in setOf("snowcloak", "icebody", "overcoat") && item != "safetygoggles") hurt(part(16))
            }
            if (ability == "icebody" && m.openWeather in setOf("hail", "snow")) heal(part(16))
            if (m.userWeather in RAIN && ability == "raindish") heal(part(16))
            if (m.userWeather in RAIN && ability == "dryskin") heal(part(8))
            if (m.userWeather in SUN && ability in setOf("dryskin", "solarpower")) hurt(part(8))
            if (field.weather.isNotEmpty()) snack()
        },
        { if ("firepledge" in f.side && !f.hasType("fire")) hurt(part(8)) },
        { if (field.terrain == "grassyterrain" && m.userGrounded) heal(part(16)) },
        {
            when (item) {
                "leftovers" -> heal(part(16))
                "blacksludge" -> if (f.hasType("poison")) heal(part(16)) else hurt(part(8))
            }
        },
        { if (ability == "hydration" && m.userWeather in RAIN) status = null },
        { if ("aquaring" in f.volatiles) heal(rooted(part(16))) },
        { if ("ingrain" in f.volatiles) heal(rooted(part(16))) },
        {
            if ("leechseed" in f.volatiles && other.hp > 0) {
                val taken = hurt(part(8))
                if (taken > 0) if (ability == "liquidooze") other.hurt(other.rooted(taken)) else other.heal(other.rooted(taken))
            }
        },
        {
            when (status) {
                BattleMath.POISON -> if (ability == "poisonheal") heal(part(8)) else hurt(part(8))
                BattleMath.TOXIC -> if (ability == "poisonheal") heal(part(8)) else hurt(part(16) * (f.toxicTurns + 1).coerceAtMost(15))
            }
        },
        { if (status == BattleMath.BURN) hurt(if (ability == "heatproof") part(16) / 2 else part(16)) },
        { if ("nightmare" in f.volatiles && status == BattleMath.SLEEP) hurt(part(4)) },
        { if ("curse" in f.volatiles) hurt(part(4)) },
        { if ("saltcure" in f.volatiles) hurt(if (f.types.any { it == "water" || it == "steel" }) part(4) else part(8)) },
        { if (other.hp > 0 && other.ability == "baddreams" && (status == BattleMath.SLEEP || ability == "comatose")) hurt(part(8)) },
        { if (item == "stickybarb") hurt(part(8)) },
        { snack() }
    )
}
