package com.xanzure.stevesrotom.brain

import com.xanzure.stevesrotom.brain.Matchup.Companion.RAIN
import com.xanzure.stevesrotom.brain.Matchup.Companion.SNOW
import com.xanzure.stevesrotom.brain.Matchup.Companion.SUN

/** The end of a turn, in the engine's order. Within a step the faster Pokémon goes first. */
internal class SimResidual(private val sim: Simulator) {
    private val state = sim.state
    private val fx = sim.fx

    fun run() {
        val order = if (fx.speed(1) > fx.speed(0) != sim.trickRoom) intArrayOf(1, 0) else intArrayOf(0, 1)
        weather(order)
        for (side in order) future(side)
        for (side in order) state.sides[side].let { s ->
            if (s.wishTurns > 0 && --s.wishTurns == 0 && s.active.hp > 0) fx.heal(s.active, s.wishHp)
        }
        for (step in STEPS) for (side in order) {
            val mon = state.sides[side].active
            if (mon.hp > 0) step(this, side, mon)
        }
        for (side in order) sideTimers(side)
        rooms()
        for (step in LATE) for (side in order) {
            val mon = state.sides[side].active
            if (mon.hp > 0) step(this, side, mon)
        }
    }

    private fun weather(order: IntArray) {
        if (state.field.weather.isEmpty()) return
        if (state.weatherTurns > 0 && --state.weatherTurns == 0) { fx.setWeather("", 0); return }
        val weather = fx.weather()
        for (side in order) {
            val mon = state.sides[side].active
            if (mon.hp <= 0) continue
            val ability = fx.ability(mon)
            val item = fx.item(mon)
            val own = fx.weatherOn(mon)
            if (weather == "sandstorm" && mon.types.none { it == "rock" || it == "ground" || it == "steel" } &&
                ability !in SAND_PROOF && item != "safetygoggles") fx.hurt(mon, mon.maxHp / 16)
            if (weather == "hail" && !mon.hasType("ice") && ability !in HAIL_PROOF && item != "safetygoggles") fx.hurt(mon, mon.maxHp / 16)
            if (ability == "icebody" && weather in SNOW) fx.heal(mon, mon.maxHp / 16)
            if (own in RAIN && ability == "raindish") fx.heal(mon, mon.maxHp / 16)
            if (own in RAIN && ability == "dryskin") fx.heal(mon, mon.maxHp / 8)
            if (own in SUN && (ability == "dryskin" || ability == "solarpower")) fx.hurt(mon, mon.maxHp / 8)
        }
        fx.update()
    }

    private fun future(side: Int) {
        val s = state.sides[side]
        if (s.futureTurns == 0 || --s.futureTurns > 0) return
        val target = s.active
        val source = state.sides[1 - side].mons.firstOrNull { it.id == s.futureSource } ?: return
        if (target.hp <= 0) return
        val move = Mechanics.info(s.futureMove)
        // Unlike when it is used, it now respects immunity: Psychic does nothing to Dark types.
        if (TypeChart.against(move.type, target.types) == 0.0) return
        val from = source.fighter(state.sides[1 - side])
        val crit = sim.dice.chance(1, Damage.critOdds(move, from, target.fighter(s), state.field))
        val result = Damage.of(move, from, target.fighter(s), state.field, crit = crit)
        if (result.blocked != null || !sim.dice.chance(move.accuracy.toInt(), 100)) return
        fx.hurtDirectly(target, result.rolls[15 - sim.dice.next(16)])
    }

    private fun sideTimers(side: Int) {
        val s = state.sides[side]
        if (s.timers.isEmpty()) return
        val left = s.timers.mapValues { it.value - 1 }
        val ended = left.filterValues { it <= 0 }.keys
        s.timers = left - ended
        if (ended.isNotEmpty()) s.conditions = s.conditions - ended
    }

