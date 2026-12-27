package com.xanzure.stevesrotom.arena

import com.google.gson.JsonObject
import com.xanzure.stevesrotom.brain.Field
import com.xanzure.stevesrotom.brain.Mechanics
import com.xanzure.stevesrotom.brain.Request
import com.xanzure.stevesrotom.brain.Sheet
import com.xanzure.stevesrotom.brain.SimAction
import com.xanzure.stevesrotom.brain.SimMon
import com.xanzure.stevesrotom.brain.SimSide
import com.xanzure.stevesrotom.brain.SimState

/** Loads a battle written by dump.js into the simulator. */
object EngineState {

    private fun JsonObject.int(key: String) = this[key]?.asInt ?: 0
    private fun JsonObject.text(key: String) = this[key]?.takeUnless { it.isJsonNull }?.asString ?: ""
    private fun JsonObject.ints(key: String) = getAsJsonObject(key).entrySet().associate { it.key to it.value.asInt }

    fun load(json: JsonObject): SimState {
        val state = SimState(json.getAsJsonArray("sides").map { side(it.asJsonObject) }.toTypedArray())
        val field = json.getAsJsonObject("field")
        val rooms = field.getAsJsonObject("rooms").entrySet().associate { it.key to it.value.asJsonObject.int("duration") }
        state.turn = json.int("turn")
        state.field = Field(field.text("weather"), field.text("terrain"), rooms.keys)
        state.weatherTurns = field.int("weatherTurns")
        state.terrainTurns = field.int("terrainTurns")
        state.roomTurns = rooms
        if (json["ended"].asBoolean) state.winner = when (json.text("winner")) { "p1" -> 0; "p2" -> 1; else -> SimState.TIE }
        val moves = json.getAsJsonArray("queue").map { it.asJsonObject }.map { a ->
            SimAction(SimAction.Kind.MOVE, state.sides.indexOfFirst { s -> s.mons.any { it.id == a.text("id") } }, a.text("id"), Mechanics.info(a.text("move")))
        }
        // When someone fainted at the end of the turn there is nothing left to do but replace it.
        state.queue = moves + if (json["residualLeft"].asBoolean) listOf(SimAction(SimAction.Kind.RESIDUAL, 0)) else emptyList()
        return state
    }

    private fun side(json: JsonObject): SimSide {
        val side = SimSide(json.getAsJsonArray("mons").map { mon(it.asJsonObject) }.toTypedArray())
        val conditions = json.getAsJsonObject("conditions").entrySet().associate { it.key to it.value.asJsonObject }
        side.conditions = conditions.mapValues { it.value["layers"]?.asInt ?: 1 }
        side.timers = conditions.filterValues { it.has("duration") }.mapValues { it.value.int("duration") }
        val slot = json.getAsJsonObject("slot")
        slot.getAsJsonObject("wish")?.let { side.wishTurns = it.int("duration"); side.wishHp = it["hp"].asDouble.toInt() }
        for (id in listOf("healingwish", "lunardance")) if (slot.has(id)) side.healingWish = id
        slot.getAsJsonObject("futuremove")?.let { side.futureTurns = it.int("duration"); side.futureMove = it.text("move"); side.futureSource = it.text("source") }
        side.fainted = json.int("fainted")
        side.request = Request.valueOf(json.text("request").uppercase())
        side.switchReason = json.text("reason")
        return side
    }

    private fun mon(json: JsonObject): SimMon {
        fun slots(key: String) = json.getAsJsonArray(key).map { it.asJsonArray }
        fun types(key: String) = json.getAsJsonArray(key).map { it.asString }
        val base = slots("baseMoves")
        // Hidden Power's type depends on who uses it.
        fun info(id: String) = Mechanics.info(id).let { if (id == "hiddenpower") it.copy(type = json.text("hiddenPower")) else it }
        val sheet = Sheet(
            json.text("id"), json.int("level"), json.int("maxHp"), json.ints("baseStats") - "hp", base.map { info(it[0].asString) },
            json["weightKg"].asDouble, json.text("gender"), json.int("friendship")
        )
        val mon = SimMon(sheet, json.text("baseSpecies"), types("baseTypes"), json.text("baseAbility"), json.text("item"), IntArray(base.size) { base[it][1].asInt })
        mon.hp = json.int("hp")
        mon.status = json.text("status").ifEmpty { null }
        mon.statusCount = if (mon.status == "slp") json.int("time") else if (mon.status == "tox") json.int("stage") else 0
        mon.species = json.text("species")
        mon.types = types("types")
        mon.typesBeforeRoost = mon.baseTypes
        mon.ability = json.text("ability")
        mon.lastItem = json.text("lastItem")
        mon.stats = json.ints("stats")
        mon.boosts = json.ints("boosts")
        val now = slots("moves")
        mon.moves = now.map { info(it[0].asString) }
        mon.pp = IntArray(now.size) { now[it][1].asInt }
        mon.lastMove = json.text("lastMove")
        mon.moveActions = json.int("moveActions")
        mon.activeTurns = json.int("activeTurns")
        mon.newlySwitched = json["newlySwitched"].asBoolean
        mon.fainted = json["fainted"].asBoolean
        mon.hurtThisTurn = json["hurt"].asBoolean
        mon.timesAttacked = json.int("timesAttacked")
        mon.abilityUsed = json["used"].asBoolean
        mon.transformed = json["transformed"].asBoolean
        mon.lastMoveFailed = json["lastFailed"].asBoolean
        val volatiles = HashMap<String, Int>()
        for ((id, value) in json.getAsJsonObject("volatiles").entrySet()) {
            val v = value.asJsonObject
            when (id) {
                "choicelock" -> mon.choiceMove = v.text("move")
                "twoturnmove" -> { volatiles["charging"] = 1; mon.lockedMove = v.text("move") }
                in CHARGING -> if (id in AWAY) volatiles["semiinvulnerable"] = 1
                "confusion" -> volatiles[id] = v.int("time")
                "substitute" -> volatiles[id] = v.int("hp")
                "stall" -> volatiles[id] = v.int("counter") * 10 + v.int("duration")
                "lockedmove" -> { volatiles[id] = v.int("trueDuration") * 10 + v.int("duration"); mon.lockedMove = v.text("move") }
                "protosynthesis", "quarkdrive" -> { volatiles[id] = if (v["fromBooster"]?.asBoolean == true) 2 else 1; volatiles["best" + v.text("bestStat")] = 1 }
                "trapper", "gem", "furycutter" -> {}
                else -> {
                    volatiles[id] = v["duration"]?.asInt ?: v["layers"]?.asInt ?: 1
                    if (id == "encore") mon.encoreMove = v.text("move")
                    if (id == "disable") mon.disabledMove = v.text("move")
                }
            }
        }
        if (json["typeChanged"].asBoolean) volatiles["typechanged"] = 1
        mon.volatiles = volatiles
        return mon
    }

    private val AWAY = setOf("fly", "dig", "dive", "bounce", "phantomforce", "shadowforce")
    private val CHARGING = AWAY + setOf("solarbeam", "solarblade", "meteorbeam", "electroshot", "skullbash", "skyattack", "razorwind", "freezeshock", "iceburn", "geomancy")
}
