package com.xanzure.stevesrotom.brain

import com.xanzure.stevesrotom.brain.Matchup.Companion.MOLD_BREAKERS
import com.xanzure.stevesrotom.brain.Matchup.Companion.RAIN
import com.xanzure.stevesrotom.brain.Matchup.Companion.SNOW
import com.xanzure.stevesrotom.brain.Matchup.Companion.SUN

/** Abilities, items, statuses and stat stages, as they act on a simulated battle. */
internal class SimEffects(private val sim: Simulator) {
    private val state = sim.state
    private val dice = sim.dice
    private fun mon(side: Int) = state.sides[side].active
    private fun sideOf(mon: SimMon) = if (state.sides[0].active === mon) 0 else 1

    // ---- What is in effect ----------------------------------------------------

    private fun gas() = mon(0).let { it.ability == GAS && it.hp > 0 } || mon(1).let { it.ability == GAS && it.hp > 0 }

    /** The ability that is actually working. */
    fun ability(mon: SimMon): String = when {
        mon.has("gastroacid") -> ""
        mon.ability != GAS && gas() && mon.item != "abilityshield" && !Mechanics.ability(mon.ability).has("permanent") -> ""
        else -> mon.ability
    }

    /** The target's ability as this move meets it, so "" when Mold Breaker ignores it. */
    fun targetAbility(user: SimMon, target: SimMon, move: MoveInfo): String {
        val ability = ability(target)
        val ignored = (move.data.has("ignoreAbility") || ability(user) in MOLD_BREAKERS || (ability(user) == "myceliummight" && move.status)) &&
            target.item != "abilityshield" && Mechanics.ability(ability).has("breakable")
        return if (ignored) "" else ability
    }

    fun item(mon: SimMon): String = when {
        mon.item.isEmpty() || "magicroom" in state.field.rooms || mon.has("embargo") -> ""
        mon.ability == "klutz" && ability(mon) == "klutz" && !Mechanics.item(mon.item).has("ignoresKlutz") -> ""
        else -> mon.item
    }

    fun weather(): String =
        if (state.field.weather.isNotEmpty() && (0..1).any { mon(it).hp > 0 && ability(mon(it)) in CALM }) "" else state.field.weather

    fun weatherOn(mon: SimMon): String = weather().let { if (item(mon) == "utilityumbrella" && (it in SUN || it in RAIN)) "" else it }

    fun grounded(mon: SimMon): Boolean = when {
        "gravity" in state.field.rooms || mon.has("ingrain") || mon.has("smackdown") || item(mon) == "ironball" -> true
        mon.hasType("flying") || ability(mon) == "levitate" || mon.has("magnetrise") || mon.has("telekinesis") -> false
        else -> item(mon) != "airballoon"
    }

    fun speed(side: Int): Int = Speed.of(mon(side).fighter(state.sides[side]), mon(1 - side).fighter(state.sides[1 - side]), state.field)

    /** Priority, with a fraction for what acts first or last within its bracket. */
    fun priority(action: SimAction): Double {
        val mon = mon(action.side)
        val move = action.move!!
        val base = Damage.priority(move, mon.fighter(state.sides[action.side]), state.field)
        val within = when {
            ability(mon) == "myceliummight" && move.status -> -0.1
            ability(mon) == "stall" -> -0.1
            item(mon) == "laggingtail" || item(mon) == "fullincense" -> -0.1
            else -> if (action.early) 0.1 else 0.0
        }
        return base + within
    }

    /** Custap Berry, Quick Claw and Quick Draw, decided once when the turn begins. */
    fun actsEarly(side: Int, move: MoveInfo): Boolean {
        val mon = mon(side)
        val item = item(mon)
        if (item != "custapberry" && item != "quickclaw" && ability(mon) != "quickdraw") return false
        if (Damage.priority(move, mon.fighter(state.sides[side]), state.field) > 0) return false
        if (item == "custapberry" && ability(mon(1 - side)) !in NERVE && (mon.hp <= mon.maxHp / 4.0 || (ability(mon) == "gluttony" && mon.hp <= mon.maxHp / 2.0))) { eat(side, item); return true }
        if (item == "quickclaw") return dice.chance(1, 5)
        return ability(mon) == "quickdraw" && !move.status && dice.chance(3, 10)
    }

    fun maxPp(move: MoveInfo): Int = move.data.int("pp")

    // ---- Choosing -------------------------------------------------------------

    fun canSelect(mon: SimMon, side: Int, move: MoveInfo): Boolean {
        val held = mon.choiceMove
        if (held.isNotEmpty() && held != move.id && (item(mon) in Simulator.CHOICE || ability(mon) == "gorillatactics") && mon.moves.any { it.id == held }) return false
        if (mon.volatiles.isNotEmpty()) {
            if (mon.has("encore") && move.id != mon.encoreMove && mon.moves.any { it.id == mon.encoreMove }) return false
            if (mon.has("taunt") && move.status) return false
            if (mon.has("disable") && move.id == mon.disabledMove) return false
            if (mon.has("throatchop") && "sound" in move.data.set("flags")) return false
            if (mon.has("healblock") && "heal" in move.data.set("flags")) return false
            if (mon.has("torment") && move.id == mon.lastMove) return false
        }
        if (move.status && item(mon) == "assaultvest") return false
        if (move.id == mon.lastMove && "cantusetwice" in move.data.set("flags")) return false
        if ("gravity" in state.field.rooms && "gravity" in move.data.set("flags")) return false
        return true
    }

    fun trapped(side: Int): Boolean {
        val mon = mon(side)
        val foe = mon(1 - side)
        if (mon.hasType("ghost") || item(mon) == "shedshell") return false
        if (mon.has("partiallytrapped") || mon.has("trapped") || mon.has("ingrain") || mon.has("noretreat")) return true
        if (foe.hp <= 0) return false
        return when (ability(foe)) {
            "shadowtag" -> ability(mon) != "shadowtag"
            "arenatrap" -> grounded(mon)
            "magnetpull" -> mon.hasType("steel")
            else -> false
        }
    }

    // ---- HP -------------------------------------------------------------------

