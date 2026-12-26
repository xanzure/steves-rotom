package com.xanzure.stevesrotom.battle

import com.cobblemon.mod.common.api.types.ElementalType
import com.cobblemon.mod.common.pokemon.Species

/**
 * The type effectiveness chart, Gen 6 onwards.
 *
 * Cobblemon does not expose this to clients: [ElementalType] carries only a name,
 * colour and texture, and the real chart lives in the Showdown engine which runs
 * server-side. So it is reproduced here. It is fixed data that has not changed
 * since Gen 6, so a hardcoded copy is safe.
 *
 * Only non-neutral matchups are listed; anything absent is 1x.
 */
object TypeChart {

    private val CHART: Map<String, Map<String, Double>> = mapOf(
        "normal" to mapOf("rock" to 0.5, "ghost" to 0.0, "steel" to 0.5),
        "fire" to mapOf(
            "fire" to 0.5, "water" to 0.5, "grass" to 2.0, "ice" to 2.0,
            "bug" to 2.0, "rock" to 0.5, "dragon" to 0.5, "steel" to 2.0
        ),
        "water" to mapOf(
            "fire" to 2.0, "water" to 0.5, "grass" to 0.5, "ground" to 2.0,
            "rock" to 2.0, "dragon" to 0.5
        ),
        "electric" to mapOf(
            "water" to 2.0, "electric" to 0.5, "grass" to 0.5, "ground" to 0.0,
            "flying" to 2.0, "dragon" to 0.5
        ),
        "grass" to mapOf(
            "fire" to 0.5, "water" to 2.0, "grass" to 0.5, "poison" to 0.5,
            "ground" to 2.0, "flying" to 0.5, "bug" to 0.5, "rock" to 2.0,
            "dragon" to 0.5, "steel" to 0.5
        ),
        "ice" to mapOf(
            "fire" to 0.5, "water" to 0.5, "grass" to 2.0, "ice" to 0.5,
            "ground" to 2.0, "flying" to 2.0, "dragon" to 2.0, "steel" to 0.5
        ),
        "fighting" to mapOf(
            "normal" to 2.0, "ice" to 2.0, "poison" to 0.5, "flying" to 0.5,
            "psychic" to 0.5, "bug" to 0.5, "rock" to 2.0, "ghost" to 0.0,
            "dark" to 2.0, "steel" to 2.0, "fairy" to 0.5
        ),
        "poison" to mapOf(
            "grass" to 2.0, "poison" to 0.5, "ground" to 0.5, "rock" to 0.5,
            "ghost" to 0.5, "steel" to 0.0, "fairy" to 2.0
        ),
        "ground" to mapOf(
            "fire" to 2.0, "electric" to 2.0, "grass" to 0.5, "poison" to 2.0,
            "flying" to 0.0, "bug" to 0.5, "rock" to 2.0, "steel" to 2.0
        ),
        "flying" to mapOf(
            "electric" to 0.5, "grass" to 2.0, "fighting" to 2.0, "bug" to 2.0,
            "rock" to 0.5, "steel" to 0.5
        ),
        "psychic" to mapOf(
            "fighting" to 2.0, "poison" to 2.0, "psychic" to 0.5, "dark" to 0.0, "steel" to 0.5
        ),
        "bug" to mapOf(
            "fire" to 0.5, "grass" to 2.0, "fighting" to 0.5, "poison" to 0.5,
            "flying" to 0.5, "psychic" to 2.0, "ghost" to 0.5, "dark" to 2.0,
            "steel" to 0.5, "fairy" to 0.5
        ),
        "rock" to mapOf(
            "fire" to 2.0, "ice" to 2.0, "fighting" to 0.5, "ground" to 0.5,
            "flying" to 2.0, "bug" to 2.0, "steel" to 0.5
        ),
        "ghost" to mapOf("normal" to 0.0, "psychic" to 2.0, "ghost" to 2.0, "dark" to 0.5),
        "dragon" to mapOf("dragon" to 2.0, "steel" to 0.5, "fairy" to 0.0),
        "dark" to mapOf(
            "fighting" to 0.5, "psychic" to 2.0, "ghost" to 2.0, "dark" to 0.5, "fairy" to 0.5
        ),
        "steel" to mapOf(
            "fire" to 0.5, "water" to 0.5, "electric" to 0.5, "ice" to 2.0,
            "rock" to 2.0, "steel" to 0.5, "fairy" to 2.0
        ),
        "fairy" to mapOf(
            "fire" to 0.5, "fighting" to 2.0, "poison" to 0.5, "dragon" to 2.0,
            "dark" to 2.0, "steel" to 0.5
        )
    )

    private fun key(type: ElementalType): String = type.showdownId.lowercase()

    /** Multiplier for [attacking] against a single [defending] type. */
    fun single(attacking: ElementalType, defending: ElementalType): Double =
        CHART[key(attacking)]?.get(key(defending)) ?: 1.0

    /** Multiplier for [attacking] against every type the defender has, multiplied together. */
    fun against(attacking: ElementalType, defending: Iterable<ElementalType>): Double =
        defending.fold(1.0) { acc, t -> acc * single(attacking, t) }

    fun against(attacking: ElementalType, defending: Species): Double =
        against(attacking, defending.types)

    /**
     * Short label for a multiplier, or null when the matchup is neutral and
     * therefore not worth drawing.
     */
    /** Every attacking type we know about, as Showdown ids. */
    fun types(): Set<String> = CHART.keys

    /**
     * Effectiveness of an attacking type id against a set of defending type ids.
     * String-keyed so callers can search for the worst matchup without needing an
     * [ElementalType] instance for every candidate.
     */
    fun againstTypes(attacking: String, defending: Iterable<String>): Double {
        val row = CHART[attacking.lowercase()] ?: return 1.0
        return defending.fold(1.0) { acc, d -> acc * (row[d.lowercase()] ?: 1.0) }
    }

    fun label(multiplier: Double): String? = when {
        multiplier == 0.0 -> "0x"
        multiplier >= 3.9 -> "4x"
        multiplier >= 1.9 -> "2x"
        multiplier <= 0.3 -> "¼x"
        multiplier <= 0.6 -> "½x"
        else -> null
    }

    /** ARGB colour for a multiplier badge. */
    fun colour(multiplier: Double): Int = when {
        multiplier == 0.0 -> 0xFF9E9E9E.toInt()
        multiplier > 1.0 -> 0xFF4CAF50.toInt()
        multiplier < 1.0 -> 0xFFE57373.toInt()
        else -> 0xFFFFFFFF.toInt()
    }
}
