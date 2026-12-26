package com.xanzure.stevesrotom.battle

/**
 * Evaluation weights, taken from `evaluate.rs` in poke-engine (MIT), Foul Play's engine.
 * See THIRD_PARTY_NOTICES.txt.
 *
 * Foul Play is the strongest open-source Pokémon Showdown bot, and its constants
 * are the product of far more tuning than we are ever going to do by hand. They
 * are reproduced here rather than invented, and converted onto our own scale.
 *
 * ### The scales
 *
 * Foul Play scores *states*: a living Pokémon is worth [POKEMON_ALIVE] plus up to
 * [POKEMON_HP] scaled by its remaining health, so a healthy Pokémon is 130 points.
 * We score *actions* on a percent-of-HP scale, where dealing 100% is roughly
 * "removed a Pokémon". [fp] converts between them.
 *
 * Because Foul Play's numbers are whole-battle state values — a burned Pokémon is
 * worth 25 less *for the rest of the game*, not for one turn — converting directly
 * is correct, and no extra multiplier for persistence is warranted.
 *
 * ### The correction this encodes
 *
 * Our hand-picked numbers had two clear errors against this reference. Offensive
 * and defensive boosts were treated identically when they should be 2:1, and
 * hazards were scored near the top of the utility band when they are worth less
 * than a tenth of a Pokémon.
 */
object Weights {

    // ---- Foul Play's raw constants ----------------------------------------
    const val POKEMON_ALIVE = 30.0
    const val POKEMON_HP = 100.0
    /** A healthy Pokémon, in Foul Play points. */
    const val POKEMON_FULL = POKEMON_ALIVE + POKEMON_HP

    const val FROZEN = -40.0
    const val ASLEEP = -25.0
    const val PARALYZED = -25.0
    const val TOXIC = -30.0
    const val POISONED = -10.0
    const val BURNED = -25.0

    const val LEECH_SEED = -30.0
    const val SUBSTITUTE = 40.0
    const val CONFUSION = -20.0

    /** Attack, Special Attack and Speed are worth twice what the defences are. */
    const val OFFENSIVE_BOOST = 30.0
    const val DEFENSIVE_BOOST = 15.0

    const val STEALTH_ROCK = -10.0
    const val SPIKES = -7.0
    const val TOXIC_SPIKES = -7.0
    const val STICKY_WEB = -25.0

    const val REFLECT = 20.0
    const val LIGHT_SCREEN = 20.0
    const val AURORA_VEIL = 40.0
    const val TAILWIND = 7.0

    /**
     * Converts a Foul Play state value into our percent-of-HP action scale.
     * Always takes the magnitude: a penalty inflicted on the opponent is a gain
     * for us, and callers ask for the value of *causing* the effect.
     */
    fun fp(points: Double): Double = kotlin.math.abs(points) * (100.0 / POKEMON_FULL)

    /** Standard stage multiplier, so a +2 boost is worth twice a neutral stat. */
    private fun stageMultiplier(stages: Int): Double =
        (2.0 + stages.coerceIn(0, 6)) / 2.0

    /** Value of granting ourselves [stages] of an offensive stat. */
    fun offensiveBoost(stages: Int): Double = fp(OFFENSIVE_BOOST * stageMultiplier(stages))

    /** Value of granting ourselves [stages] of a defensive stat. */
    fun defensiveBoost(stages: Int): Double = fp(DEFENSIVE_BOOST * stageMultiplier(stages))

    /** Value of inflicting a non-volatile status, by Showdown id. */
    fun status(showdownId: String): Double = fp(
        when (showdownId) {
            BattleMath.FROZEN -> FROZEN
            BattleMath.SLEEP -> ASLEEP
            BattleMath.PARALYSIS -> PARALYZED
            BattleMath.TOXIC -> TOXIC
            BattleMath.POISON -> POISONED
            BattleMath.BURN -> BURNED
            else -> 0.0
        }
    )
}