    /** Damage from anything but a move, which Magic Guard stops. Returns the HP lost. */
    fun hurt(mon: SimMon, amount: Int): Int {
        if (mon.hp <= 0 || ability(mon) == "magicguard") return 0
        return hurtDirectly(mon, amount)
    }

    fun hurtDirectly(mon: SimMon, amount: Int): Int {
        val lost = amount.coerceIn(1, mon.hp.coerceAtLeast(1))
        mon.hp -= lost
        mon.hurtThisTurn = true
        return lost
    }

    fun heal(mon: SimMon, amount: Int): Boolean {
        if (mon.hp <= 0 || mon.hp >= mon.maxHp || mon.has("healblock")) return false
        mon.hp = (mon.hp + amount.coerceAtLeast(1)).coerceAtMost(mon.maxHp)
        return true
    }

    fun rooted(mon: SimMon, amount: Int) = if (item(mon) == "bigroot") Chain.modify(amount, 5324) else amount

    /** [mon] drinks HP taken from [from]. */
    fun sip(mon: SimMon, from: SimMon, amount: Int) {
        if (ability(from) == "liquidooze") hurt(mon, rooted(mon, amount)) else heal(mon, rooted(mon, amount))
    }

    // ---- Stat stages ------------------------------------------------------------

    /** Changes stages, [by] being the side that caused it. Returns whether anything changed. */
    fun boost(side: Int, change: Map<String, Int>, by: Int, intimidate: Boolean = false, reflected: Boolean = false, move: MoveInfo? = null): Boolean {
        val mon = mon(side)
        val foe = state.sides[1 - side]
        if (mon.hp <= 0 || foe.left - (if (foe.active.hp <= 0 && !foe.active.fainted) 1 else 0) <= 0) return false
        val ability = if (move != null && by != side) targetAbility(mon(by), mon, move) else ability(mon)
        var wanted = when (ability) {
            "contrary" -> change.mapValues { -it.value }
            "simple" -> change.mapValues { it.value * 2 }
            else -> change
        }
        if (by != side) {
            val drops = wanted.filterValues { it < 0 }.keys
            if (drops.isNotEmpty()) {
                val shielded = when {
                    ability in CLEAR || item(mon) == "clearamulet" || "mist" in state.sides[side].conditions -> drops
                    ability == "flowerveil" && mon.hasType("grass") -> drops
                    intimidate && ability in FEARLESS -> setOf(StatId.ATK)
                    ability == "hypercutter" -> setOf(StatId.ATK)
                    ability == "bigpecks" -> setOf(StatId.DEF)
                    ability in SHARP_EYED -> setOf("accuracy")
                    else -> emptySet()
                }
                if (ability == "mirrorarmor" && !reflected) {
                    boost(by, wanted.filterKeys { it in drops && mon.boost(it) > -6 }, side, reflected = true)
                    wanted = wanted - drops
                } else wanted = wanted - (shielded intersect drops)
            }
        }
        val next = HashMap(mon.boosts)
        var changed = false
        var lowered = false
        for ((stat, by2) in wanted) {
            val old = next[stat] ?: 0
            val new = (old + by2).coerceIn(-6, 6)
            if (new == old) continue
            changed = true
            if (new < old) { lowered = true; mon.loweredThisTurn = true; mon.ejecting = true } else mon.raisedThisTurn = true
            if (new == 0) next.remove(stat) else next[stat] = new
        }
        if (changed) mon.boosts = next
        if (lowered && by != side) {
            if (ability(mon) == "defiant") boost(side, mapOf(StatId.ATK to 2), side)
            if (ability(mon) == "competitive") boost(side, mapOf(StatId.SPA to 2), side)
        }
        if (intimidate && ability(mon) == "rattled") boost(side, mapOf(StatId.SPE to 1), side)
        return changed
    }

    // ---- Status -----------------------------------------------------------------

    fun cure(mon: SimMon) { mon.status = null; mon.statusCount = 0 }

    /** Whether a status could take hold, ignoring any it already has. */
    fun canHaveStatus(side: Int, status: String, by: Int, move: MoveInfo?): Boolean {
        val mon = mon(side)
        val source = mon(by)
        val ability = if (move != null && by != side) targetAbility(source, mon, move) else ability(mon)
        val poison = status == BattleMath.POISON || status == BattleMath.TOXIC
        when (status) {
            BattleMath.BURN -> if (mon.hasType("fire") || ability in BURN_PROOF) return false
            BattleMath.PARALYSIS -> if (mon.hasType("electric") || ability == "limber") return false
            BattleMath.FROZEN -> if (mon.hasType("ice") || ability == "magmaarmor" || weatherOn(mon) in SUN) return false
            BattleMath.SLEEP -> if (ability in SLEEPLESS || (state.field.terrain == "electricterrain" && grounded(mon))) return false
            else -> if (ability == "immunity" || ability == "pastelveil" || ((mon.hasType("poison") || mon.hasType("steel")) && !(poison && ability(source) == "corrosion"))) return false
        }
        if (ability == "comatose" || ability == "purifyingsalt" || (ability == "leafguard" && weatherOn(mon) in SUN)) return false
        if (ability == "flowerveil" && mon.hasType("grass")) return false
        if (mon.ability == "shieldsdown" && mon.species == "miniormeteor") return false
        if (state.field.terrain == "mistyterrain" && grounded(mon)) return false
        if (by != side && "safeguard" in state.sides[side].conditions && ability(source) != "infiltrator") return false
        return true
    }

    fun setStatus(side: Int, status: String, by: Int, move: MoveInfo?): Boolean {
        val mon = mon(side)
        if (mon.hp <= 0 || mon.status != null || !canHaveStatus(side, status, by, move)) return false
        mon.status = status
        mon.statusCount = if (status == BattleMath.SLEEP) 2 + dice.next(3) else 0
        if (by != side) {
            if (ability(mon) == "synchronize" && status != BattleMath.SLEEP && status != BattleMath.FROZEN) setStatus(by, status, side, null)
            if (ability(mon(by)) == "poisonpuppeteer" && move != null && (status == BattleMath.POISON || status == BattleMath.TOXIC)) confuse(side, by)
        }
        return true
    }

