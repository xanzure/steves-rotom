package com.xanzure.stevesrotom.brain

import com.xanzure.stevesrotom.brain.Matchup.Companion.RAIN
import com.xanzure.stevesrotom.brain.Matchup.Companion.SNOW
import com.xanzure.stevesrotom.brain.Matchup.Companion.SUN

/** Speed as the engine compares it, and the stat a Paradox Pokémon has boosted. */
object Speed {

    fun of(f: Fighter, other: Fighter, field: Field): Int {
        val m = Matchup(f, other, field, false)
        val chain = Chain()
        when (m.userAbility) {
            "chlorophyll" -> if (m.userWeather in SUN) chain.double()
            "swiftswim" -> if (m.userWeather in RAIN) chain.double()
            "sandrush" -> if (m.openWeather == "sandstorm") chain.double()
            "slushrush" -> if (m.openWeather in SNOW) chain.double()
            "surgesurfer" -> if (field.terrain == "electricterrain") chain.double()
            "quickfeet" -> if (f.status != null) chain.oneAndAHalf()
            "unburden" -> if ("unburden" in f.volatiles && f.item.isEmpty()) chain.double()
        }
        if ("slowstart" in f.volatiles) chain.half()
        if (paradoxStat(f, m.userAbility, field) == StatId.SPE) chain.oneAndAHalf()
        when (m.userItem) {
            "choicescarf" -> chain.oneAndAHalf()
            "quickpowder" -> if (f.species == "ditto") chain.double()
            in HEAVY -> chain.half()
        }
        if ("tailwind" in f.side) chain.double()
        if ("grasspledge" in f.side) chain.times(1, 4)
        var speed = Chain.staged(f.stats.getValue(StatId.SPE), f.stage(StatId.SPE))
        // The engine shuffles effects that tie, so when paralysis meets another modifier
        // the same position can round either way. Halving first is one of its answers.
        if (f.status == BattleMath.PARALYSIS && m.userAbility != "quickfeet") speed /= 2
        return chain.apply(speed).coerceAtMost(10000)
    }

    /** Whether [us] acts first at equal priority. Null is a coin flip. */
    fun goesFirst(ours: Int, theirs: Int, field: Field): Boolean? = when {
        ours == theirs -> null
        "trickroom" in field.rooms -> ours < theirs
        else -> ours > theirs
    }

    /** The stat Protosynthesis or Quark Drive is raising, or null when inactive. */
    fun paradoxStat(f: Fighter, ability: String, field: Field): String? {
        if (ability != "protosynthesis" && ability != "quarkdrive") return null
        if (ability !in f.volatiles) return null
        // It is settled when the ability starts, and the simulator remembers which it was.
        for (stat in BOOSTABLE) if (BEST.getValue(stat) in f.volatiles) return stat
        // Ties go to the earlier stat, as in the engine.
        return BOOSTABLE
            .maxBy { Chain.staged(f.stats.getValue(it), f.stage(if ("wonderroom" in field.rooms) SWAPPED[it] ?: it else it)) }
    }

    private val BOOSTABLE = listOf(StatId.ATK, StatId.DEF, StatId.SPA, StatId.SPD, StatId.SPE)
    /** Volatiles that say which stat a Paradox ability raised. */
    internal val BEST = BOOSTABLE.associateWith { "best$it" }
    private val SWAPPED = mapOf(StatId.DEF to StatId.SPD, StatId.SPD to StatId.DEF)
    private val HEAVY = setOf(
        "ironball", "machobrace", "poweranklet", "powerband", "powerbelt", "powerbracer", "powerlens", "powerweight"
    )
}