    private fun rooms() {
        if (state.roomTurns.isNotEmpty()) {
            val left = state.roomTurns.mapValues { it.value - 1 }
            val ended = left.filterValues { it <= 0 }.keys
            state.roomTurns = left - ended
            if (ended.isNotEmpty()) state.field = state.field.copy(rooms = state.field.rooms - ended)
        }
        if (state.terrainTurns > 0 && --state.terrainTurns == 0) fx.setTerrain("", 0)
    }

    private fun sideOf(mon: SimMon) = if (state.sides[0].active === mon) 0 else 1

    /** Counts a condition down and says whether it just ended. */
    private fun expires(mon: SimMon, id: String): Boolean {
        val turns = mon.volatiles[id] ?: return false
        mon.volatiles = if (turns > 1) mon.volatiles + (id to turns - 1) else mon.volatiles - id
        return turns <= 1
    }

    private companion object {
        val SAND_PROOF = setOf("sandveil", "sandrush", "sandforce", "overcoat", "magicguard")
        val HAIL_PROOF = setOf("snowcloak", "icebody", "overcoat", "magicguard")

        val STEPS: List<SimResidual.(Int, SimMon) -> Unit> = listOf(
            { _, mon -> if (state.field.terrain == "grassyterrain" && fx.grounded(mon)) fx.heal(mon, mon.maxHp / 16) },
            { _, mon ->
                when (fx.ability(mon)) {
                    "hydration" -> if (fx.weatherOn(mon) in RAIN) fx.cure(mon)
                    "shedskin" -> if (mon.status != null && sim.dice.chance(33, 100)) fx.cure(mon)
                }
            },
            { _, mon ->
                when (fx.item(mon)) {
                    "leftovers" -> fx.heal(mon, mon.maxHp / 16)
                    "blacksludge" -> if (mon.hasType("poison")) fx.heal(mon, mon.maxHp / 16) else fx.hurt(mon, mon.maxHp / 8)
                }
            },
            { _, mon -> if (mon.has("aquaring")) fx.heal(mon, fx.rooted(mon, mon.maxHp / 16)) },
            { _, mon -> if (mon.has("ingrain")) fx.heal(mon, fx.rooted(mon, mon.maxHp / 16)) },
            { side, mon ->
                val foe = state.sides[1 - side].active
                if (mon.has("leechseed") && foe.hp > 0) {
                    val taken = fx.hurt(mon, mon.maxHp / 8)
                    if (taken > 0) fx.sip(foe, mon, taken)
                }
            },
            { _, mon ->
                when (mon.status) {
                    BattleMath.POISON -> if (fx.ability(mon) == "poisonheal") fx.heal(mon, mon.maxHp / 8) else fx.hurt(mon, mon.maxHp / 8)
                    BattleMath.TOXIC -> {
                        if (mon.statusCount < 15) mon.statusCount++
                        if (fx.ability(mon) == "poisonheal") fx.heal(mon, mon.maxHp / 8) else fx.hurt(mon, (mon.maxHp / 16).coerceAtLeast(1) * mon.statusCount)
                    }
                }
            },
            { _, mon -> if (mon.status == BattleMath.BURN) fx.hurt(mon, (mon.maxHp / 16).let { if (fx.ability(mon) == "heatproof") it / 2 else it }) },
            { _, mon -> if (mon.has("nightmare") && mon.status == BattleMath.SLEEP) fx.hurt(mon, mon.maxHp / 4) },
            { _, mon -> if (mon.has("curse")) fx.hurt(mon, mon.maxHp / 4) },
            { _, mon ->
                // It only holds while whoever did it is still standing.
                if (state.sides[1 - sideOf(mon)].active.hp <= 0) mon.volatiles = mon.volatiles - "partiallytrapped"
                else if (mon.has("partiallytrapped")) { if (!expires(mon, "partiallytrapped")) fx.hurt(mon, mon.maxHp / 8) }
            },
            { _, mon -> if (mon.has("saltcure")) fx.hurt(mon, mon.maxHp / if (mon.hasType("water") || mon.hasType("steel")) 4 else 8) },
            { side, mon -> if (mon.has("syrupbomb")) { if (!expires(mon, "syrupbomb")) fx.boost(side, mapOf(StatId.SPE to -1), side) } },
            { _, mon -> expires(mon, "taunt") },
            { _, mon ->
                if (mon.has("encore")) {
                    val slot = mon.moves.indexOfFirst { it.id == mon.encoreMove }
                    if (expires(mon, "encore")) mon.encoreMove = ""
                    else if (slot < 0 || mon.pp[slot] <= 0) { mon.volatiles = mon.volatiles - "encore"; mon.encoreMove = "" }
                }
            },
            { _, mon -> if (expires(mon, "disable")) mon.disabledMove = "" },
            { _, mon -> expires(mon, "magnetrise") },
            { _, mon -> expires(mon, "healblock") },
            { _, mon -> expires(mon, "embargo") },
            { _, mon -> expires(mon, "throatchop") },
            { side, mon -> if (expires(mon, "yawn")) fx.setStatus(side, BattleMath.SLEEP, 1 - side, null) },
            { _, mon -> if (expires(mon, "perishsong")) mon.hp = 0 }
        )

        val LATE: List<SimResidual.(Int, SimMon) -> Unit> = listOf(
            { side, mon ->
                val foe = state.sides[1 - side].active
                when (fx.ability(mon)) {
                    "speedboost" -> if (mon.activeTurns > 0) fx.boost(side, mapOf(StatId.SPE to 1), side)
                    "baddreams" -> if (foe.hp > 0 && (foe.status == BattleMath.SLEEP || foe.ability == "comatose")) fx.hurt(foe, foe.maxHp / 8)
                    "harvest" -> if (mon.item.isEmpty() && Mechanics.item(mon.lastItem).has("berry") &&
                        (fx.weatherOn(mon) in SUN || sim.dice.chance(1, 2))) { mon.item = mon.lastItem; mon.lastItem = "" }
                }
            },
            { side, mon ->
                when (fx.item(mon)) {
                    "flameorb" -> fx.setStatus(side, BattleMath.BURN, side, null)
                    "toxicorb" -> fx.setStatus(side, BattleMath.TOXIC, side, null)
                    "stickybarb" -> fx.hurt(mon, mon.maxHp / 8)
                }
            },
            { _, mon ->
                if (mon.has("slowstart")) expires(mon, "slowstart")
                if (mon.ability == "hungerswitch") mon.species = if (mon.species == "morpeko") "morpekohangry" else "morpeko"
                if (mon.ability == "shieldsdown") fx.shieldsDown(mon)
            },
            { side, mon -> countdowns(side, mon) }
        )
    }