    fun confuse(side: Int, by: Int, move: MoveInfo? = null): Boolean {
        val mon = mon(side)
        if (mon.hp <= 0 || mon.has("confusion")) return false
        val ability = if (move != null && by != side) targetAbility(mon(by), mon, move) else ability(mon)
        if (ability == "owntempo" || (state.field.terrain == "mistyterrain" && grounded(mon))) return false
        if (by != side && "safeguard" in state.sides[side].conditions && ability(mon(by)) != "infiltrator") return false
        val from = if (move?.id == "axekick") 3 else 2
        mon.volatiles = mon.volatiles + ("confusion" to from + dice.next(6 - from))
        return true
    }

    /** Everything that can stop a Pokémon from moving, in the engine's order. */
    fun beforeMove(side: Int, move: MoveInfo): Boolean {
        val mon = mon(side)
        val flags = move.data.set("flags")
        if (mon.status == BattleMath.SLEEP) {
            mon.statusCount -= if (ability(mon) == "earlybird") 2 else 1
            if (mon.statusCount <= 0) cure(mon) else if (move.id != "sleeptalk" && move.id != "snore") return false
        } else if (mon.status == BattleMath.FROZEN) {
            if ("defrost" in flags || dice.chance(1, 5)) cure(mon) else return false
        }
        if (ability(mon) == "truant") {
            if (mon.has("truant")) { mon.volatiles = mon.volatiles - "truant"; return false }
            mon.volatiles = mon.volatiles + ("truant" to 1)
        }
        if (mon.volatiles.isNotEmpty()) {
            if (mon.has("flinch")) {
                if (ability(mon) == "steadfast") boost(side, mapOf(StatId.SPE to 1), side)
                return false
            }
            if (mon.has("disable") && move.id == mon.disabledMove) return false
            if (mon.has("healblock") && "heal" in flags) return false
            if (mon.has("throatchop") && "sound" in flags) return false
            if (mon.has("taunt") && move.status) return false
            mon.volatiles["confusion"]?.let { turns ->
                if (turns <= 1) mon.volatiles = mon.volatiles - "confusion"
                else {
                    mon.volatiles = mon.volatiles + ("confusion" to turns - 1)
                    if (dice.chance(33, 100)) {
                        val atk = Chain.staged(mon.stats.getValue(StatId.ATK), mon.boost(StatId.ATK))
                        val def = Chain.staged(mon.stats.getValue(StatId.DEF), mon.boost(StatId.DEF)).coerceAtLeast(1)
                        val base = (2 * mon.sheet.level / 5 + 2) * 40 * atk / def / 50 + 2
                        hurtDirectly(mon, base * (100 - dice.next(16)) / 100)
                        return false
                    }
                }
            }
            if (mon.has("attract") && dice.chance(1, 2)) return false
        }
        if (mon.status == BattleMath.PARALYSIS && dice.chance(1, 4)) return false
        if (mon.has("glaiverush")) mon.volatiles = mon.volatiles - "glaiverush"
        if (mon.has("destinybond") && move.id != "destinybond") mon.volatiles = mon.volatiles - "destinybond"
        return true
    }

    // ---- Items ------------------------------------------------------------------

    /** Takes an item away, whatever the reason. */
    fun loseItem(mon: SimMon) {
        if (mon.item.isEmpty()) return
        mon.item = ""
        mon.choiceMove = ""
        if (mon.ability == "unburden") mon.volatiles = mon.volatiles + ("unburden" to 1)
    }

    fun gainItem(mon: SimMon, item: String) {
        mon.item = item
        if (item.isNotEmpty() && mon.has("unburden")) mon.volatiles = mon.volatiles - "unburden"
    }

    /** Uses an item up. */
    fun useItem(mon: SimMon) {
        mon.lastItem = mon.item
        loseItem(mon)
    }

    fun eat(side: Int, berry: String, again: Boolean = false) {
        val mon = mon(side)
        if (!again) useItem(mon)
        val twice = if (ability(mon) == "ripen") 2 else 1
        fun raise(stat: String) = boost(side, mapOf(stat to twice), side)
        when (berry) {
            "sitrusberry" -> heal(mon, mon.maxHp / 4 * twice)
            "oranberry" -> heal(mon, 10 * twice)
            "figyberry", "wikiberry", "magoberry", "aguavberry", "iapapaberry" -> heal(mon, mon.maxHp / 3 * twice)
            "lumberry" -> { cure(mon); mon.volatiles = mon.volatiles - "confusion" }
            "chestoberry", "cheriberry", "pechaberry", "rawstberry", "aspearberry" -> cure(mon)
            "persimberry" -> mon.volatiles = mon.volatiles - "confusion"
            "salacberry" -> raise(StatId.SPE)
            "liechiberry" -> raise(StatId.ATK)
            "petayaberry" -> raise(StatId.SPA)
            "ganlonberry" -> raise(StatId.DEF)
            "apicotberry" -> raise(StatId.SPD)
            "leppaberry" -> {
                val slot = mon.pp.indexOfFirst { it == 0 }.let { if (it >= 0) it else mon.pp.indices.firstOrNull { i -> mon.pp[i] < maxPp(mon.moves[i]) } ?: return }
                mon.pp = mon.pp.copyOf().also { it[slot] = (it[slot] + 10 * twice).coerceAtMost(maxPp(mon.moves[slot])) }
                if (!mon.transformed) mon.basePp = mon.pp
            }
        }
        if (ability(mon) == "cheekpouch") heal(mon, mon.maxHp / 3)
        if (ability(mon) == "cudchew" && !again) mon.volatiles = mon.volatiles + ("cudchew" to 2)
    }

