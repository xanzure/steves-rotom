package com.xanzure.stevesrotom.brain

/**
 * Sorts moves by what they are for, using the engine's own data. Only the handful of
 * moves whose effect is code in the engine, rather than data, are listed by hand.
 */
object MoveEffects {

    enum class Tag {
        /** Switches the user out. */
        PIVOT,
        PARALYZE, BURN, POISON, TOXIC, SLEEP, CONFUSE,
        /** Entry hazards set on the opponent's side. */
        HAZARD,
        HAZARD_REMOVAL,
        /** Forces the opponent out, discarding its boosts. */
        PHAZE,
        PROTECT, SUBSTITUTE, TAUNT, SCREEN, WEATHER, TERRAIN,
        /** Stops the opponent switching. */
        TRAP,
        LEECH,
        /** Faints the user. */
        SELF_KO,
        /** Costs the next turn. */
        RECHARGE,
        RECOVERY,
        LOWER_ATK, LOWER_SPA, LOWER_DEF, LOWER_SPD, LOWER_SPE, LOWER_ACC
    }

    /**
     * @param setupStages net stat stages the move gives its user, or 0 when it is not a setup move
     * @param defensiveSetup true when it raises nothing but defences
     */
    data class Effect(val tags: Set<Tag> = emptySet(), val setupStages: Int = 0, val defensiveSetup: Boolean = false)

    private val cache = java.util.concurrent.ConcurrentHashMap<String, Effect>()

    fun of(moveId: String): Effect = cache.getOrPut(moveId) { read(Mechanics.move(moveId)) }

    private fun read(m: Mechanics.Entry): Effect {
        val status = m["cat"] == "status"
        val onSelf = m["target"] in SELF
        val tags = buildSet {
            if (m.has("pivot")) add(Tag.PIVOT)
            if (m.has("phaze")) add(Tag.PHAZE)
            if (m.has("selfKo") || m.id in SACRIFICES) add(Tag.SELF_KO)
            if (m.has("recharges")) add(Tag.RECHARGE)
            if (m.id in HAZARD_REMOVERS) add(Tag.HAZARD_REMOVAL)
            // Nuzzle hits, but nobody uses it for the damage.
            if (m.id == "nuzzle") add(Tag.PARALYZE)
            if (!status) return@buildSet
            m["status"]?.let { STATUS[it] }?.let(::add)
            when (m["volatile"]) {
                "confusion" -> add(Tag.CONFUSE)
                "yawn" -> add(Tag.SLEEP)
                "substitute" -> add(Tag.SUBSTITUTE)
                "taunt" -> add(Tag.TAUNT)
                "leechseed" -> add(Tag.LEECH)
            }
            if (m.id in TRAPS) add(Tag.TRAP)
            when (m["side"]) {
                "stealthrock", "spikes", "toxicspikes", "stickyweb" -> add(Tag.HAZARD)
                "reflect", "lightscreen", "auroraveil" -> add(Tag.SCREEN)
            }
            if (m.has("weather")) add(Tag.WEATHER)
            if (m.has("terrain")) add(Tag.TERRAIN)
            if (m.has("stalls") && m.id != "endure") add(Tag.PROTECT)
            if ("heal" in m.set("flags") && m["target"] in SELF || m.id == "strengthsap") {
                if (m.id !in SACRIFICES && m.id != "swallow" && m.id != "revivalblessing") add(Tag.RECOVERY)
            }
            if (!onSelf) {
                for ((stat, stages) in m.stages("boosts")) if (stages < 0) LOWERS[stat]?.let(::add)
                if (m.id == "strengthsap") add(Tag.LOWER_ATK)
                if (m.id == "partingshot") { add(Tag.LOWER_ATK); add(Tag.LOWER_SPA) }
                if (m.id == "toxicthread") add(Tag.LOWER_SPE)
            }
        }
        val raises = if (status && onSelf) m.stages("boosts") + m.stages("selfBoosts") else emptyMap()
        val stages = SETUP_IN_CODE[m.id] ?: raises.values.sum()
        val up = raises.filterValues { it > 0 }.keys
        return Effect(tags, stages.coerceAtLeast(0), up.isNotEmpty() && up.all { it in DEFENCES })
    }

