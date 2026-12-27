package com.xanzure.stevesrotom.brain

import com.xanzure.stevesrotom.brain.Matchup.Companion.RAIN
import com.xanzure.stevesrotom.brain.Matchup.Companion.SUN

/** What single moves do in a simulated battle, beyond the damage in [Damage]. Most of it is read from the data. */
internal class MoveRules(private val sim: Simulator) {
    private val state = sim.state
    private val dice = sim.dice
    private val fx get() = sim.fx
    private fun mon(side: Int) = state.sides[side].active

    /** A chance of something extra happening to the target or the user. */
    private class Extra(val chance: Int, val kind: String, val stages: Map<String, Int>)

    // ---- Attacks ----------------------------------------------------------------

    /** Power that depends on what has happened this turn or this battle. */
    fun adjust(side: Int, move: MoveInfo): MoveInfo {
        val user = mon(side)
        val target = mon(1 - side)
        val times = when (move.id) {
            "stompingtantrum", "temperflare" -> if (user.lastMoveFailed) 2 else 1
            "avalanche", "revenge" -> if (user.hurtThisTurn) 2 else 1
            "assurance" -> if (target.hurtThisTurn) 2 else 1
            "lashout" -> if (user.loweredThisTurn) 2 else 1
            "ficklebeam" -> if (dice.chance(3, 10)) 2 else 1
            "ragefist" -> (1 + user.timesAttacked).coerceAtMost(7)
            else -> 1
        }
        return if (times == 1) move else move.copy(power = move.power * times)
    }

    /** Beat Up hits once for every healthy team member, as hard as that one's species is strong. */
    fun beatUp(side: Int): List<Double> {
        val us = state.sides[side]
        return us.mons.filter { it === us.active || (!it.fainted && it.status == null) }
            .map { 5.0 + (Mechanics.species(it.species).stages("stats")[StatId.ATK] ?: 80) / 10 }
    }

    /** Moves that take a turn to prepare. Returns whether it goes off now. */
    fun charge(side: Int, move: MoveInfo): Boolean {
        val user = mon(side)
        if (user.has("charging")) {
            user.volatiles = user.volatiles - "charging" - "semiinvulnerable"
            user.lockedMove = ""
            return true
        }
        when (move.id) {
            "meteorbeam", "electroshot" -> fx.boost(side, mapOf(StatId.SPA to 1), side)
            "skullbash" -> fx.boost(side, mapOf(StatId.DEF to 1), side)
        }
        if (move.id in SOLAR && fx.weatherOn(user) in SUN || move.id == "electroshot" && fx.weatherOn(user) in RAIN) return true
        if (fx.item(user) == "powerherb") { fx.useItem(user); return true }
        user.volatiles = user.volatiles + ("charging" to 1)
        if (move.id in AWAY) user.volatiles = user.volatiles + ("semiinvulnerable" to 1)
        user.lockedMove = move.id
        return false
    }

    fun beforeHit(side: Int, move: MoveInfo) {
        val foe = state.sides[1 - side]
        if (move.id == "brickbreak" || move.id == "psychicfangs" || move.id == "ragingbull") fx.dropConditions(foe, SimEffects.SCREENS)
        if (move.id == "spectralthief") {
            val up = foe.active.boosts.filterValues { it > 0 }
            if (up.isNotEmpty()) { foe.active.boosts = foe.active.boosts - up.keys; fx.boost(side, up, side) }
        }
    }

    fun selfEffects(side: Int, move: MoveInfo) {
        val user = mon(side)
        val data = move.data
        if (data.has("selfBoosts") && move.id !in BOOST_LAST) fx.boost(side, data.stages("selfBoosts"), side)
        if (data.has("recharges")) user.volatiles = user.volatiles + ("mustrecharge" to 2)
        when (move.id) {
            in RAMPAGES -> if (!sim.copying) {
                val now = user.volatiles["lockedmove"]
                if (now == null) { user.volatiles = user.volatiles + ("lockedmove" to (2 + dice.next(2)) * 10 + 2); user.lockedMove = move.id }
                else if (now / 10 >= 2) user.volatiles = user.volatiles + ("lockedmove" to now / 10 * 10 + 2)
            }
            "glaiverush" -> user.volatiles = user.volatiles + ("glaiverush" to 1)
            "diamondstorm" -> if (dice.next(100) < 50) fx.boost(side, mapOf(StatId.DEF to 2), side)
            "burnup" -> user.types = user.types.map { if (it == "fire") "" else it }
            "doubleshock" -> user.types = user.types.map { if (it == "electric") "" else it }
        }
    }