    private fun wantsToEat(mon: SimMon, berry: String): Boolean {
        val quarter = mon.hp <= mon.maxHp / 4.0 || (mon.hp <= mon.maxHp / 2.0 && ability(mon) == "gluttony")
        if (berry in FILLING && mon.has("healblock")) return false
        return when (berry) {
            "sitrusberry", "oranberry" -> mon.hp <= mon.maxHp / 2.0
            "figyberry", "wikiberry", "magoberry", "aguavberry", "iapapaberry" -> quarter
            "salacberry", "liechiberry", "petayaberry", "ganlonberry", "apicotberry" -> quarter
            "lumberry" -> mon.status != null || mon.has("confusion")
            "persimberry" -> mon.has("confusion")
            "chestoberry" -> mon.status == BattleMath.SLEEP
            "cheriberry" -> mon.status == BattleMath.PARALYSIS
            "pechaberry" -> mon.status == BattleMath.POISON || mon.status == BattleMath.TOXIC
            "rawstberry" -> mon.status == BattleMath.BURN
            "aspearberry" -> mon.status == BattleMath.FROZEN
            "leppaberry" -> mon.pp.any { it == 0 }
            else -> false
        }
    }

    /** Berries, White Herb and abilities that react to the state of things. The engine does this after every action. */
    fun update() {
        for (side in 0..1) {
            val mon = mon(side)
            if (mon.hp <= 0) continue
            if (mon.item.isNotEmpty()) {
                val item = item(mon)
                if (item.endsWith("berry") && wantsToEat(mon, item) && ability(mon(1 - side)) !in NERVE) eat(side, item)
                if (item == "whiteherb" && mon.boosts.any { it.value < 0 }) { useItem(mon); mon.boosts = mon.boosts.filterValues { it > 0 } }
            }
            if (mon.status != null) {
                val ability = ability(mon)
                when (mon.status) {
                    BattleMath.BURN -> if (ability in BURN_PROOF) cure(mon)
                    BattleMath.PARALYSIS -> if (ability == "limber") cure(mon)
                    BattleMath.SLEEP -> if (ability == "insomnia" || ability == "vitalspirit") cure(mon)
                    BattleMath.POISON, BattleMath.TOXIC -> if (ability == "immunity" || ability == "pastelveil") cure(mon)
                    BattleMath.FROZEN -> if (ability == "magmaarmor") cure(mon)
                }
            }
            // Trace keeps waiting until there is something it can copy.
            if (mon.ability == "trace" && ability(mon) == "trace" && item(mon) != "abilityshield" && mon(1 - side).let { it.hp > 0 && it.ability !in UNTRACEABLE }) { mon.ability = mon(1 - side).ability; start(side) }
            if (mon.ability == "protosynthesis" || mon.ability == "quarkdrive") paradox(mon)
            if (mon.has("disguisebroke")) {
                mon.volatiles = mon.volatiles - "disguisebroke"
                hurtDirectly(mon, mon.maxHp / 8)
            }
        }
    }

    /** Protosynthesis and Quark Drive: 1 while the weather or terrain lasts, 2 from Booster Energy. */
    private fun paradox(mon: SimMon) {
        val id = mon.ability
        val state0 = mon.volatiles[id]
        val natural = if (id == "protosynthesis") weather() == "sunnyday" else state.field.terrain == "electricterrain"
        if (state0 == null) {
            if (mon.transformed || (!natural && item(mon) != "boosterenergy")) return
            if (!natural) useItem(mon)
            val f = mon.fighter(state.sides[sideOf(mon)])
            val with = f.copy(volatiles = setOf(id))
            val best = Speed.paradoxStat(with, id, state.field) ?: return
            mon.volatiles = mon.volatiles + mapOf(id to (if (natural) 1 else 2), Speed.BEST.getValue(best) to 1)
        } else if (state0 == 1 && !natural) mon.volatiles = mon.volatiles - id - Speed.BEST.values.toSet()
    }

    // ---- Weather and terrain ------------------------------------------------------

    fun setWeather(id: String, turns: Int): Boolean {
        val now = state.field.weather
        if (id.isNotEmpty() && (now == id || (now in STRONG && id !in STRONG))) return false
        state.field = state.field.copy(weather = id)
        state.weatherTurns = turns
        return true
    }

    fun setTerrain(id: String, turns: Int): Boolean {
        if (id.isNotEmpty() && state.field.terrain == id) return false
        state.field = state.field.copy(terrain = id)
        state.terrainTurns = turns
        return true
    }

    fun bringWeather(mon: SimMon, id: String): Boolean {
        val rock = when (id) { "sunnyday" -> "heatrock"; "raindance" -> "damprock"; "sandstorm" -> "smoothrock"; else -> "icyrock" }
        return setWeather(id, if (id in STRONG) 0 else if (item(mon) == rock) 8 else 5)
    }

    fun bringTerrain(mon: SimMon, id: String) = setTerrain(id, if (item(mon) == "terrainextender") 8 else 5)

    // ---- Coming in ------------------------------------------------------------------

    fun entryHazards(side: Int) {
        val s = state.sides[side]
        val mon = s.active
        if (s.conditions.isEmpty()) return
        val boots = item(mon) == "heavydutyboots"
        for (id in s.conditions.keys.toList()) {
            if (mon.hp <= 0) return
            when (id) {
                "stealthrock" -> if (!boots) hurt(mon, (mon.maxHp * TypeChart.against("rock", mon.types) / 8).toInt())
                "spikes" -> if (!boots && grounded(mon)) hurt(mon, mon.maxHp * SPIKES[s.conditions.getValue(id).coerceAtMost(3)] / 24)
                "toxicspikes" -> if (grounded(mon)) {
                    if (mon.hasType("poison")) s.conditions = s.conditions - "toxicspikes"
                    else if (!boots) setStatus(side, if (s.conditions.getValue(id) >= 2) BattleMath.TOXIC else BattleMath.POISON, side, null)
                }
                "stickyweb" -> if (!boots && grounded(mon)) boost(side, mapOf(StatId.SPE to -1), 1 - side)
            }
        }
    }