    /** Things that just run out, with nothing left to do in a particular order. */
    private fun countdowns(side: Int, mon: SimMon) {
        if (mon.volatiles.isEmpty()) return
        for (id in ONE_TURN) if (mon.has(id)) {
            mon.volatiles = mon.volatiles - id
            if (id == "roost") mon.types = mon.typesBeforeRoost
        }
        mon.volatiles["stall"]?.let { v -> mon.volatiles = if (v % 10 > 1) mon.volatiles + ("stall" to v - 1) else mon.volatiles - "stall" }
        mon.volatiles["mustrecharge"]?.let { expires(mon, "mustrecharge") }
        expires(mon, "laserfocus")
        mon.volatiles["cudchew"]?.let { if (expires(mon, "cudchew")) fx.eat(side, mon.lastItem, again = true) }
        mon.volatiles["lockedmove"]?.let { v ->
            val real = v / 10
            if (v % 10 <= 1) {
                mon.volatiles = mon.volatiles - "lockedmove"
                mon.lockedMove = ""
                if (real <= 1) fx.confuse(side, side)
            } else if (mon.status == BattleMath.SLEEP) { mon.volatiles = mon.volatiles - "lockedmove"; mon.lockedMove = "" }
            else mon.volatiles = mon.volatiles + ("lockedmove" to (real - 1) * 10 + v % 10 - 1)
        }
    }
    private val ONE_TURN = setOf(
        "flinch", "protect", "banefulbunker", "burningbulwark", "kingsshield", "obstruct", "silktrap", "spikyshield", "endure", "roost", "beakblast", "electrify"
    )
}