    /** Damage for a move that answers a hit: 0 when there was none. */
    fun answer(user: SimMon, move: MoveInfo): Int = when (move.id) {
        "counter" -> user.physicalHit * 2
        "mirrorcoat" -> user.specialHit * 2
        else -> maxOf(user.physicalHit, user.specialHit) * 3 / 2
    }

    /** Side effects by chance. A substitute keeps out all but what the user does to itself. */
    fun secondaries(side: Int, move: MoveInfo, onlySelf: Boolean) {
        val extras = extras(move)
        if (extras.isEmpty()) return
        val user = mon(side)
        val other = 1 - side
        val target = mon(other)
        if (fx.ability(user) == "sheerforce") return
        val guarded = fx.targetAbility(user, target, move) == "shielddust" || fx.item(target) == "covertcloak"
        val luck = if (fx.ability(user) == "serenegrace") 2 else 1
        for (extra in extras) {
            val selfish = extra.kind == "self"
            if ((guarded || onlySelf) && !selfish) continue
            if (dice.next(100) >= extra.chance * luck) continue
            if (selfish) { fx.boost(side, extra.stages, side); continue }
            if (target.hp <= 0) continue
            when (extra.kind) {
                "boost" -> fx.boost(other, extra.stages, side, move = move)
                "flinch" -> flinch(side, other, move)
                "confusion" -> fx.confuse(other, side, move)
                "brn", "par", "psn", "tox", "slp", "frz" -> fx.setStatus(other, extra.kind, side, move)
                "healblock" -> if (!target.has("healblock") && fx.targetAbility(user, target, move) != "aromaveil") target.volatiles = target.volatiles + ("healblock" to 2)
                "saltcure" -> target.volatiles = target.volatiles + ("saltcure" to 1)
                "syrupbomb" -> if (!target.has("syrupbomb")) target.volatiles = target.volatiles + ("syrupbomb" to 4)
                "other" -> special(side, move)
            }
        }
    }

    private fun flinch(side: Int, other: Int, move: MoveInfo) {
        if (fx.targetAbility(mon(side), mon(other), move) != "innerfocus") mon(other).volatiles = mon(other).volatiles + ("flinch" to 1)
    }

    private fun special(side: Int, move: MoveInfo) {
        val other = 1 - side
        val target = mon(other)
        when (move.id) {
            "triattack" -> fx.setStatus(other, arrayOf("brn", "par", "frz")[dice.next(3)], side, move)
            "direclaw" -> fx.setStatus(other, arrayOf("psn", "par", "slp")[dice.next(3)], side, move)
            "throatchop" -> if (!target.has("throatchop")) target.volatiles = target.volatiles + ("throatchop" to 2)
            "alluringvoice" -> if (target.raisedThisTurn) fx.confuse(other, side, move)
            "burningjealousy" -> if (target.raisedThisTurn) fx.setStatus(other, BattleMath.BURN, side, move)
            "anchorshot", "spiritshackle" -> if (!target.hasType("ghost")) target.volatiles = target.volatiles + ("trapped" to 1)
        }
    }

    private fun extras(move: MoveInfo): List<Extra> = EXTRAS.getOrPut(move.id) {
        move.data["sec"]?.split(',')?.map { text ->
            val what = text.substringAfter(':')
            val parts = what.split('/')
            Extra(text.substringBefore(':').toInt(), parts[0], parts.drop(1).chunked(2).associate { it[0] to it[1].toInt() })
        } ?: emptyList()
    }