    /** What a Pokémon's ability does the moment it comes in. */
    fun start(side: Int) {
        val mon = mon(side)
        val foe = mon(1 - side)
        when (val ability = ability(mon)) {
            "intimidate" -> if (foe.hp > 0 && !foe.has("substitute")) {
                if (ability(foe) == "guarddog") boost(1 - side, mapOf(StatId.ATK to 1), 1 - side)
                else boost(1 - side, mapOf(StatId.ATK to -1), side, intimidate = true)
            }
            "drizzle" -> bringWeather(mon, "raindance")
            "drought", "orichalcumpulse" -> bringWeather(mon, "sunnyday")
            "sandstream" -> bringWeather(mon, "sandstorm")
            "snowwarning" -> bringWeather(mon, "snow")
            "desolateland", "primordialsea", "deltastream" -> bringWeather(mon, ability)
            "electricsurge", "hadronengine" -> bringTerrain(mon, "electricterrain")
            "grassysurge" -> bringTerrain(mon, "grassyterrain")
            "mistysurge" -> bringTerrain(mon, "mistyterrain")
            "psychicsurge" -> bringTerrain(mon, "psychicterrain")
            "download" -> if (foe.hp > 0) {
                val def = Chain.staged(foe.stats.getValue(StatId.DEF), foe.boost(StatId.DEF))
                val spd = Chain.staged(foe.stats.getValue(StatId.SPD), foe.boost(StatId.SPD))
                boost(side, mapOf((if (def >= spd) StatId.SPA else StatId.ATK) to 1), side)
            }
            "intrepidsword" -> if (!mon.abilityUsed) { mon.abilityUsed = true; boost(side, mapOf(StatId.ATK to 1), side) }
            "dauntlessshield" -> if (!mon.abilityUsed) { mon.abilityUsed = true; boost(side, mapOf(StatId.DEF to 1), side) }
            "slowstart" -> mon.volatiles = mon.volatiles + ("slowstart" to 5)
            "imposter" -> if (transform(side) && mon.ability != "imposter") start(side)
            "screencleaner" -> for (s in state.sides) dropConditions(s, SCREENS)
            "shieldsdown" -> shieldsDown(mon)
            "terashift" -> if (mon.species == "terapagos") {
                mon.baseSpecies = "terapagosterastal"
                val gain = 2 * (Mechanics.species("terapagosterastal").stages("stats").getValue("hp") - Mechanics.species("terapagos").stages("stats").getValue("hp")) * mon.sheet.level / 100
                mon.maxHp += gain
                mon.hp += gain
                mon.baseAbility = "terashell"
                mon.ability = "terashell"
                reshape(mon)
            }
            "windrider" -> if ("tailwind" in state.sides[side].conditions) boost(side, mapOf(StatId.ATK to 1), side)
        }
    }

    fun shieldsDown(mon: SimMon) {
        if (!mon.species.startsWith("minior") || mon.transformed) return
        val whole = mon.hp > mon.maxHp / 2
        if (whole != (mon.species == "miniormeteor")) reshape(mon, if (whole) "miniormeteor" else "minior")
    }

    /**
     * Changes form, with the new types and stats.
     * shortcut: EVs and IVs are worked back from the old stat, so a stat can be off by one.
     * Exact would need the spread itself, which nobody knows for an opponent anyway.
     */
    fun reshape(mon: SimMon, form: String = mon.baseSpecies) {
        if (mon.species == form) return
        // Minior's colours have no entry of their own.
        val old = Mechanics.species(if (mon.species.startsWith("minior") && mon.species != "miniormeteor") "minior" else mon.species).stages("stats")
        val new = Mechanics.species(form)
        mon.species = form
        if (!new.has("stats")) return
        mon.types = new["types"]!!.split(',')
        val base = new.stages("stats")
        val level = mon.sheet.level
        mon.stats = mon.stats.mapValues { (stat, value) ->
            val was = old[stat] ?: return@mapValues value
            fun plain(b: Int, extra: Int) = (2 * b + extra) * level / 100 + 5
            // Same EVs and IVs in the new form; what is left over is the nature.
            val extra = (94 downTo 0).firstOrNull { plain(was, it) <= value } ?: 0
            plain(base.getValue(stat), extra) * value / plain(was, extra).coerceAtLeast(1)
        }
    }

    fun transform(side: Int): Boolean {
        val mon = mon(side)
        val foe = mon(1 - side)
        if (foe.hp <= 0 || foe.transformed || mon.transformed || foe.has("substitute")) return false
        mon.species = foe.species
        mon.types = foe.types
        mon.stats = foe.stats
        mon.boosts = foe.boosts
        mon.ability = foe.ability
        mon.moves = foe.moves
        mon.pp = IntArray(foe.moves.size) { maxPp(foe.moves[it]).coerceAtMost(5) }
        mon.transformed = true
        return true
    }

    fun dropConditions(side: SimSide, ids: Set<String>): Boolean {
        val gone = ids intersect side.conditions.keys
        if (gone.isEmpty()) return false
        side.conditions = side.conditions - gone
        side.timers = side.timers - gone
        return true
    }

    fun afterFaint(side: Int) {
        for (other in 0..1) if (other != side && mon(other).hp > 0 && ability(mon(other)) == "soulheart") boost(other, mapOf(StatId.SPA to 1), other)
    }

    // ---- Being aimed at ---------------------------------------------------------------

    /** Protean and Libero, once each time it comes in. */
    fun shiftType(user: SimMon, type: String, bounced: Boolean) {
        val ability = ability(user)
        if ((ability != "protean" && ability != "libero") || bounced || user.has("typechanged") || type == "none" || user.types == listOf(type)) return
        user.types = listOf(type)
        user.volatiles = user.volatiles + ("typechanged" to 1)
    }

    fun neverMisses(side: Int) = ability(mon(side)) == "noguard" || ability(mon(1 - side)) == "noguard"

    fun makesContact(user: SimMon, move: MoveInfo): Boolean =
        ability(user) != "longreach" && item(user) != "protectivepads" && !(item(user) == "punchingglove" && "punch" in move.data.set("flags"))

