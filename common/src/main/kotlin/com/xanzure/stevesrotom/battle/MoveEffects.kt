package com.xanzure.stevesrotom.battle

import com.cobblemon.mod.common.client.battle.ClientBattlePokemon

/**
 * What moves actually *do*, beyond their damage.
 *
 * Cobblemon sends clients no effect data at all: [com.cobblemon.mod.common.api.moves.MoveTemplate]
 * carries type, category, power, accuracy, priority and crit ratio, and nothing
 * that says "this paralyses" or "this switches you out". The real behaviour lives
 * in the Showdown scripts, which run server-side. So this table is curated by
 * hand — there is no way to derive it on the client.
 *
 * It is deliberately not exhaustive. It covers the moves that change how a turn
 * should be played; anything absent simply falls back to being scored on damage,
 * which is the correct behaviour for the long tail of ordinary attacks.
 *
 * Keys are Showdown ids: lowercase, no spaces or punctuation.
 */
object MoveEffects {

    enum class Tag {
        /** Deals damage then switches out, or switches out outright. */
        PIVOT,
        PARALYZE, BURN, POISON, TOXIC, SLEEP, CONFUSE,
        /** Entry hazards set on the opponent's side. */
        HAZARD,
        HAZARD_REMOVAL,
        /** Forces the opponent out, discarding their stat boosts. */
        PHAZE,
        PROTECT,
        SUBSTITUTE,
        TAUNT,
        SCREEN,
        WEATHER,
        TERRAIN,
        /** Prevents the opponent switching. */
        TRAP,
        LEECH,
        /** Faints the user, or otherwise sacrifices it. */
        SELF_KO,
        /** Forces a recharge turn unless it knocks out. */
        RECHARGE,
        /** Heals a proportion of damage dealt. */
        DRAIN,
        RECOVERY,
        LOWER_ATK, LOWER_SPA, LOWER_DEF, LOWER_SPD, LOWER_SPE, LOWER_ACC
    }

    /**
     * @param tags what the move does
     * @param setupStages net useful stat stages the move grants its user; 0 for
     *   moves that are not setup. Used to size how much a boost is worth.
     */
    data class Effect(val tags: Set<Tag> = emptySet(), val setupStages: Int = 0)

    private fun e(vararg tags: Tag) = Effect(tags.toSet())
    private fun setup(stages: Int) = Effect(emptySet(), stages)