    /** What an attack does to the target or the field right after a hit. */
    fun afterHit(side: Int, move: MoveInfo, hitSubstitute: Boolean) {
        val user = mon(side)
        val target = mon(1 - side)
        val sheer = fx.ability(user) == "sheerforce" && move.data.has("sheerForce")
        when (move.id) {
            "knockoff" -> if (!hitSubstitute && user.hp > 0 && fx.canTake(target)) fx.loseItem(target)
            "rapidspin", "mortalspin" -> if (!sheer && user.hp > 0) {
                user.volatiles = user.volatiles - "leechseed" - "partiallytrapped"
                fx.dropConditions(state.sides[side], SimEffects.HAZARDS)
            }
            "stoneaxe" -> if (!sheer && user.hp > 0) fx.addLayer(1 - side, "stealthrock", 1)
            "ceaselessedge" -> if (!sheer && user.hp > 0) fx.addLayer(1 - side, "spikes", 3)
            "icespinner", "steelroller" -> fx.setTerrain("", 0)
            "clearsmog" -> if (!hitSubstitute) target.boosts = emptyMap()
            "thief", "covet" -> if (!hitSubstitute && user.item.isEmpty() && fx.canTake(target)) { val got = target.item; fx.loseItem(target); fx.gainItem(user, got) }
            "bugbite", "pluck" -> if (!hitSubstitute && user.hp > 0 && Mechanics.item(target.item).has("berry") && fx.canTake(target)) {
                val berry = target.item
                fx.loseItem(target)
                fx.eat(side, berry, again = true)
            }
            "smackdown", "thousandarrows" -> if (!hitSubstitute && target.hp > 0) target.volatiles = target.volatiles + ("smackdown" to 1)
            "wakeupslap" -> if (target.status == BattleMath.SLEEP) fx.cure(target)
            "smellingsalts" -> if (target.status == BattleMath.PARALYSIS) fx.cure(target)
            "scald", "scorchingsands", "steameruption", "sparklingaria", "hydrosteam" -> {}
            "coreenforcer" -> {}
        }
        if (move.id in BINDING && !hitSubstitute && target.hp > 0 && !target.has("partiallytrapped")) {
            target.volatiles = target.volatiles + ("partiallytrapped" to if (fx.item(user) == "gripclaw") 8 else 5 + dice.next(2))
        }
    }

    fun afterMove(side: Int, move: MoveInfo) {
        val target = mon(1 - side)
        if (move.id in BOOST_LAST) fx.boost(side, move.data.stages("selfBoosts"), side)
        if ("defrost" in move.data.set("flags") && target.status == BattleMath.FROZEN && move.type != "fire" && target.hp > 0) fx.cure(target)
        if (move.id == "sparklingaria" && target.status == BattleMath.BURN) fx.cure(target)
        if (target.hp <= 0) {
            if (target.has("destinybond") && mon(side).hp > 0) mon(side).hp = 0
            fx.knockedOut(side)
            if (move.id == "fellstinger") fx.boost(side, mapOf(StatId.ATK to 3), side)
        }
    }

    /** Rampages end after the last move, hit or miss. */
    fun finish(side: Int) {
        val user = mon(side)
        val locked = user.volatiles["lockedmove"] ?: return
        if (locked % 10 != 1) return
        user.volatiles = user.volatiles - "lockedmove"
        user.lockedMove = ""
        if (locked / 10 <= 1) fx.confuse(side, side)
    }

    // ---- Status moves -------------------------------------------------------------

    /** Conditions checked before anything else about a status move. */
    fun tryStatus(side: Int, move: MoveInfo): Boolean {
        val user = mon(side)
        if (move.data.has("stalls")) {
            if (sim.willMove(1 - side) == null) return false
            val counter = (user.volatiles["stall"] ?: 0) / 10
            if (counter > 1 && !dice.chance(1, counter)) { user.volatiles = user.volatiles - "stall"; return false }
            return true
        }
        return when (move.id) {
            "rest" -> user.status != BattleMath.SLEEP && user.hp < user.maxHp && fx.ability(user) !in NO_REST
            "sleeptalk" -> user.status == BattleMath.SLEEP || user.ability == "comatose"
            "noretreat" -> !user.has("noretreat")
            "auroraveil" -> fx.weather() in Matchup.SNOW
            "destinybond" -> if (user.has("destinybond")) { user.volatiles = user.volatiles - "destinybond"; false } else true
            else -> true
        }
    }

    /** Whether a status move gets through to the target: immunities, terrain, substitutes. */
    fun statusReaches(side: Int, move: MoveInfo, flags: Set<String>): Boolean {
        val user = mon(side)
        val target = mon(1 - side)
        val priority = Damage.priority(move, user.fighter(state.sides[side]), state.field)
        if (priority > 0) {
            if (state.field.terrain == "psychicterrain" && fx.grounded(target)) return false
            if (fx.targetAbility(user, target, move) in PRIORITY_BLOCKERS) return false
        }
        if ("powder" in flags && (target.hasType("grass") || fx.ability(target) == "overcoat" || fx.item(target) == "safetygoggles")) return false
        // Only Thunder Wave among status moves respects type immunity.
        if (move.id == "thunderwave" && TypeChart.against("electric", target.types) == 0.0) return false
        if (move.id == "leechseed" && target.hasType("grass")) return false
        if (fx.ability(user) == "prankster" && target.hasType("dark")) return false
        if (target.has("substitute") && "bypasssub" !in flags && fx.ability(user) != "infiltrator" && move.id !in PAST_SUBSTITUTE) return false
        return true
    }