    /** Protect and its variants, with what they do to whoever touches them. */
    fun protected(side: Int, move: MoveInfo, flags: Set<String>): Boolean {
        val target = mon(1 - side)
        val shield = SHIELDS.firstOrNull { target.has(it) } ?: return false
        if ("protect" !in flags) return false
        if (move.status && shield in ATTACKS_ONLY) return false
        val user = mon(side)
        val contact = "contact" in flags && makesContact(user, move)
        if (contact && ability(user) == "unseenfist") return false
        if (contact) when (shield) {
            "banefulbunker" -> setStatus(side, BattleMath.POISON, 1 - side, null)
            "burningbulwark" -> setStatus(side, BattleMath.BURN, 1 - side, null)
            "spikyshield" -> hurt(user, user.maxHp / 8)
            "kingsshield" -> boost(side, mapOf(StatId.ATK to -1), 1 - side)
            "silktrap" -> boost(side, mapOf(StatId.SPE to -1), 1 - side)
            "obstruct" -> boost(side, mapOf(StatId.DEF to -2), 1 - side)
        }
        if ((user.volatiles["lockedmove"] ?: 0) % 10 == 2) { user.volatiles = user.volatiles - "lockedmove"; user.lockedMove = "" }
        return true
    }

    /** Abilities that swallow a move whole, and what they gain from it. */
    fun absorbs(side: Int, move: MoveInfo, type: String, flags: Set<String>, preview: Damage.Result?): Boolean {
        val other = 1 - side
        val target = mon(other)
        val ability = targetAbility(mon(side), target, move)
        fun raise(stat: String, by: Int = 1): Boolean { boost(other, mapOf(stat to by), other); return true }
        return when (ability) {
            "voltabsorb" -> if (type == "electric") { heal(target, target.maxHp / 4); true } else false
            "lightningrod" -> type == "electric" && raise(StatId.SPA)
            "motordrive" -> type == "electric" && raise(StatId.SPE)
            "waterabsorb", "dryskin" -> if (type == "water") { heal(target, target.maxHp / 4); true } else false
            "stormdrain" -> type == "water" && raise(StatId.SPA)
            "eartheater" -> if (type == "ground") { heal(target, target.maxHp / 4); true } else false
            "flashfire" -> if (type == "fire") { target.volatiles = target.volatiles + ("flashfire" to 1); true } else false
            "wellbakedbody" -> type == "fire" && raise(StatId.DEF, 2)
            "sapsipper" -> type == "grass" && raise(StatId.ATK)
            "windrider" -> "wind" in flags && raise(StatId.ATK)
            "soundproof" -> "sound" in flags
            "bulletproof" -> "bullet" in flags
            "goodasgold" -> move.status
            else -> false
        }
    }

    /** The chance to hit in percent, or null when it cannot miss. */
    fun accuracy(side: Int, move: MoveInfo, flags: Set<String>): Int? {
        val user = mon(side)
        val target = mon(1 - side)
        val data = move.data
        if (neverMisses(side) || target.has("glaiverush") || (move.id == "toxic" && user.hasType("poison"))) return null
        if (target.has("minimize") && move.id in STOMPS) return null
        if (data.has("ohko")) return (if (data["ohko"] == "ice" && !user.hasType("ice")) 20 else 30) + user.sheet.level - target.sheet.level
        var accuracy = move.accuracy.toInt()
        val weather = weatherOn(target)
        when (move.id) {
            "thunder", "hurricane" -> if (weather in RAIN) return null else if (weather in SUN) accuracy = 50
            "bleakwindstorm", "sandsearstorm", "wildboltstorm" -> if (weather in RAIN) return null
            "blizzard" -> if (weather() in SNOW) return null
        }
        if (accuracy <= 0) return null
        val foeAbility = targetAbility(user, target, move)
        val chain = Chain()
        if (foeAbility == "wonderskin" && move.status) accuracy = accuracy.coerceAtMost(50)
        when (ability(user)) {
            "compoundeyes" -> chain.times(5325)
            "victorystar" -> chain.times(4506)
            "hustle" -> if (move.physical) chain.times(3277)
        }
        if (foeAbility == "sandveil" && weather() == "sandstorm" || foeAbility == "snowcloak" && weather() in SNOW) chain.times(3277)
        if (foeAbility == "tangledfeet" && target.has("confusion")) chain.half()
        when (item(user)) {
            "widelens" -> chain.times(4505)
            "zoomlens" -> if (sim.willMove(1 - side) == null) chain.times(4915)
        }
        if (item(target) == "brightpowder" || item(target) == "laxincense") chain.times(3686)
        if ("gravity" in state.field.rooms) chain.times(6840)
        accuracy = chain.apply(accuracy)
        var stage = if (foeAbility == "unaware") 0 else user.boost("accuracy")
        if (ability(user) != "unaware" && ability(user) !in SHARP_EYED && !data.has("ignoreDef")) stage = (stage - target.boost("evasion")).coerceIn(-6, 6)
        return if (stage >= 0) accuracy * (3 + stage) / 3 else accuracy * 3 / (3 - stage)
    }

    // ---- Being hit ----------------------------------------------------------------------

    /** Takes HP off the target after everything that can soften a blow. Returns what it lost. */
    fun damageFromMove(side: Int, move: MoveInfo, amount: Int, result: Damage.Result, firstHit: Boolean): Int {
        val user = mon(side)
        val target = mon(1 - side)
        val ability = targetAbility(user, target, move)
        if (ability == "disguise" && (target.species == "mimikyu" || target.species == "mimikyutotem")) {
            target.baseSpecies = if (target.species == "mimikyu") "mimikyubusted" else "mimikyubustedtotem"
            target.species = target.baseSpecies
            target.volatiles = target.volatiles + ("disguisebroke" to 1)
            return 0
        }
        if (ability == "iceface" && result.physical && target.species == "eiscue") {
            target.baseSpecies = "eiscuenoice"
            reshape(target)
            return 0
        }
        val weakens = Mechanics.item(item(target))["weakens"]
        if (weakens != null && weakens == result.type && (result.typeMod > 0 || result.type == "normal") && ability(user) !in NERVE) eat(1 - side, target.item)
        var dealt = amount
        if (dealt >= target.hp) {
            val full = target.hp == target.maxHp
            when {
                target.has("endure") -> dealt = target.hp - 1
                move.id == "falseswipe" || move.id == "holdback" -> dealt = target.hp - 1
                full && ability == "sturdy" -> dealt = target.hp - 1
                full && item(target) == "focussash" -> { dealt = target.hp - 1; useItem(target) }
                else -> dealt = target.hp
            }
        }
        target.hp -= dealt
        return dealt
    }

