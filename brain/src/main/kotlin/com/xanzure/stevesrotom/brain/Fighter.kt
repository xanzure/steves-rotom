package com.xanzure.stevesrotom.brain

/**
 * One side of a damage calculation, with nothing left unknown. Estimates about an
 * opponent are made by building several of these and comparing the results.
 */
data class Fighter(
    /** Showdown species id, form included: "marowakalola". */
    val species: String,
    val types: List<String>,
    val level: Int,
    val hp: Int,
    val maxHp: Int,
    /** Stats before stages, by [StatId]. */
    val stats: Map<String, Int>,
    val boosts: Map<String, Int> = emptyMap(),
    val status: String? = null,
    val ability: String = "",
    val item: String = "",
    /** Temporary conditions such as "flashfire" or "leechseed". */
    val volatiles: Set<String> = emptySet(),
    val weightKg: Double = 0.0,
    val gender: String = "",
    val friendship: Int = 255,
    /** Its current Tera type, or null when it has not Terastallized. */
    val tera: String? = null,
    /** Types before Terastallizing, which keep their same-type bonus. */
    val originalTypes: List<String> = types,
    /** Conditions on its half of the field, with layers: "reflect" to 1. */
    val side: Map<String, Int> = emptyMap(),
    val faintedAllies: Int = 0,
    /** How many times it has taken the bad poison hit since coming in. */
    val toxicTurns: Int = 0
) {
    fun stage(stat: String) = (boosts[stat] ?: 0).coerceIn(-6, 6)
    fun hasType(type: String) = type in types
    val positiveStages: Int get() = boosts.values.filter { it > 0 }.sum()
}

/** Weather, terrain and rooms, by Showdown id. */
data class Field(val weather: String = "", val terrain: String = "", val rooms: Set<String> = emptySet())

/** Facts about this particular turn that a few moves depend on. */
data class TurnFacts(
    /** The target acts after us this turn: false when it already moved. */
    val targetStillToMove: Boolean = true,
    /** The target is going to use an attack. Sucker Punch fails otherwise. */
    val targetWillAttack: Boolean = true,
    val firstTurnOut: Boolean = false,
    /** The target came in this turn. */
    val targetJustArrived: Boolean = false,
    val pp: Int = 5,
    /** The move's priority after abilities, or null to work it out. */
    val priority: Int? = null,
    /** Which hit of the move this is. Triple Axel gets stronger with each. */
    val hit: Int = 1
)

/** Which abilities and items are actually working for a pair of fighters. */
internal class Matchup(val user: Fighter, val target: Fighter, val field: Field, moveIgnoresAbility: Boolean) {
    private val gas = listOf(user, target).any { it.ability == "neutralizinggas" && "gastroacid" !in it.volatiles }

    private fun working(f: Fighter): String = when {
        Mechanics.ability(f.ability).has("permanent") -> f.ability
        "gastroacid" in f.volatiles -> ""
        gas && f.item != "abilityshield" && f.ability != "neutralizinggas" -> ""
        else -> f.ability
    }

    val userAbility = working(user)
    private val targetWorking = working(target)
    val ignoresAbility = moveIgnoresAbility || userAbility in MOLD_BREAKERS
    /** The target's ability as this move sees it. */
    val targetAbility =
        if (ignoresAbility && Mechanics.ability(targetWorking).has("breakable") && target.item != "abilityshield") ""
        else targetWorking

    private fun workingItem(f: Fighter, ability: String): String = when {
        "magicroom" in field.rooms || "embargo" in f.volatiles -> ""
        ability == "klutz" && !Mechanics.item(f.item).has("ignoresKlutz") -> ""
        else -> f.item
    }

    val userItem = workingItem(user, userAbility)
    val targetItem = workingItem(target, targetWorking)

    private val weather = if (setOf(userAbility, targetWorking).any { it == "cloudnine" || it == "airlock" }) "" else field.weather
    fun weatherFor(item: String): String = if (item == "utilityumbrella" && (weather in SUN || weather in RAIN)) "" else weather
    val openWeather get() = weather
    val userWeather get() = weatherFor(userItem)
    val targetWeather get() = weatherFor(targetItem)

    val userGrounded get() = grounded(user, userAbility, userItem)
    val targetGrounded get() = grounded(target, targetAbility, targetItem)

    fun grounded(f: Fighter, ability: String, item: String, ignoreFlying: Boolean = false): Boolean = when {
        "gravity" in field.rooms || "ingrain" in f.volatiles || "smackdown" in f.volatiles || item == "ironball" -> true
        !ignoreFlying && f.hasType("flying") -> false
        ability == "levitate" || "magnetrise" in f.volatiles || "telekinesis" in f.volatiles -> false
        else -> item != "airballoon"
    }

    companion object {
        val MOLD_BREAKERS = setOf("moldbreaker", "teravolt", "turboblaze")
        val SUN = setOf("sunnyday", "desolateland")
        val RAIN = setOf("raindance", "primordialsea")
        val SNOW = setOf("hail", "snow")
    }
}

/** The engine's fixed-point arithmetic. Every step truncates, so order matters. */
internal class Chain {
    private var modifier = 4096
    fun times(numerator: Int, denominator: Int = 4096) {
        val next = (numerator.toLong() * 4096 / denominator).toInt()
        modifier = ((modifier.toLong() * next + 2048) shr 12).toInt()
    }
    fun half() = times(1, 2)
    fun double() = times(2, 1)
    fun oneAndAHalf() = times(3, 2)
    fun apply(value: Int): Int = modify(value, modifier)

    companion object {
        fun modify(value: Int, numerator: Int, denominator: Int = 4096): Int {
            val modifier = numerator.toLong() * 4096 / denominator
            return ((value.toLong() * modifier + 2047) / 4096).toInt()
        }
        /** The engine multiplies by decimals like 0.667 this way. */
        fun fraction(value: Int, by: Double) = modify(value, (by * 4096).toInt())
        fun staged(stat: Int, stage: Int): Int =
            if (stage >= 0) stat * (2 + stage) / 2 else stat * 2 / (2 - stage)
    }
}