    /** Whether a status move could take hold of this opponent, as far as anyone can tell. */
    fun statusCanApply(tag: Tag, move: MoveInfo, view: BattleView): Boolean {
        val foe = view.foe
        val estimates = Estimates(view, BattleInference())
        val matchup = Matchup(estimates.us, estimates.them(), view.field, move.data.has("ignoreAbility") || view.active.ability == "myceliummight")
        val ability = matchup.targetAbility
        val major = tag in MAJOR
        if (major && foe.status != null) return false
        if (tag == Tag.CONFUSE && ("confusion" in foe.volatiles || ability == "owntempo")) return false
        if ("substitute" in foe.volatiles || ("safeguard" in view.theirSide && matchup.userAbility != "infiltrator")) return false
        val flags = move.data.set("flags")
        if ("powder" in flags && ("grass" in foe.types || ability == "overcoat" || matchup.targetItem == "safetygoggles")) return false
        // Thunder Wave is the one status move that type immunity stops.
        if (move.id == "thunderwave" && TypeChart.against(move.type, foe.types) == 0.0) return false
        if (ability == "goodasgold" || (ability == "soundproof" && "sound" in flags) || (ability == "sapsipper" && move.type == "grass")) return false
        if (move.type == "electric" && ability in setOf("voltabsorb", "lightningrod", "motordrive")) return false
        if (matchup.userAbility == "prankster" && "dark" in foe.types) return false
        val grounded = matchup.targetGrounded
        if (grounded && view.field.terrain == "mistyterrain") return false
        if (grounded && tag == Tag.SLEEP && view.field.terrain == "electricterrain") return false
        if (major && ability in setOf("comatose", "purifyingsalt")) return false
        if (major && ability == "leafguard" && matchup.targetWeather in Matchup.SUN) return false
        if (major && ability == "flowerveil" && "grass" in foe.types) return false
        if ("reflectable" in flags && ability == "magicbounce") return false
        if (move.id == "darkvoid" && !view.active.species.startsWith("darkrai")) return false
        return when (tag) {
            Tag.TOXIC, Tag.POISON -> (matchup.userAbility == "corrosion" || foe.types.none { it == "steel" || it == "poison" }) &&
                ability !in setOf("immunity", "pastelveil")
            Tag.BURN -> "fire" !in foe.types && ability !in setOf("waterveil", "waterbubble", "thermalexchange", "flashfire", "wellbakedbody")
            Tag.PARALYZE -> "electric" !in foe.types && ability != "limber"
            Tag.SLEEP -> ability !in setOf("insomnia", "vitalspirit", "sweetveil")
            else -> true
        }
    }

    private val SELF = setOf("self", "allies", "allySide", "adjacentAllyOrSelf", "allyTeam")
    private val DEFENCES = setOf(StatId.DEF, StatId.SPD, "evasion")
    private val STATUS = mapOf(
        BattleMath.PARALYSIS to Tag.PARALYZE, BattleMath.BURN to Tag.BURN, BattleMath.POISON to Tag.POISON,
        BattleMath.TOXIC to Tag.TOXIC, BattleMath.SLEEP to Tag.SLEEP
    )
    private val LOWERS = mapOf(
        StatId.ATK to Tag.LOWER_ATK, StatId.SPA to Tag.LOWER_SPA, StatId.DEF to Tag.LOWER_DEF,
        StatId.SPD to Tag.LOWER_SPD, StatId.SPE to Tag.LOWER_SPE, "accuracy" to Tag.LOWER_ACC
    )
    private val SACRIFICES = setOf("healingwish", "lunardance", "memento", "finalgambit")
    private val HAZARD_REMOVERS = setOf("rapidspin", "defog", "mortalspin", "tidyup")
    private val TRAPS = setOf("meanlook", "block", "spiderweb", "fairylock")
    /** Their boosts are worked out by the engine's code rather than listed. Curse is for slow attackers. */
    private val SETUP_IN_CODE = mapOf("bellydrum" to 6, "curse" to 2, "growth" to 2)

    private val MAJOR = setOf(Tag.PARALYZE, Tag.BURN, Tag.POISON, Tag.TOXIC, Tag.SLEEP)
    val STATUS_TAGS = MAJOR + Tag.CONFUSE
}
