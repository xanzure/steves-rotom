package com.xanzure.stevesrotom.arena

import com.google.gson.JsonObject
import com.xanzure.stevesrotom.brain.BattleView
import com.xanzure.stevesrotom.brain.FoeMon
import com.xanzure.stevesrotom.brain.MoveDex
import com.xanzure.stevesrotom.brain.MoveInfo
import com.xanzure.stevesrotom.brain.MoveSlot
import com.xanzure.stevesrotom.brain.OwnMon

/** One decision, as seen by the player making it. */
class Turn(
    /** Moves used since this player's last decision, in order. */
    val events: List<Event>,
    /** True when a Pokémon must be sent in and no move can be chosen. */
    val forced: Boolean,
    val active: OwnMon,
    val moves: List<MoveSlot>,
    val bench: List<OwnMon>,
    /** Null when the opponent's Pokémon has just fainted. */
    val foe: FoeMon?,
    val foeTeamSize: Int,
    /** Pokémon id -> the slot number Showdown wants, for every legal switch. */
    val switches: Map<String, Int>
) {
    data class Event(val ours: Boolean, val user: String, val move: MoveInfo)

    val view: BattleView? get() = foe?.let { BattleView(active, moves, bench, it, foeTeamSize) }

    /** Every legal choice, in Showdown's notation. */
    val legal: List<String>
        get() = moves.indices.filter { moves[it].usable }.map { "move ${it + 1}" } + switches.values.map { "switch $it" }

    fun moveChoice(id: String): String = "move ${moves.indexOfFirst { it.move.id == id } + 1}"

    companion object {
        fun parse(json: JsonObject, dex: MoveDex): Turn {
            fun move(id: String) = dex[id] ?: MoveInfo(id, id, "normal", false, 0.0, -1.0, 0)
            fun own(o: JsonObject) = OwnMon(
                o["id"].asString, o["name"].asString, o.strings("types"), o["level"].asInt,
                o["hp"].asDouble, o["maxHp"].asInt, o.ints("stats"), o.text("status"), o.ints("boosts"),
                o.strings("moves").map(::move)
            )
            return Turn(
                events = json.getAsJsonArray("events").map { it.asJsonObject }
                    .map { Event(it["ours"].asBoolean, it["user"].asString, move(it["move"].asString)) },
                forced = json["forced"].asBoolean,
                active = own(json.getAsJsonObject("active")),
                moves = json.getAsJsonArray("moves").map { it.asJsonObject }
                    .map { MoveSlot(move(it["id"].asString), it["pp"].asInt, it["disabled"].asBoolean) },
                bench = json.getAsJsonArray("bench").map { own(it.asJsonObject) },
                foe = json["foe"].takeIf { it.isJsonObject }?.asJsonObject?.let { o ->
                    FoeMon(
                        o["id"].asString, o["name"].asString, o.strings("types"), o["level"].asInt,
                        o.ints("baseStats"), o["hpPercent"].asDouble, o.text("status"), o.ints("boosts")
                    )
                },
                foeTeamSize = json["foeTeamSize"].asInt,
                switches = json.getAsJsonArray("switches").map { it.asJsonObject }
                    .associate { it["id"].asString to it["slot"].asInt }
            )
        }

        private fun JsonObject.strings(key: String) = getAsJsonArray(key).map { it.asString }
        private fun JsonObject.ints(key: String) = getAsJsonObject(key).entrySet().associate { it.key to it.value.asInt }
        private fun JsonObject.text(key: String) = get(key).takeUnless { it.isJsonNull }?.asString
    }
}
