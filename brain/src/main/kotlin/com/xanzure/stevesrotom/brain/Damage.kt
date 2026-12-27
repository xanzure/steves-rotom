package com.xanzure.stevesrotom.brain

import com.xanzure.stevesrotom.brain.Matchup.Companion.RAIN
import com.xanzure.stevesrotom.brain.Matchup.Companion.SNOW
import com.xanzure.stevesrotom.brain.Matchup.Companion.SUN

/**
 * Exact damage for one move between two fully known Pokémon, following the order of
 * operations in Showdown's `battle-actions.js`, including where it rounds.
 */
object Damage {

    /** What one use of a move does. */
    class Result(
        /** Damage of a single hit for each of the sixteen rolls, lowest first. */
        val rolls: IntArray,
        /** Later hits as a multiple of the first; Triple Axel is 1, 2, 3. */
        val hitScale: List<Double>,
        /** Fewest and most hits, and the average. */
        val minHits: Int, val maxHits: Int, val averageHits: Double,
        /** Steps of effectiveness: 1 is double damage, -2 is a quarter. */
        val typeMod: Int,
        val type: String,
        val physical: Boolean,
        val crit: Boolean,
        /** Why there is no damage at all, or null when there is some. */
        val blocked: String? = null
    ) {
        private fun total(perHit: Int, hits: Int) = (0 until hits).sumOf { perHit * (hitScale.getOrNull(it) ?: 1.0) }
        val min: Int get() = total(rolls.first(), minHits).toInt()
        val max: Int get() = total(rolls.last(), maxHits).toInt()
        val average: Double get() {
            val whole = averageHits.toInt()
            val perHit = rolls.average()
            val scale = (0 until whole).sumOf { hitScale.getOrNull(it) ?: 1.0 } + (averageHits - whole)
            return perHit * scale
        }
        val effectiveness: Double get() = if (blocked == IMMUNE) 0.0 else Math.pow(2.0, typeMod.toDouble())
    }

    const val IMMUNE = "immune"
    const val FAILS = "fails"
    const val STATUS = "status"

    /** Moves whose real strength depends on something nobody can know in advance. */
    val UNPREDICTABLE = setOf(
        "counter", "mirrorcoat", "metalburst", "comeuppance", "bide", "present", "magnitude", "psywave", "skydrop", "beatup"
    )

    fun of(
        move: MoveInfo, user: Fighter, target: Fighter,
        field: Field = Field(), turn: TurnFacts = TurnFacts(), crit: Boolean = false
    ): Result = Calculation(move, user, target, field, turn, crit).run()

    /** One hit with its own luck. [Result.rolls] holds only the damage it does. */
    internal fun hit(move: MoveInfo, user: Fighter, target: Fighter, field: Field, turn: TurnFacts, dice: Dice): Result {
        val calculation = Calculation(move, user, target, field, turn, false)
        val odds = odds(calculation.critStage())
        calculation.wantCrit = odds == 1 || dice.chance(1, odds)
        calculation.onlyRoll = 100 - dice.next(16)
        return calculation.run()
    }

    /** How likely a critical hit is, as one in this many. 1 is certain. */
    fun critOdds(move: MoveInfo, user: Fighter, target: Fighter, field: Field): Int =
        odds(Calculation(move, user, target, field, TurnFacts(), false).critStage())

    private fun odds(critStage: Int) = when (critStage) { 0 -> 24; 1 -> 8; 2 -> 2; else -> 1 }

    /** Whether an item can be knocked off or swapped away from this species. */
    fun removable(f: Fighter): Boolean {
        val item = Mechanics.item(f.item)
        if (item.has("fixed")) return false
        val s = f.species
        return !(
            item.set("fixedFor").any { s.startsWith(it) || it.startsWith(s) } ||
                (item.has("plate") && s.startsWith("arceus")) || (item.has("drive") && s.startsWith("genesect")) ||
                (item.has("memory") && s.startsWith("silvally")) || (f.item.startsWith("griseous") && s.startsWith("giratina")) ||
                (f.item == "adamantcrystal" && s.startsWith("dialga")) || (f.item == "lustrousglobe" && s.startsWith("palkia")) ||
                (f.item == "rustedsword" && s.startsWith("zacian")) || (f.item == "rustedshield" && s.startsWith("zamazenta")) ||
                (f.item == "blueorb" && s.startsWith("kyogre")) || (f.item == "redorb" && s.startsWith("groudon")) ||
                (f.item.endsWith("mask") && s.startsWith("ogerpon")) || (f.item == "boosterenergy" && isParadox(f))
            )
    }

    /** Priority after abilities and terrain. */
    fun priority(move: MoveInfo, user: Fighter, field: Field): Int {
        val ability = Matchup(user, user, field, false).userAbility
        val grounded = Matchup(user, user, field, false).userGrounded
        return move.priority + when {
            move.id == "grassyglide" && field.terrain == "grassyterrain" && grounded -> 1
            else -> 0
        } + when {
            ability == "galewings" && move.type == "flying" && move.id != "hiddenpower" && user.hp == user.maxHp -> 1
            ability == "prankster" && move.status -> 1
            ability == "triage" && "heal" in move.data.set("flags") -> 3
            else -> 0
        }
    }