    /** Whatever the target's ability and item, or the user's, do when a hit lands. */
    fun damagingHit(side: Int, move: MoveInfo, type: String, result: Damage.Result, dealt: Int, contact: Boolean) {
        val other = 1 - side
        val user = mon(side)
        val target = mon(other)
        fun self(stat: String, by: Int = 1) = boost(other, mapOf(stat to by), other)
        if (target.status == BattleMath.FROZEN && type == "fire") cure(target)
        if (contact && target.has("beakblast")) setStatus(side, BattleMath.BURN, other, null)
        when (ability(target)) {
            "roughskin", "ironbarbs" -> if (contact) hurt(user, user.maxHp / 8)
            "static" -> if (contact && dice.chance(3, 10)) setStatus(side, BattleMath.PARALYSIS, other, null)
            "flamebody" -> if (contact && dice.chance(3, 10)) setStatus(side, BattleMath.BURN, other, null)
            "poisonpoint" -> if (contact && dice.chance(3, 10)) setStatus(side, BattleMath.POISON, other, null)
            "effectspore" -> if (contact && user.status == null && !user.hasType("grass") && ability(user) != "overcoat" && item(user) != "safetygoggles") {
                val r = dice.next(100)
                if (r < 11) setStatus(side, BattleMath.SLEEP, other, null)
                else if (r < 21) setStatus(side, BattleMath.PARALYSIS, other, null)
                else if (r < 30) setStatus(side, BattleMath.POISON, other, null)
            }
            "gooey", "tanglinghair" -> if (contact) boost(side, mapOf(StatId.SPE to -1), other)
            "cottondown" -> boost(side, mapOf(StatId.SPE to -1), other)
            "aftermath" -> if (contact && target.hp <= 0 && ability(user) != "damp") hurt(user, user.maxHp / 4)
            "gulpmissile" -> if (target.species != "cramorant" && target.species.startsWith("cramorant") && user.hp > 0) {
                hurt(user, user.maxHp / 4)
                if (target.species == "cramorantgulping") boost(side, mapOf(StatId.DEF to -1), other) else setStatus(side, BattleMath.PARALYSIS, other, null)
                target.species = "cramorant"
            }
            "innardsout" -> if (target.hp <= 0) hurt(user, dealt)
            "cursedbody" -> if (!user.has("disable") && move.id != "struggle" && dice.chance(3, 10)) disable(side, 4)
            "weakarmor" -> if (result.physical) boost(other, mapOf(StatId.DEF to -1, StatId.SPE to 2), other)
            "stamina" -> self(StatId.DEF)
            "watercompaction" -> if (type == "water") self(StatId.DEF, 2)
            "steamengine" -> if (type == "water" || type == "fire") self(StatId.SPE, 6)
            "justified" -> if (type == "dark") self(StatId.ATK)
            "rattled" -> if (type == "dark" || type == "bug" || type == "ghost") self(StatId.SPE)
            "thermalexchange" -> if (type == "fire") self(StatId.ATK)
            "angerpoint" -> if (result.crit) self(StatId.ATK, 12)
            "electromorphosis" -> if (target.hp > 0) target.volatiles = target.volatiles + ("charge" to 1)
            "windpower" -> if ("wind" in move.data.set("flags")) target.volatiles = target.volatiles + ("charge" to 1)
            "sandspit" -> bringWeather(target, "sandstorm")
            "seedsower" -> bringTerrain(target, "grassyterrain")
            "toxicdebris" -> if (result.physical) addLayer(side, "toxicspikes", 2)
            "mummy", "lingeringaroma" -> if (contact && !Mechanics.ability(user.ability).has("permanent")) user.ability = target.ability
        }
        if (target.hp > 0 && item(target) != "covertcloak" && targetAbility(user, target, move) != "shielddust") when (ability(user)) {
            "poisontouch" -> if (contact && dice.chance(3, 10)) setStatus(other, BattleMath.POISON, side, null)
            "toxicchain" -> if (dice.chance(3, 10)) setStatus(other, BattleMath.TOXIC, side, null)
        }
        when (item(target)) {
            "rockyhelmet" -> if (contact) hurt(user, user.maxHp / 6)
            "airballoon" -> useItem(target)
            "weaknesspolicy" -> if (target.hp > 0 && result.typeMod > 0 && move.data["fixed"] == null) { useItem(target); boost(other, mapOf(StatId.ATK to 2, StatId.SPA to 2), other) }
        }
    }

    fun disable(side: Int, turns: Int): Boolean {
        val mon = mon(side)
        if (mon.hp <= 0 || mon.has("disable") || mon.lastMove.isEmpty() || mon.lastMove == "struggle") return false
        val slot = mon.moves.indexOfFirst { it.id == mon.lastMove }
        if (slot < 0 || mon.pp[slot] <= 0) return false
        if (ability(mon) == "aromaveil") return false
        mon.disabledMove = mon.lastMove
        mon.volatiles = mon.volatiles + ("disable" to turns)
        return true
    }

    /** Adds a hazard. Returns false when it is already at its most. */
    fun addLayer(side: Int, id: String, most: Int): Boolean {
        val s = state.sides[side]
        val now = s.conditions[id] ?: 0
        if (now >= most) return false
        s.conditions = s.conditions + (id to now + 1)
        return true
    }

    fun canDrag(side: Int, move: MoveInfo): Boolean {
        val mon = mon(side)
        return state.sides[side].canSwitch() && !mon.has("ingrain") && targetAbility(mon(1 - side), mon, move).let { it != "suctioncups" && it != "guarddog" }
    }

    // ---- After hitting --------------------------------------------------------------------

    fun drain(side: Int, move: MoveInfo, dealt: Int, fromSubstitute: Boolean = false) {
        if (dealt <= 0) return
        val share = dealt * move.data.fraction("drain")
        sip(mon(side), mon(1 - side), if (fromSubstitute) Math.ceil(share).toInt() else Math.round(share).toInt())
    }