    /** Carries out a status move. Returns whether it did anything. */
    fun status(side: Int, move: MoveInfo, bounced: Boolean): Boolean {
        val other = 1 - side
        val user = mon(side)
        val target = mon(other)
        val us = state.sides[side]
        val them = state.sides[other]
        val data = move.data
        var worked = false
        fun did(result: Boolean) { if (result) worked = true }

        when (move.id) {
            "rest" -> {
                if (!fx.canHaveStatus(side, BattleMath.SLEEP, side, null)) return false
                user.status = BattleMath.SLEEP
                user.statusCount = 3
                user.hp = user.maxHp
                return true
            }
            "sleeptalk" -> {
                val open = user.moves.filter { m -> m.data.set("flags").let { "nosleeptalk" !in it && "charge" !in it } }
                if (open.isEmpty()) return false
                val called = open[dice.next(open.size)]
                sim.payForCalled(side, "sleeptalk", called)
                sim.useMove(side, called)
                return true
            }
            "substitute" -> {
                if (user.has("substitute") || user.hp <= user.maxHp / 4 || user.maxHp == 1) return false
                user.hp -= user.maxHp / 4
                user.volatiles = user.volatiles - "partiallytrapped" + ("substitute" to user.maxHp / 4)
                return true
            }
            "shedtail" -> {
                if (!us.canSwitch() || user.has("substitute") || user.hp <= (user.maxHp + 1) / 2) return false
                user.hp -= (user.maxHp + 1) / 2
                user.volatiles = user.volatiles + ("substitute" to user.maxHp / 4)
                return true
            }
            "bellydrum" -> {
                if (user.hp <= user.maxHp / 2 || user.boost(StatId.ATK) >= 6 || user.maxHp == 1) return false
                user.hp -= user.maxHp / 2
                return fx.boost(side, mapOf(StatId.ATK to 12), side)
            }
            "clangoroussoul", "filletaway" -> {
                val cost = if (move.id == "filletaway") user.maxHp / 2 else user.maxHp * 33 / 100
                if (user.hp <= cost || user.maxHp == 1) return false
                val stages = if (move.id == "filletaway") mapOf(StatId.ATK to 2, StatId.SPA to 2, StatId.SPE to 2)
                else listOf(StatId.ATK, StatId.DEF, StatId.SPA, StatId.SPD, StatId.SPE).associateWith { 1 }
                if (!fx.boost(side, stages, side)) return false
                user.hp -= cost
                return true
            }
            "curse" -> {
                if (!user.hasType("ghost")) return fx.boost(side, mapOf(StatId.SPE to -1, StatId.ATK to 1, StatId.DEF to 1), side)
                if (target.has("curse")) return false
                target.volatiles = target.volatiles + ("curse" to 1)
                user.hp = (user.hp - user.maxHp / 2).coerceAtLeast(0)
                return true
            }
            "haze" -> { user.boosts = emptyMap(); target.boosts = emptyMap(); return true }
            "defog" -> {
                if (!target.has("substitute")) did(fx.boost(other, mapOf("evasion" to -1), side, move = move))
                did(fx.dropConditions(them, SimEffects.SCREENS + SimEffects.HAZARDS + setOf("safeguard", "mist")))
                did(fx.dropConditions(us, SimEffects.HAZARDS))
                if (state.field.terrain.isNotEmpty()) did(fx.setTerrain("", 0))
                return worked
            }
            "tidyup" -> {
                for (mon in listOf(user, target)) if (mon.has("substitute")) { mon.volatiles = mon.volatiles - "substitute"; worked = true }
                for (s in state.sides) did(fx.dropConditions(s, SimEffects.HAZARDS))
                did(fx.boost(side, mapOf(StatId.ATK to 1, StatId.SPE to 1), side))
                return worked
            }
            "courtchange" -> {
                val ours = us.conditions; val ourTimers = us.timers
                us.conditions = them.conditions; us.timers = them.timers
                them.conditions = ours; them.timers = ourTimers
                return true
            }
            "trick", "switcheroo" -> {
                if (user.item.isEmpty() && target.item.isEmpty()) return false
                if ((user.item.isNotEmpty() && !fx.canTake(user)) || (target.item.isNotEmpty() && !fx.canTake(target)) || fx.ability(target) == "stickyhold") return false
                val mine = user.item; val theirs = target.item
                fx.loseItem(user); fx.loseItem(target)
                fx.gainItem(user, theirs); fx.gainItem(target, mine)
                return true
            }
            "painsplit" -> {
                val average = ((target.hp + user.hp) / 2).coerceAtLeast(1)
                target.hp = average.coerceAtMost(target.maxHp)
                user.hp = average.coerceAtMost(user.maxHp)
                return true
            }
            "strengthsap" -> {
                if (target.boost(StatId.ATK) == -6) return false
                val amount = Chain.staged(target.stats.getValue(StatId.ATK), target.boost(StatId.ATK))
                did(fx.boost(other, mapOf(StatId.ATK to -1), side, move = move))
                val before = user.hp
                fx.sip(user, target, amount)
                return worked || user.hp != before
            }
            "wish" -> {
                if (us.wishTurns > 0) return false
                us.wishTurns = 2
                us.wishHp = user.maxHp / 2
                return true
            }
            "healingwish", "lunardance" -> {
                if (!us.canSwitch()) return false
                us.healingWish = move.id
                user.hp = 0
                sim.lastToFaint = side
                return true
            }
            "memento" -> { fx.boost(other, mapOf(StatId.ATK to -2, StatId.SPA to -2), side, move = move); user.hp = 0; return true }
            "revivalblessing" -> {
                if (us.fainted == 0 || us.mons.none { it.fainted }) return false
                sim.leaving[side] = "revivalblessing"
                return true
            }
            "healbell", "aromatherapy" -> {
                for (mon in us.mons) if (mon.status != null && !mon.fainted) { fx.cure(mon); worked = true }
                return worked
            }
            "junglehealing", "lunarblessing" -> { did(fx.heal(user, Chain.fraction(user.maxHp, 0.25))); if (user.status != null) { fx.cure(user); worked = true }; return worked }
            "takeheart" -> { did(fx.boost(side, mapOf(StatId.SPA to 1, StatId.SPD to 1), side)); if (user.status != null) { fx.cure(user); worked = true }; return worked }
            "encore" -> {
                val slot = target.moves.indexOfFirst { it.id == target.lastMove }
                if (target.has("encore") || slot < 0 || target.pp[slot] <= 0 || "failencore" in target.moves[slot].data.set("flags") || veiled(side, move)) return false
                target.encoreMove = target.lastMove
                target.volatiles = target.volatiles + ("encore" to if (sim.willMove(other) == null) 4 else 3)
                return true
            }
            "taunt" -> {
                if (target.has("taunt") || fx.targetAbility(user, target, move) == "oblivious" || veiled(side, move)) return false
                target.volatiles = target.volatiles + ("taunt" to if (target.activeTurns > 0 && sim.willMove(other) == null) 4 else 3)
                return true
            }
            "disable" -> return fx.disable(other, if (sim.willMove(other) != null) 4 else 5)
            "leechseed" -> { if (target.has("leechseed")) return false; target.volatiles = target.volatiles + ("leechseed" to 1); return true }
            "yawn" -> {
                if (target.has("yawn") || target.status != null || !fx.canHaveStatus(other, BattleMath.SLEEP, side, move)) return false
                target.volatiles = target.volatiles + ("yawn" to 2)
                return true
            }
            "attract" -> return false
            "perishsong" -> {
                for (mon in listOf(user, target)) if (!mon.has("perishsong") && fx.ability(mon) != "soundproof") { mon.volatiles = mon.volatiles + ("perishsong" to 4); worked = true }
                return worked
            }
            "transform" -> return fx.transform(side)
            "roost" -> {
                if (!fx.heal(user, Math.round(user.maxHp / 2.0).toInt())) return false
                user.volatiles = user.volatiles + ("roost" to 1)
                user.typesBeforeRoost = user.types
                if (user.hasType("flying")) { user.types = (user.types - "flying").ifEmpty { listOf("normal") } }
                return true
            }
            "noretreat" -> {
                val ok = fx.boost(side, data.stages("boosts"), side)
                if (ok) user.volatiles = user.volatiles + ("noretreat" to 1)
                return ok
            }
            "teleport" -> return us.canSwitch()
            "chillyreception" -> { fx.bringWeather(user, "snow"); return true }
            "partingshot" -> return fx.boost(other, mapOf(StatId.ATK to -1, StatId.SPA to -1), side, move = move)
            "stockpile", "swallow" -> return false
        }

        if (data.has("heal") || move.id in HEALS) {
            val amount = Healing.restored(move, user.fighter(us), target.fighter(them), state.field)
            did(amount > 0 && fx.heal(user, amount))
            return worked
        }
        val self = data["target"] in Simulator.SELF_TARGETS
        val receiver = if (self) side else other
        if (data.has("boosts")) did(fx.boost(receiver, data.stages("boosts").let { b -> if (move.id == "growth" && fx.weatherOn(user) in Matchup.SUN) b.mapValues { it.value * 2 } else b }, side, move = if (self) null else move))
        data["status"]?.let { did(fx.setStatus(receiver, it, side, move)) }
        if (data.has("selfBoosts")) did(fx.boost(side, data.stages("selfBoosts"), side))
        data["weather"]?.let { did(fx.bringWeather(user, if (it == "snowscape") "snow" else it)) }
        data["terrain"]?.let { did(fx.bringTerrain(user, it)) }
        data["pseudo"]?.let { room ->
            if (room in state.field.rooms) { state.field = state.field.copy(rooms = state.field.rooms - room); state.roomTurns = state.roomTurns - room }
            else { state.field = state.field.copy(rooms = state.field.rooms + room); state.roomTurns = state.roomTurns + (room to 5) }
            worked = true
        }
        data["side"]?.let { id ->
            val onUs = data["target"] != "foeSide"
            val s = if (onUs) us else them
            when (id) {
                "spikes" -> did(fx.addLayer(other, id, 3))
                "toxicspikes" -> did(fx.addLayer(other, id, 2))
                "stealthrock", "stickyweb" -> did(fx.addLayer(other, id, 1))
                else -> if (id !in s.conditions) {
                    val turns = when (id) { "tailwind" -> 4; in SimEffects.SCREENS -> if (fx.item(user) == "lightclay") 8 else 5; else -> 5 }
                    s.conditions = s.conditions + (id to 1)
                    s.timers = s.timers + (id to turns)
                    if (id == "tailwind" && fx.ability(user) == "windrider") fx.boost(side, mapOf(StatId.ATK to 1), side)
                    worked = true
                }
            }
        }
        data["volatile"]?.let { id ->
            val mon = mon(receiver)
            if (id == "confusion") did(fx.confuse(receiver, side, move))
            else if (!mon.has(id)) {
                mon.volatiles = mon.volatiles + (id to (LASTS[id] ?: 1))
                worked = true
            }
        }
        if (data.has("stalls") && worked) {
            val counter = (user.volatiles["stall"] ?: 0) / 10
            user.volatiles = user.volatiles + ("stall" to (if (counter == 0) 3 else (counter * 3).coerceAtMost(729)) * 10 + 2)
        }
        if (data.has("phaze")) { if (fx.canDrag(other, move)) { sim.dragged[other] = true; worked = true } }
        if (data.has("pivot")) did(us.canSwitch())
        return worked
    }