    private val TABLE: Map<String, Effect> = buildMap {

        // ---- Pivoting -------------------------------------------------------
        listOf("uturn", "voltswitch", "flipturn").forEach { put(it, e(Tag.PIVOT)) }
        put("partingshot", e(Tag.PIVOT, Tag.LOWER_ATK, Tag.LOWER_SPA))
        put("teleport", e(Tag.PIVOT))
        put("batonpass", e(Tag.PIVOT))
        put("shedtail", e(Tag.PIVOT, Tag.SUBSTITUTE))
        put("chillyreception", e(Tag.PIVOT, Tag.WEATHER))

        // ---- Primary status -------------------------------------------------
        // Only moves whose whole purpose is the status. Damaging moves with a
        // secondary chance are left out: effectChances gives us a probability but
        // never says which status it applies, so we cannot score them honestly.
        listOf("thunderwave", "stunspore", "glare", "nuzzle").forEach { put(it, e(Tag.PARALYZE)) }
        put("willowisp", e(Tag.BURN))
        listOf("poisonpowder", "poisongas").forEach { put(it, e(Tag.POISON)) }
        put("toxic", e(Tag.TOXIC))
        put("toxicthread", e(Tag.POISON, Tag.LOWER_SPE))
        listOf("spore", "sleeppowder", "hypnosis", "lovelykiss", "sing", "grasswhistle", "darkvoid", "yawn")
            .forEach { put(it, e(Tag.SLEEP)) }
        listOf("confuseray", "supersonic", "teeterdance", "swagger", "flatter")
            .forEach { put(it, e(Tag.CONFUSE)) }

        // ---- Hazards --------------------------------------------------------
        listOf("stealthrock", "spikes", "toxicspikes", "stickyweb").forEach { put(it, e(Tag.HAZARD)) }
        listOf("rapidspin", "defog", "mortalspin", "tidyup").forEach { put(it, e(Tag.HAZARD_REMOVAL)) }

        // ---- Forcing switches ----------------------------------------------
        listOf("whirlwind", "roar", "dragontail", "circlethrow").forEach { put(it, e(Tag.PHAZE)) }

        // ---- Turn denial ----------------------------------------------------
        listOf(
            "protect", "detect", "kingsshield", "spikyshield", "banefulbunker",
            "obstruct", "silktrap", "burningbulwark", "maxguard"
        ).forEach { put(it, e(Tag.PROTECT)) }
        put("substitute", e(Tag.SUBSTITUTE))
        put("taunt", e(Tag.TAUNT))
        put("leechseed", e(Tag.LEECH))
        listOf("meanlook", "block", "spiderweb", "fairylock").forEach { put(it, e(Tag.TRAP)) }

        // ---- Field ----------------------------------------------------------
        listOf("reflect", "lightscreen", "auroraveil").forEach { put(it, e(Tag.SCREEN)) }
        listOf("raindance", "sunnyday", "sandstorm", "hail", "snowscape").forEach { put(it, e(Tag.WEATHER)) }
        listOf("electricterrain", "grassyterrain", "mistyterrain", "psychicterrain")
            .forEach { put(it, e(Tag.TERRAIN)) }

        // ---- Sacrifice / recharge ------------------------------------------
        listOf("explosion", "selfdestruct", "mistyexplosion", "memento", "healingwish", "lunardance", "finalgambit")
            .forEach { put(it, e(Tag.SELF_KO)) }
        listOf(
            "hyperbeam", "gigaimpact", "blastburn", "hydrocannon", "frenzyplant",
            "rockwrecker", "roaroftime", "prismaticlaser", "meteorassault", "eternabeam"
        ).forEach { put(it, e(Tag.RECHARGE)) }

        // ---- Drain ----------------------------------------------------------
        listOf(
            "absorb", "megadrain", "gigadrain", "drainpunch", "drainingkiss", "leechlife",
            "hornleech", "paraboliccharge", "oblivionwing", "bitterblade", "matchagotcha"
        ).forEach { put(it, e(Tag.DRAIN)) }

        // ---- Recovery -------------------------------------------------------
        listOf(
            "recover", "roost", "rest", "softboiled", "synthesis", "moonlight", "morningsun",
            "slackoff", "milkdrink", "lifedew", "shoreup", "healorder", "junglehealing", "wish", "purify"
        ).forEach { put(it, e(Tag.RECOVERY)) }
        put("strengthsap", e(Tag.RECOVERY, Tag.LOWER_ATK))

        // ---- Lowering the opponent -----------------------------------------
        listOf("growl", "charm", "featherdance", "tickle", "babydolleyes").forEach { put(it, e(Tag.LOWER_ATK)) }
        listOf("eerieimpulse", "confide", "captivate", "tearfullook").forEach { put(it, e(Tag.LOWER_SPA)) }
        put("nobleroar", e(Tag.LOWER_ATK, Tag.LOWER_SPA))
        listOf("leer", "tailwhip", "screech", "metalsound").forEach { put(it, e(Tag.LOWER_DEF)) }
        listOf("stringshot", "scaryface", "cottonspore", "electroweb").forEach { put(it, e(Tag.LOWER_SPE)) }
        listOf("sandattack", "smokescreen", "flash", "kinesis").forEach { put(it, e(Tag.LOWER_ACC)) }

        // ---- Setup ----------------------------------------------------------
        // Value is the net number of useful stages granted.
        put("bellydrum", setup(6))
        put("tailglow", setup(3))
        put("shellsmash", setup(4))
        put("quiverdance", setup(3))
        put("clangoroussoul", setup(4))
        put("noretreat", setup(4))
        put("victorydance", setup(3))
        put("coil", setup(3))
        listOf("swordsdance", "nastyplot", "irondefense", "agility", "rockpolish", "amnesia",
            "acidarmor", "barrier", "autotomize").forEach { put(it, setup(2)) }
        listOf("dragondance", "calmmind", "bulkup", "workup", "growth", "cosmicpower",
            "defendorder", "honeclaws", "dragoncheer").forEach { put(it, setup(2)) }
        listOf("howl", "meditate", "sharpen").forEach { put(it, setup(1)) }
        put("curse", setup(2)) // +atk +def, -spe: still net positive for a slow attacker
    }

    fun of(moveId: String): Effect = TABLE[moveId.lowercase()] ?: Effect()

    fun tags(moveId: String): Set<Tag> = of(moveId).tags

    fun setupStages(moveId: String): Int = of(moveId).setupStages

    fun isSetup(moveId: String): Boolean = of(moveId).setupStages > 0

    /**
     * Setup moves that raise only defensive stats. Foul Play values Defence and
     * Special Defence at half what Attack, Special Attack and Speed are worth, so
     * these are scored on the lower scale.
     */
    private val DEFENSIVE_SETUP = setOf(
        "irondefense", "acidarmor", "barrier", "amnesia", "cosmicpower",
        "defendorder", "stockpile", "withdraw", "harden", "defensecurl"
    )

    fun isDefensiveSetup(moveId: String): Boolean = moveId.lowercase() in DEFENSIVE_SETUP

    /**
     * Whether a status-inflicting move could actually land on [target].
     *
     * Checks the type immunities that make a status move a wasted turn — a Steel
     * type cannot be poisoned, a Fire type cannot be burned, and so on. Does not
     * account for abilities, which we cannot see.
     */
    fun statusCanApply(tag: Tag, target: ClientBattlePokemon): Boolean {
        // Anything already carrying a non-volatile status cannot take another.
        if (target.status != null && tag in NON_VOLATILE) return false
        val types = target.species.types.map { it.showdownId.lowercase() }
        return when (tag) {
            Tag.TOXIC, Tag.POISON -> "steel" !in types && "poison" !in types
            Tag.BURN -> "fire" !in types
            Tag.PARALYZE -> "electric" !in types
            Tag.SLEEP, Tag.CONFUSE -> true
            else -> true
        }
    }

    private val NON_VOLATILE = setOf(Tag.PARALYZE, Tag.BURN, Tag.POISON, Tag.TOXIC, Tag.SLEEP)

    val STATUS_TAGS = setOf(Tag.PARALYZE, Tag.BURN, Tag.POISON, Tag.TOXIC, Tag.SLEEP, Tag.CONFUSE)
}