    /** Hitting a substitute still drains and hurts the attacker. */
    fun drainAndRecoil(side: Int, move: MoveInfo, dealt: Int) { if (move.data.has("drain")) drain(side, move, dealt, fromSubstitute = true) }

    fun halfHpCost(user: SimMon, move: MoveInfo) {
        if (move.id == "chloroblast" && ability(user) == "rockhead") return
        hurt(user, Math.round(user.maxHp / 2.0).toInt())
    }

    fun recoil(side: Int, move: MoveInfo, dealt: Int) {
        if (!move.data.has("recoil")) return
        val user = mon(side)
        if (ability(user) != "rockhead") hurt(user, Math.round(dealt * move.data.fraction("recoil")).toInt())
    }

    fun knockedOut(side: Int) {
        val user = mon(side)
        if (user.hp <= 0) return
        when (ability(user)) {
            "moxie", "chillingneigh", "asoneglastrier" -> boost(side, mapOf(StatId.ATK to 1), side)
            "grimneigh", "asonespectrier" -> boost(side, mapOf(StatId.SPA to 1), side)
            "beastboost" -> boost(side, mapOf(listOf(StatId.ATK, StatId.DEF, StatId.SPA, StatId.SPD, StatId.SPE).maxBy { user.stats.getValue(it) } to 1), side)
            "battlebond" -> if (user.species == "greninjabond" && !user.abilityUsed) {
                user.abilityUsed = true
                boost(side, mapOf(StatId.ATK to 1, StatId.SPA to 1, StatId.SPE to 1), side)
            }
        }
    }

    /** The target's side of what follows a whole move. */
    fun afterMoveTarget(side: Int, move: MoveInfo, type: String, total: Int, hpAfter: Int) {
        val other = 1 - side
        val target = mon(other)
        val user = mon(side)
        if (target.hp <= 0) return
        val crossedHalf = hpAfter <= target.maxHp / 2 && hpAfter + total > target.maxHp / 2
        when (ability(target)) {
            "berserk" -> if (crossedHalf) boost(other, mapOf(StatId.SPA to 1), other)
            "angershell" -> if (crossedHalf) boost(other, mapOf(StatId.ATK to 1, StatId.SPA to 1, StatId.SPE to 1, StatId.DEF to -1, StatId.SPD to -1), other)
            "colorchange" -> if (type != "none") target.types = listOf(type)
            "pickpocket" -> if ("contact" in move.data.set("flags") && target.item.isEmpty() && canTake(user)) {
                val stolen = user.item
                loseItem(user)
                gainItem(target, stolen)
            }
            "wimpout", "emergencyexit" -> if (crossedHalf) sim.leaving[other] = "emergencyexit"
        }
        if (item(target) == "ejectbutton" && state.sides[other].canSwitch()) { useItem(target); sim.leaving[other] = "ejectbutton" }
        if (item(target) == "redcard" && user.hp > 0 && canDrag(side, move)) { useItem(target); sim.dragged[side] = true }
    }

    fun canTake(mon: SimMon): Boolean =
        mon.item.isNotEmpty() && !Mechanics.item(mon.item).has("fixed") && ability(mon) != "stickyhold" && Damage.removable(mon.fighter(state.sides[sideOf(mon)]))

    fun afterMoveUser(side: Int, move: MoveInfo, total: Int, target: SimMon) {
        val user = mon(side)
        if (user.hp <= 0) return
        when (item(user)) {
            "lifeorb" -> hurt(user, user.maxHp / 10)
            "shellbell" -> if (total > 0) heal(user, total / 8)
            "throatspray" -> if ("sound" in move.data.set("flags")) { useItem(user); boost(side, mapOf(StatId.SPA to 1), side) }
        }
        if (ability(user) == "magician" && target.hp > 0 && user.item.isEmpty() && target.item.isNotEmpty() && canTake(target)) {
            val stolen = target.item
            loseItem(target)
            gainItem(user, stolen)
        }
    }

    companion object {
        private const val GAS = "neutralizinggas"
        private val CALM = setOf("cloudnine", "airlock")
        private val STRONG = setOf("desolateland", "primordialsea", "deltastream")
        private val CLEAR = setOf("clearbody", "whitesmoke", "fullmetalbody")
        private val FEARLESS = setOf("innerfocus", "owntempo", "oblivious", "scrappy")
        private val SHARP_EYED = setOf("keeneye", "mindseye", "illuminate")
        private val BURN_PROOF = setOf("waterveil", "waterbubble", "thermalexchange")
        private val SLEEPLESS = setOf("insomnia", "vitalspirit", "sweetveil")
        private val NERVE = setOf("unnerve", "asoneglastrier", "asonespectrier")
        private val FILLING = setOf("sitrusberry", "oranberry", "figyberry", "wikiberry", "magoberry", "aguavberry", "iapapaberry")
        private val SPIKES = intArrayOf(0, 3, 4, 6)
        private val SHIELDS = listOf("protect", "banefulbunker", "burningbulwark", "kingsshield", "obstruct", "silktrap", "spikyshield")
        private val ATTACKS_ONLY = setOf("kingsshield", "obstruct", "silktrap", "burningbulwark")
        val SCREENS = setOf("reflect", "lightscreen", "auroraveil")
        val HAZARDS = setOf("spikes", "toxicspikes", "stealthrock", "stickyweb")
        private val STOMPS = setOf("stomp", "steamroller", "bodyslam", "flyingpress", "dragonrush", "heatcrash", "heavyslam")
        private val UNTRACEABLE = setOf(
            "", "asoneglastrier", "asonespectrier", "battlebond", "comatose", "commander", "disguise", "flowergift", "forecast", "gulpmissile", "hadronengine", "hungerswitch",
            "iceface", "illusion", "imposter", "multitype", "neutralizinggas", "orichalcumpulse", "powerconstruct", "powerofalchemy", "protosynthesis", "quarkdrive",
            "receiver", "rkssystem", "schooling", "shieldsdown", "stancechange", "terashift", "trace", "zenmode", "zerotohero", "poisonpuppeteer"
        )
    }
}