    private fun veiled(side: Int, move: MoveInfo) = fx.targetAbility(mon(side), mon(1 - side), move) == "aromaveil"

    private companion object {
        val EXTRAS = java.util.concurrent.ConcurrentHashMap<String, List<Extra>>()
        val SOLAR = setOf("solarbeam", "solarblade")
        val AWAY = setOf("fly", "dig", "dive", "bounce", "phantomforce", "shadowforce")
        val RAMPAGES = setOf("outrage", "petaldance", "thrash", "ragingfury")
        /** These change stats once, after the last hit. */
        val BOOST_LAST = setOf("scaleshot", "clangingscales")
        val BINDING = setOf("whirlpool", "magmastorm", "firespin", "sandtomb", "infestation", "wrap", "bind", "clamp", "snaptrap", "thundercage")
        val NO_REST = setOf("insomnia", "vitalspirit", "comatose", "purifyingsalt")
        val PRIORITY_BLOCKERS = setOf("queenlymajesty", "dazzling", "armortail")
        val PAST_SUBSTITUTE = setOf("defog", "curse", "haze", "perishsong", "roar", "whirlwind", "transform", "taunt", "encore", "disable", "attract", "torment")
        val HEALS = setOf("moonlight", "morningsun", "synthesis", "shoreup")
        val LASTS = mapOf("magnetrise" to 5, "healblock" to 5, "embargo" to 5, "laserfocus" to 2, "telekinesis" to 3)
    }
}