    fun weightHg(f: Fighter, ability: String, item: String): Int {
        var weight = Math.round(f.weightKg * 10).toInt()
        if (ability == "heavymetal") weight *= 2
        if (ability == "lightmetal") weight /= 2
        if (item == "floatstone") weight /= 2
        return weight.coerceAtLeast(1)
    }

    /** Adds the move's own dynamic type and power, then its hits. */
    private class Calculation(
        val move: MoveInfo, val user: Fighter, val target: Fighter,
        val field: Field, val turn: TurnFacts, var wantCrit: Boolean
    ) {
        /** Set to 85 to 100 to work out just that roll. */
        var onlyRoll = 0
        val data = move.data
        val id = move.id
        val m = Matchup(user, target, field, data.has("ignoreAbility"))
        var flags = data.set("flags")
        val terrain = field.terrain
        var type = move.type
        var physical = move.physical
        var power = move.power.toInt()
        /** Set by abilities like Pixilate, which also strengthen what they convert. */
        var converted = false
        var typeMod = 0
        /** Explosion and friends faint their user before the damage is worked out. */
        val gone = data["selfKo"] == "always"
        val userHp = if (gone) 0 else user.hp
        val sheerForce = m.userAbility == "sheerforce" && data.has("sheerForce")
        val priority get() = turn.priority ?: priority(move, user, field)

        fun run(): Result {
            if (move.status) return blocked(STATUS)
            if (id in UNPREDICTABLE) return blocked(FAILS)
            resolveType()
            resolveCategory()
            if (m.userAbility == "longreach" || (m.userItem == "punchingglove" && "punch" in flags)) flags -= "contact"

            failure()?.let { return blocked(it) }
            if (isImmune()) return blocked(IMMUNE)
            typeMod = effectiveness().coerceIn(-6, 6)
            abilityBlocks()?.let { return blocked(it) }

            fixedDamage()?.let { return result(IntArray(16) { _ -> it }, false) }
            val strength = basePower()
            if (strength <= 0) return blocked(FAILS)
            val crit = isCrit()
            val finalPower = modifiedPower(strength.coerceAtLeast(1)).coerceAtLeast(1)
            val attack = attack(crit)
            val defence = defence(crit).coerceAtLeast(1)
            val base = ((2 * user.level / 5 + 2).toLong() * finalPower * attack / defence / 50).toInt()
            if (onlyRoll > 0) return result(intArrayOf(finish(base, crit, onlyRoll)), crit)
            return result(IntArray(16) { roll -> finish(base, crit, 85 + roll) }, crit)
        }

        private fun blocked(why: String) = Result(IntArray(16), listOf(), 1, 1, 1.0, typeMod, type, physical, false, why)

        private fun result(rolls: IntArray, crit: Boolean): Result {
            val hits = data["hits"]
            val skill = m.userAbility == "skilllink"
            val dice = m.userItem == "loadeddice"
            val (low, high, mean) = when {
                hits == null -> Triple(1, 1, 1.0)
                hits == "2-5" && skill -> Triple(5, 5, 5.0)
                hits == "2-5" && dice -> Triple(4, 5, 4.6)
                hits == "2-5" -> Triple(2, 5, 3.1)
                hits == "10" && dice -> Triple(4, 10, 7.0)
                data.has("eachHitRolls") && !skill && !dice -> {
                    // Each later hit needs its own accuracy check.
                    val p = move.accuracy / 100.0
                    val n = hits.toInt()
                    Triple(1, n, (0 until n).sumOf { Math.pow(p, it.toDouble()) })
                }
                else -> Triple(hits.toInt(), hits.toInt(), hits.toDouble())
            }
            val scale = when (id) {
                "tripleaxel", "triplekick" -> listOf(1.0, 2.0, 3.0)
                else -> emptyList()
            }
            // Parental Bond's second hit does a quarter.
            if (m.userAbility == "parentalbond" && hits == null && "noparentalbond" !in flags && "charge" !in flags) {
                return Result(rolls, listOf(1.0, 0.25), 2, 2, 2.0, typeMod, type, physical, crit)
            }
            return Result(rolls, scale, low, high, mean, typeMod, type, physical, crit)
        }

        // ---- Type and category ----------------------------------------------

        private fun resolveType() {
            val item = Mechanics.item(m.userItem)
            type = when (id) {
                "struggle" -> return run { type = "none" }
                "aurawheel" -> if (user.species == "morpekohangry") "dark" else "electric"
                "ivycudgel" -> when {
                    "wellspring" in user.species -> "water"
                    "hearthflame" in user.species -> "fire"
                    "cornerstone" in user.species -> "rock"
                    else -> type
                }
                // The form gives away a plate or memory we have not seen.
                "judgment" -> item["plate"] ?: if (user.item == Estimates.UNSEEN) user.types.first() else type
                "multiattack" -> item["memory"] ?: if (user.item == Estimates.UNSEEN) user.types.first() else type
                "technoblast" -> item["drive"] ?: type
                "naturalgift" -> item["gift"]?.substringBefore(':') ?: type
                "ragingbull" -> when {
                    user.species.endsWith("combat") -> "fighting"
                    user.species.endsWith("blaze") -> "fire"
                    user.species.endsWith("aqua") -> "water"
                    else -> type
                }
                "revelationdance" -> user.types.firstOrNull() ?: type
                "terablast" -> user.tera ?: type
                "terrainpulse" -> if (!m.userGrounded) type else when (terrain) {
                    "electricterrain" -> "electric"
                    "grassyterrain" -> "grass"
                    "mistyterrain" -> "fairy"
                    "psychicterrain" -> "psychic"
                    else -> type
                }
                "weatherball" -> when (m.userWeather) {
                    in SUN -> "fire"
                    in RAIN -> "water"
                    "sandstorm" -> "rock"
                    in SNOW -> "ice"
                    else -> type
                }
                else -> type
            }
            val fixedType = id in KEEP_TYPE || (id == "terablast" && user.tera != null)
            val into = when (m.userAbility) {
                "aerilate" -> "flying"
                "galvanize" -> "electric"
                "pixilate" -> "fairy"
                "refrigerate" -> "ice"
                else -> null
            }
            if (into != null && type == "normal" && !fixedType) { type = into; converted = true }
            if (m.userAbility == "normalize" && !fixedType && id != "hiddenpower") { type = "normal"; converted = true }
            if (m.userAbility == "liquidvoice" && "sound" in flags) type = "water"
            if ("electrify" in user.volatiles || ("iondeluge" in field.rooms && type == "normal")) type = "electric"
        }

        private fun resolveCategory() {
            val atk = Chain.staged(user.stats.getValue(StatId.ATK), user.stage(StatId.ATK))
            val spa = Chain.staged(user.stats.getValue(StatId.SPA), user.stage(StatId.SPA))
            if (id == "photongeyser" || (id == "terablast" && user.tera != null)) physical = atk > spa
            if (id == "shellsidearm") {
                val swapped = "wonderroom" in field.rooms
                fun guard(stat: String, stored: String) = Chain.staged(target.stats.getValue(stored), target.stage(stat))
                val def = if (swapped) guard(StatId.SPD, StatId.DEF) else guard(StatId.DEF, StatId.DEF)
                val spd = if (swapped) guard(StatId.DEF, StatId.SPD) else guard(StatId.SPD, StatId.SPD)
                val level = (2 * user.level / 5 + 2).toLong()
                val asPhysical = level * 90 * atk / def / 50
                val asSpecial = level * 90 * spa / spd / 50
                if (asPhysical > asSpecial) { physical = true; flags += "contact" }
            }
        }

        // ---- Will it do anything --------------------------------------------

        /** Conditions the move itself needs. */
        private fun failure(): String? {
            val works = when (id) {
                "fakeout", "firstimpression" -> turn.firstTurnOut
                "suckerpunch", "thunderclap" -> turn.targetStillToMove && turn.targetWillAttack
                "upperhand" -> false
                "dreameater" -> target.status == BattleMath.SLEEP || target.ability == "comatose"
                "snore" -> user.status == BattleMath.SLEEP || user.ability == "comatose"
                "steelroller" -> terrain.isNotEmpty()
                "poltergeist" -> target.item.isNotEmpty()
                "synchronoise" -> target.types.any { it in user.types }
                "endeavor" -> user.hp < target.hp
                "burnup" -> user.hasType("fire")
                "doubleshock" -> user.hasType("electric")
                "hyperspacefury" -> user.species == "hoopaunbound"
                "aurawheel" -> user.species.startsWith("morpeko")
                "spitup" -> "stockpile" in user.volatiles
                "fling" -> Mechanics.item(m.userItem).has("fling")
                "naturalgift" -> Mechanics.item(m.userItem).has("gift")
                else -> true
            }
            if (!works) return FAILS
            if ("gravity" in flags && "gravity" in field.rooms) return FAILS
            if (field.weather == "desolateland" && type == "water" && m.openWeather != "") return FAILS
            if (field.weather == "primordialsea" && type == "fire" && m.openWeather != "") return FAILS
            if ("damp" in setOf(m.userAbility, m.targetAbility) && id in EXPLOSIONS) return FAILS
            if (priority > 0) {
                if (m.targetAbility in PRIORITY_BLOCKERS) return FAILS
                if (terrain == "psychicterrain" && m.targetGrounded) return FAILS
            }
            return null
        }

        private fun isImmune(): Boolean {
            if ("powder" in flags && target.hasType("grass")) return true
            if (type == "none") return false
            val ignored = data.set("ignoreImmunity")
            if ("all" in ignored || type in ignored) return false
            if (m.userAbility in setOf("scrappy", "mindseye") && (type == "normal" || type == "fighting")) return false
            val lifted = m.targetItem == "ringtarget"
            if (type == "ground") return !m.grounded(target, m.targetAbility, m.targetItem, ignoreFlying = lifted)
            if (lifted) return false
            return target.types.any { t ->
                TypeChart.against(type, listOf(t)) == 0.0 &&
                    !(t == "ghost" && "foresight" in target.volatiles) && !(t == "dark" && "miracleeye" in target.volatiles)
            }
        }

        private fun abilityBlocks(): String? {
            val absorbed = when (m.targetAbility) {
                "bulletproof" -> "bullet" in flags
                "soundproof" -> "sound" in flags
                "overcoat" -> "powder" in flags
                "voltabsorb", "lightningrod", "motordrive" -> type == "electric"
                "waterabsorb", "stormdrain", "dryskin" -> type == "water"
                "eartheater" -> type == "ground"
                "flashfire", "wellbakedbody" -> type == "fire"
                "sapsipper" -> type == "grass"
                "windrider" -> "wind" in flags
                "wonderguard" -> type != "none" && typeMod <= 0
                "sturdy" -> data.has("ohko")
                else -> false
            }
            if (absorbed || (m.targetItem == "safetygoggles" && "powder" in flags)) return IMMUNE
            if (data["ohko"].let { it != null && (user.level < target.level || target.hasType(it)) }) return IMMUNE
            return null
        }

        private fun effectiveness(): Int {
            if (type == "stellar") return if (target.tera != null) 1 else 0
            val broken = m.targetAbility
            if (broken == "disguise" && target.species in setOf("mimikyu", "mimikyutotem")) return 0
            if (broken == "iceface" && physical && target.species == "eiscue") return 0
            if (id == "thousandarrows" && target.hasType("flying") && !m.targetGrounded) return 0
            val total = target.types.sumOf { t ->
                var step = steps(type, t)
                if (id == "freezedry" && t == "water") step = 1
                if (id == "flyingpress") step += steps("flying", t)
                if (type == "ground" && m.targetItem == "ironball" && target.hasType("flying") &&
                    "ingrain" !in target.volatiles && "smackdown" !in target.volatiles && "gravity" !in field.rooms) step = 0
                if (m.openWeather == "deltastream" && t == "flying" && step > 0) step = 0
                step
            } + if ("tarshot" in target.volatiles && type == "fire") 1 else 0
            if (broken == "terashell" && target.species == "terapagosterastal" && target.hp >= target.maxHp) return -1
            return total
        }

        private fun steps(attack: String, defender: String) = when (TypeChart.against(attack, listOf(defender))) {
            2.0 -> 1
            0.5 -> -1
            else -> 0
        }

        private fun isCrit(): Boolean {
            if (m.targetAbility in setOf("shellarmor", "battlearmor") || "luckychant" in target.side) return false
            if (m.targetAbility == "disguise" && target.species in setOf("mimikyu", "mimikyutotem")) return false
            if (m.targetAbility == "iceface" && physical && target.species == "eiscue") return false
            if (data.has("neverCrit")) return false
            if (data.has("alwaysCrit") || "laserfocus" in user.volatiles) return true
            return wantCrit || critStage() >= 3
        }

        /** 3 or more always lands a critical hit. */
        fun critStage(): Int {
            if (m.userAbility == "merciless" && target.status in setOf(BattleMath.POISON, BattleMath.TOXIC)) return 5
            var stage = data.int("crit")
            if (m.userAbility == "superluck") stage++
            if ("focusenergy" in user.volatiles) stage += 2
            stage += when (m.userItem) {
                "scopelens", "razorclaw" -> 1
                "leek", "stick" -> if (user.species.startsWith("farfetchd") || (m.userItem == "leek" && user.species == "sirfetchd")) 2 else 0
                "luckypunch" -> if (user.species == "chansey") 2 else 0
                else -> 0
            }
            return stage
        }

        // ---- Power ----------------------------------------------------------

        private fun fixedDamage(): Int? = when {
            data.has("ohko") -> target.maxHp
            data["fixed"] == "level" -> user.level
            data.has("fixed") -> data.int("fixed")
            else -> when (id) {
                "superfang", "naturesmadness", "ruination" -> (target.hp / 2).coerceAtLeast(1)
                "endeavor" -> target.hp - user.hp
                "finalgambit" -> user.hp
                else -> null
            }
        }

        private fun speedOf(f: Fighter) = Speed.of(f, if (f === user) target else user, field)

        private fun basePower(): Int {
            val targetWeight by lazy { weightHg(target, m.targetAbility, m.targetItem) }
            val userWeight by lazy { weightHg(user, m.userAbility, m.userItem) }
            fun hpShare(max: Int): Int {
                val share = 100L * (target.hp * 4096L / target.maxHp)
                return ((max * share + 2047) / 4096 / 100).toInt().coerceAtLeast(1)
            }
            val statused = target.status != null || target.ability == "comatose"
            return when (id) {
                "acrobatics" -> if (user.item.isEmpty() || Mechanics.item(m.userItem)["gem"] == type) power * 2 else power
                "assurance", "avalanche", "revenge", "round", "stompingtantrum", "temperflare", "pursuit" -> power
                "boltbeak", "fishiousrend" -> if (turn.targetStillToMove || turn.targetJustArrived) power * 2 else power
                "payback" -> if (turn.targetStillToMove || turn.targetJustArrived) power else power * 2
                "crushgrip", "wringout" -> hpShare(120)
                "hardpress" -> hpShare(100)
                "dragonenergy", "eruption", "waterspout" -> (power.toLong() * user.hp / user.maxHp).toInt().coerceAtLeast(1)
                "electroball" -> {
                    val theirs = speedOf(target)
                    listOf(40, 60, 80, 120, 150)[if (theirs == 0) 0 else (speedOf(user) / theirs).coerceAtMost(4)]
                }
                "gyroball" -> speedOf(user).let { ours -> if (ours == 0) 1 else (25 * speedOf(target) / ours + 1).coerceAtMost(150) }
                "flail", "reversal" -> when ((user.hp * 48 / user.maxHp).coerceAtLeast(1)) {
                    in 0..1 -> 200
                    in 2..4 -> 150
                    in 5..9 -> 100
                    in 10..16 -> 80
                    in 17..32 -> 40
                    else -> 20
                }
                "frustration" -> ((255 - user.friendship) * 10 / 25).coerceAtLeast(1)
                "return", "pikapapow", "veeveevolley" -> (user.friendship * 10 / 25).coerceAtLeast(1)
                "grassknot", "lowkick" -> when {
                    targetWeight >= 2000 -> 120
                    targetWeight >= 1000 -> 100
                    targetWeight >= 500 -> 80
                    targetWeight >= 250 -> 60
                    targetWeight >= 100 -> 40
                    else -> 20
                }
                "heatcrash", "heavyslam" -> when {
                    userWeight >= targetWeight * 5 -> 120
                    userWeight >= targetWeight * 4 -> 100
                    userWeight >= targetWeight * 3 -> 80
                    userWeight >= targetWeight * 2 -> 60
                    else -> 40
                }
                "hex", "infernalparade" -> if (statused) power * 2 else power
                "smellingsalts" -> if (target.status == BattleMath.PARALYSIS) power * 2 else power
                "wakeupslap" -> if (target.status == BattleMath.SLEEP || target.ability == "comatose") power * 2 else power
                "lastrespects" -> 50 + 50 * user.faintedAllies
                "powertrip", "storedpower" -> power + 20 * user.positiveStages
                "punishment" -> (60 + 20 * target.positiveStages).coerceAtMost(200)
                "risingvoltage" -> if (terrain == "electricterrain" && m.targetGrounded) power * 2 else power
                "terrainpulse" -> if (terrain.isNotEmpty() && m.userGrounded) power * 2 else power
                "weatherball" -> if (m.userWeather in SUN + RAIN + SNOW + "sandstorm") power * 2 else power
                "terablast" -> if (user.tera == "stellar") 100 else power
                "watershuriken" -> if (user.species == "greninjaash" && m.userAbility == "battlebond") power + 5 else power
                "trumpcard" -> when (turn.pp) { 0 -> 200; 1 -> 80; 2 -> 60; 3 -> 50; else -> 40 }
                "fling" -> Mechanics.item(m.userItem).int("fling")
                "naturalgift" -> Mechanics.item(m.userItem)["gift"]?.substringAfter(':')?.toInt() ?: 0
                "spitup" -> 100
                "tripleaxel" -> 20 * turn.hit
                "triplekick" -> 10 * turn.hit
                else -> power
            }
        }

        private fun modifiedPower(start: Int): Int {
            val power = start
            val chain = Chain()
            val a = m.userAbility
            // In the engine's priority order.
            if (a == "technician" && power <= 60) chain.oneAndAHalf()
            if (a == "rivalry" && user.gender.isNotEmpty() && target.gender.isNotEmpty() && user.gender != "N" && target.gender != "N") {
                if (user.gender == target.gender) chain.times(5, 4) else chain.times(3, 4)
            }
            if (converted) chain.times(4915)
            if (a == "reckless" && (data.has("recoil") || data.has("crash"))) chain.times(4915)
            if (a == "ironfist" && "punch" in flags) chain.times(4915)
            if (m.userItem == "punchingglove" && "punch" in flags) chain.times(4506)
            if (a == "steelyspirit" && type == "steel") chain.oneAndAHalf()
            if (sheerForce) chain.times(5325)
            if (a == "analytic" && !turn.targetStillToMove) chain.times(5325)
            if (a == "toughclaws" && "contact" in flags) chain.times(5325)
            if (a == "sandforce" && m.openWeather == "sandstorm" && type in setOf("rock", "ground", "steel")) chain.times(5325)
            if (a == "supremeoverlord") chain.times(OVERLORD[user.faintedAllies.coerceIn(0, 5)])
            for ((aura, boosted) in listOf("darkaura" to "dark", "fairyaura" to "fairy")) {
                if (type == boosted && ((a == aura && !gone) || m.targetAbility == aura)) {
                    chain.times(if (a == "aurabreak" || m.targetAbility == "aurabreak") 3072 else 5448)
                }
            }
            if (a == "sharpness" && "slicing" in flags) chain.oneAndAHalf()
            if (a == "strongjaw" && "bite" in flags) chain.oneAndAHalf()
            if (a == "megalauncher" && "pulse" in flags) chain.oneAndAHalf()
            if (a == "toxicboost" && physical && user.status in setOf(BattleMath.POISON, BattleMath.TOXIC)) chain.oneAndAHalf()
            if (a == "flareboost" && !physical && user.status == BattleMath.BURN) chain.oneAndAHalf()
            if (m.targetAbility == "dryskin" && type == "fire") chain.times(5, 4)
            if (m.userItem == "muscleband" && physical) chain.times(4505)
            if (m.userItem == "wiseglasses" && !physical) chain.times(4505)
            val item = Mechanics.item(m.userItem)
            if (item["boosts"] == type || signatureItem(m.userItem)) chain.times(4915)
            if (item["gem"] == type && "pledgecombo" !in flags) chain.times(5325)
            if ("helpinghand" in user.volatiles) chain.oneAndAHalf()
            if ("charge" in user.volatiles && type == "electric") chain.double()
            if (a == "punkrock" && "sound" in flags) chain.times(5325)
            when (terrain) {
                "electricterrain" -> if (type == "electric" && m.userGrounded) chain.times(5325)
                "psychicterrain" -> if (type == "psychic" && m.userGrounded) chain.times(5325)
                "mistyterrain" -> if (type == "dragon" && m.targetGrounded) chain.half()
                "grassyterrain" -> {
                    if (id in setOf("earthquake", "bulldoze", "magnitude") && m.targetGrounded) chain.half()
                    else if (type == "grass" && m.userGrounded) chain.times(5325)
                }
            }
            ownPower(chain)
            return chain.apply(power)
        }

        /** Conditions written on the move itself. */
        private fun ownPower(chain: Chain) {
            when (id) {
                "barbbarrage", "venoshock" -> if (target.status in setOf(BattleMath.POISON, BattleMath.TOXIC)) chain.double()
                "brine" -> if (target.hp * 2 <= target.maxHp) chain.double()
                "collisioncourse", "electrodrift" -> if (typeMod > 0) chain.times(5461)
                "expandingforce" -> if (terrain == "psychicterrain" && m.userGrounded) chain.oneAndAHalf()
                "facade" -> if (user.status != null && user.status != BattleMath.SLEEP) chain.double()
                "gravapple" -> if ("gravity" in field.rooms) chain.oneAndAHalf()
                "knockoff" -> if (target.item.isNotEmpty() && removable(target)) chain.oneAndAHalf()
                "mistyexplosion" -> if (terrain == "mistyterrain" && m.userGrounded) chain.oneAndAHalf()
                "psyblade" -> if (terrain == "electricterrain") chain.oneAndAHalf()
                "solarbeam", "solarblade" -> if (m.userWeather in RAIN + SNOW + "sandstorm") chain.half()
            }
        }

        private fun removable(f: Fighter) = Damage.removable(f)

        private fun signatureItem(item: String): Boolean {
            val s = user.species
            return when (item) {
                "adamantorb", "adamantcrystal" -> s.startsWith("dialga") && type in setOf("steel", "dragon")
                "lustrousorb", "lustrousglobe" -> s.startsWith("palkia") && type in setOf("water", "dragon")
                "griseousorb", "griseouscore" -> s.startsWith("giratina") && type in setOf("ghost", "dragon")
                "souldew" -> (s.startsWith("latias") || s.startsWith("latios")) && type in setOf("psychic", "dragon")
                "cornerstonemask" -> s.startsWith("ogerponcornerstone")
                "hearthflamemask" -> s.startsWith("ogerponhearthflame")
                "wellspringmask" -> s.startsWith("ogerponwellspring")
                else -> false
            }
        }

        // ---- Stats ----------------------------------------------------------

        private fun attack(crit: Boolean): Int {
            val source = if (data["atkFrom"] == "target") target else user
            val stat = data["atkStat"] ?: if (physical) StatId.ATK else StatId.SPA
            // Wonder Room swaps the stats, and for Body Press which boosts count as well.
            val swapped = "wonderroom" in field.rooms && stat in GUARDS
            var stage = source.stage(if (swapped) GUARDS.first { it != stat } else stat)
            // It takes the target's boosts for itself before hitting.
            if (id == "spectralthief") stage = (stage + target.stage(stat).coerceAtLeast(0)).coerceAtMost(6)
            if (m.targetAbility == "unaware") stage = 0
            if (crit && stage < 0) stage = 0
            var value = Chain.staged(source.stats.getValue(stat), stage)
            val chain = Chain()
            val a = m.userAbility
            val d = m.targetAbility
            if (a in PINCH && PINCH[a] == type && userHp <= user.maxHp / 3.0) chain.oneAndAHalf()
            when (a) {
                "guts" -> if (physical && user.status != null) chain.oneAndAHalf()
                "hugepower", "purepower" -> if (physical) chain.double()
                "hustle" -> if (physical) value = Chain.modify(value, 3, 2)
                "gorillatactics" -> if (physical) chain.oneAndAHalf()
                "defeatist" -> if (userHp <= user.maxHp / 2.0) chain.half()
                "solarpower" -> if (!physical && m.userWeather in SUN) chain.oneAndAHalf()
                "flowergift" -> if (physical && m.userWeather in SUN && user.species.startsWith("cherrim")) chain.oneAndAHalf()
                "orichalcumpulse" -> if (physical && m.userWeather in SUN) chain.times(5461)
                "hadronengine" -> if (!physical && terrain == "electricterrain") chain.times(5461)
                "dragonsmaw" -> if (type == "dragon") chain.oneAndAHalf()
                "rockypayload" -> if (type == "rock") chain.oneAndAHalf()
                "steelworker" -> if (type == "steel") chain.oneAndAHalf()
                "transistor" -> if (type == "electric") chain.times(5325)
                "waterbubble" -> if (type == "water") chain.double()
                "stakeout" -> if (turn.targetJustArrived) chain.double()
                "flashfire" -> if (type == "fire" && "flashfire" in user.volatiles) chain.oneAndAHalf()
            }
            if (physical && "slowstart" in user.volatiles) chain.half()
            if (Speed.paradoxStat(user, a, field) == (if (physical) StatId.ATK else StatId.SPA)) chain.times(5325)
            when (d) {
                "thickfat" -> if (type == "ice" || type == "fire") chain.half()
                "heatproof", "waterbubble" -> if (type == "fire") chain.half()
                "purifyingsalt" -> if (type == "ghost") chain.half()
                "tabletsofruin" -> if (physical && a != "tabletsofruin") chain.times(3, 4)
                "vesselofruin" -> if (!physical && a != "vesselofruin") chain.times(3, 4)
            }
            when (m.userItem) {
                "choiceband" -> if (physical) chain.oneAndAHalf()
                "choicespecs" -> if (!physical) chain.oneAndAHalf()
                "lightball" -> if (user.species.startsWith("pikachu")) chain.double()
                "thickclub" -> if (physical && (user.species.startsWith("cubone") || user.species.startsWith("marowak"))) chain.double()
                "deepseatooth" -> if (!physical && user.species == "clamperl") chain.double()
            }
            return chain.apply(value)
        }

        private fun defence(crit: Boolean): Int {
            var stat = data["defStat"] ?: if (physical) StatId.DEF else StatId.SPD
            val isDef = stat == StatId.DEF
            var stage = target.stage(stat)
            if (m.userAbility == "unaware" || data.has("ignoreDef")) stage = 0
            if (id == "spectralthief") stage = stage.coerceAtMost(0)
            if (crit && stage > 0) stage = 0
            if ("wonderroom" in field.rooms) stat = if (isDef) StatId.SPD else StatId.DEF
            var value = Chain.staged(target.stats.getValue(stat), stage)
            if (isDef && m.openWeather == "snow" && target.hasType("ice")) value = Chain.modify(value, 3, 2)
            if (!isDef && m.openWeather == "sandstorm" && target.hasType("rock")) value = Chain.modify(value, 3, 2)
            val chain = Chain()
            val d = m.targetAbility
            if (isDef) {
                if (d == "furcoat") chain.double()
                if (d == "marvelscale" && target.status != null) chain.oneAndAHalf()
                if (d == "grasspelt" && terrain == "grassyterrain") chain.oneAndAHalf()
                if (m.targetItem == "metalpowder" && target.species == "ditto") chain.double()
                if (m.userAbility == "swordofruin" && !gone && d != "swordofruin") chain.times(3, 4)
            } else {
                if (d == "flowergift" && m.targetWeather in SUN && target.species.startsWith("cherrim")) chain.oneAndAHalf()
                if (m.targetItem == "assaultvest") chain.oneAndAHalf()
                if (m.targetItem == "deepseascale" && target.species == "clamperl") chain.double()
                if (m.userAbility == "beadsofruin" && !gone && d != "beadsofruin") chain.times(3, 4)
            }
            if (Speed.paradoxStat(target, d, field) == (if (isDef) StatId.DEF else StatId.SPD)) chain.times(5325)
            if (m.targetItem == "eviolite" && Mechanics.canStillEvolve(target.species)) chain.oneAndAHalf()
            return chain.apply(value)
        }

        // ---- Everything after the roll --------------------------------------

        private fun finish(base: Int, crit: Boolean, roll: Int): Int {
            var damage = base + 2
            damage = weather(damage)
            if (crit) damage = damage * 3 / 2
            damage = damage * roll / 100
            damage = stab(damage)
            repeat(typeMod.coerceAtLeast(0)) { damage *= 2 }
            repeat((-typeMod).coerceAtLeast(0)) { damage /= 2 }
            if (user.status == BattleMath.BURN && physical && m.userAbility != "guts" && id != "facade") damage = Chain.modify(damage, 1, 2)

            val chain = Chain()
            val a = m.userAbility
            val d = m.targetAbility
            if (a == "sniper" && crit) chain.oneAndAHalf()
            if (a == "tintedlens" && typeMod < 0) chain.double()
            if (a == "neuroforce" && typeMod > 0) chain.times(5120)
            if (m.userItem == "expertbelt" && typeMod > 0) chain.times(4915)
            if (m.userItem == "lifeorb") chain.times(5324)
            when (d) {
                "filter", "solidrock", "prismarmor" -> if (typeMod > 0) chain.times(3, 4)
                "multiscale", "shadowshield" -> if (target.hp >= target.maxHp) chain.half()
                "icescales" -> if (!physical) chain.half()
                "punkrock" -> if ("sound" in flags) chain.half()
                "fluffy" -> when {
                    type == "fire" && "contact" !in flags -> chain.double()
                    type != "fire" && "contact" in flags -> chain.half()
                }
            }
            if ("glaiverush" in target.volatiles) chain.double()
            if ("minimize" in target.volatiles && id in STOMPS) chain.double()
            val weakens = Mechanics.item(m.targetItem)["weakens"]
            if (weakens == type && (typeMod > 0 || type == "normal") && m.userAbility !in BERRY_BLOCKERS) {
                if (d == "ripen") chain.times(1, 4) else chain.half()
            }
            val pierces = crit || a == "infiltrator" || data.has("infiltrates") || id in SCREEN_BREAKERS
            if (!pierces && ("auroraveil" in target.side || (if (physical) "reflect" else "lightscreen") in target.side)) chain.half()
            damage = chain.apply(damage)
            return damage.coerceAtLeast(1) and 0xFFFF
        }

        private fun weather(damage: Int): Int {
            val weather = m.openWeather
            if (id == "hydrosteam" && weather in SUN && weather == "sunnyday" && m.userItem != "utilityumbrella") return Chain.modify(damage, 3, 2)
            if (m.targetItem == "utilityumbrella") return damage
            return when {
                weather in SUN && type == "fire" || weather in RAIN && type == "water" -> Chain.modify(damage, 3, 2)
                weather == "sunnyday" && type == "water" || weather == "raindance" && type == "fire" -> Chain.modify(damage, 1, 2)
                else -> damage
            }
        }

        private fun stab(damage: Int): Int {
            if (type == "none") return damage
            // Protean and Libero change its type to match, once each time it comes in.
            val shifts = m.userAbility in setOf("protean", "libero") &&
                !user.species.startsWith("arceus") && !user.species.startsWith("silvally") && "typechanged" !in user.volatiles && user.tera == null
            val same = shifts || user.hasType(type) || type in user.originalTypes
            var twice = user.tera == type && type in user.originalTypes
            if (user.tera == "stellar") return if (same) damage * 2 else Chain.modify(damage, 4915)
            if (m.userAbility == "adaptability" && user.hasType(type)) {
                if (twice) return Chain.modify(damage, 9, 4)
                twice = true
            }
            return if (twice) damage * 2 else if (same) Chain.modify(damage, 3, 2) else damage
        }
    }

    fun isParadox(f: Fighter) = f.ability == "protosynthesis" || f.ability == "quarkdrive"

    private val KEEP_TYPE = setOf(
        "judgment", "multiattack", "naturalgift", "revelationdance", "technoblast", "terrainpulse", "weatherball", "struggle"
    )
    private val EXPLOSIONS = setOf("explosion", "selfdestruct", "mistyexplosion", "mindblown")
    private val PRIORITY_BLOCKERS = setOf("queenlymajesty", "dazzling", "armortail")
    private val SCREEN_BREAKERS = setOf("brickbreak", "psychicfangs", "ragingbull")
    private val BERRY_BLOCKERS = setOf("unnerve", "asone", "asoneglastrier", "asonespectrier")
    private val STOMPS = setOf(
        "stomp", "steamroller", "bodyslam", "flyingpress", "dragonrush", "heatcrash", "heavyslam", "maliciousmoonsault"
    )
    private val GUARDS = listOf(StatId.DEF, StatId.SPD)
    private val PINCH = mapOf("blaze" to "fire", "torrent" to "water", "overgrow" to "grass", "swarm" to "bug")
    private val OVERLORD = intArrayOf(4096, 4506, 4915, 5325, 5734, 6144)
}
