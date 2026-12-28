package com.xanzure.stevesrotom.arena

import com.google.gson.JsonObject
import com.xanzure.stevesrotom.brain.BattleEvent
import com.xanzure.stevesrotom.brain.BattleTracker
import com.xanzure.stevesrotom.brain.BattleView
import com.xanzure.stevesrotom.brain.Candidate
import com.xanzure.stevesrotom.brain.Field
import com.xanzure.stevesrotom.brain.FoeMon
import com.xanzure.stevesrotom.brain.MoveDex
import com.xanzure.stevesrotom.brain.MoveInfo
import com.xanzure.stevesrotom.brain.MoveSlot
import com.xanzure.stevesrotom.brain.OwnMon
import com.xanzure.stevesrotom.brain.SimState

/** One decision, as seen by the player making it. */
class Turn(
    /** What this player has been shown since its last decision, in order. */
    val events: List<BattleEvent>,
    /** True when a Pokémon must be sent in and no move can be chosen. */
    val forced: Boolean,
    val active: OwnMon,
    val moves: List<MoveSlot>,
    val bench: List<OwnMon>,
    /** Null when the opponent's Pokémon has just fainted. */
    val foe: FoeMon?,
    val foeTeamSize: Int,
    /** Pokémon id -> the slot number Showdown wants, for every legal switch. */
    val switches: Map<String, Int>,
    private val around: BattleView?
) {
    /** Asks for versions of the battle with everything hidden made up. Set by [Showdown]. */
    var guesses: (count: Int, mode: String, odds: Map<String, Odds>) -> List<SimState> = { _, _, _ -> emptyList() }

    /** What guesses are learned from: samples, stats or both. See make-team.js. */
    var source = "samples"
    /** How likely an opponent is not to train its Pokémon, before anything is known. */
    var plain = 0.0

    /** What Cobblemon's client would have been sent since the last time this was called. Set by [Showdown]. */
    var messages: () -> List<Message> = { emptyList() }
    /** A battle message, a change in HP if [hp] names a Pokémon, or an opponent as it came in. */
    class Message(val key: String, val args: List<BattleTracker.Arg>, val hp: String? = null, val ours: Boolean = false, val left: Double = 0.0, val foe: FoeMon? = null)

    /** Every real set known for the species of an opponent's Pokémon. Set by [Showdown]. */
    var sets: (id: String) -> RealSets = { RealSets("", emptyList()) }
    class RealSets(val species: String, val sets: List<Candidate>)
    /** How well each of those sets fits, in the same order. */
    class Odds(val species: String, val odds: List<Double>)

    val view: BattleView? get() = around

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
                o.strings("moves").map(::move), o["species"].asString, o["ability"].asString, o["item"].asString,
                o.strings("volatiles").toSet(), o["weightKg"].asDouble, o["gender"].asString, o["friendship"].asInt,
                o.text("tera"), o.strings("originalTypes"), o["toxicTurns"].asInt, o["firstTurnOut"].asBoolean
            )
            val active = own(json.getAsJsonObject("active"))
            val moves = json.getAsJsonArray("moves").map { it.asJsonObject }
                .map { MoveSlot(move(it["id"].asString), it["pp"].asInt, it["disabled"].asBoolean) }
            val bench = json.getAsJsonArray("bench").map { own(it.asJsonObject) }
            val foe = json["foe"].takeIf { it.isJsonObject }?.asJsonObject?.let(::foe)
            val field = json.getAsJsonObject("field").let { Field(it["weather"].asString, it["terrain"].asString, it.strings("rooms").toSet()) }
            return Turn(
                events = json.getAsJsonArray("events").map { it.asJsonObject }
                    .map {
                        when (it["kind"].asString) {
                            "used" -> BattleEvent.Used(it["user"].asString, it["ours"].asBoolean, move(it["move"].asString))
                            "hp" -> BattleEvent.Hp(it["user"].asString, it["ours"].asBoolean, it["left"].asDouble, it["byMove"].asBoolean)
                            "crit" -> BattleEvent.Crit
                            else -> BattleEvent.Changed
                        }
                    },
                forced = json["forced"].asBoolean,
                active = active,
                moves = moves,
                bench = bench,
                foe = foe,
                foeTeamSize = json["foeTeamSize"].asInt,
                switches = json.getAsJsonArray("switches").map { it.asJsonObject }
                    .associate { it["id"].asString to it["slot"].asInt },
                around = foe?.let {
                    BattleView(
                        active, moves, bench, it, json["foeTeamSize"].asInt, field, json.ints("ourSide"), json.ints("theirSide"),
                        json["ourFainted"].asInt, json["theirFainted"].asInt
                    )
                }
            )
        }

        fun foe(o: JsonObject) = FoeMon(
            o["id"].asString, o["name"].asString, o.strings("types"), o["level"].asInt,
            o.ints("baseStats"), o["hpPercent"].asDouble, o.text("status"), o.ints("boosts"),
            o["species"].asString, o.strings("abilities"), o.text("item"), o.strings("volatiles").toSet(),
            o["weightKg"].asDouble, o["gender"].asString, o.text("tera"), o.strings("originalTypes"),
            o["toxicTurns"].asInt, o["firstTurnOut"].asBoolean
        )

        private fun JsonObject.strings(key: String) = getAsJsonArray(key).map { it.asString }
        private fun JsonObject.ints(key: String) = getAsJsonObject(key).entrySet().associate { it.key to it.value.asInt }
        private fun JsonObject.text(key: String) = get(key).takeUnless { it.isJsonNull }?.asString
    }
}
