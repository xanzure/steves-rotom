package com.xanzure.stevesrotom.arena

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.xanzure.stevesrotom.brain.BattleTracker
import com.xanzure.stevesrotom.brain.MoveDex
import com.xanzure.stevesrotom.brain.MoveInfo
import java.io.File

/** Which split of the community teams to play with: pool, dev or final. Null plays random teams. Set by --teams. */
var realTeams: String? = null

/** One Node process running battles, one at a time. See worker.js for the protocol. */
class Showdown : AutoCloseable {
    private val process = ProcessBuilder(
        "node", System.getProperty("worker"), System.getProperty("showdown")
    ).redirectError(ProcessBuilder.Redirect.INHERIT).directory(File(System.getProperty("showdown"))).start()
    private val input = process.inputStream.bufferedReader()
    private val output = process.outputStream.bufferedWriter()

    private val hello = read()
    val dex = MoveDex(hello.getAsJsonArray("moves").map { GSON.fromJson(it, MoveInfo::class.java) })
    /** The engine's own type chart: defender id -> attacker name -> Showdown code. */
    val typeChart: Map<String, Map<String, Int>> = hello.getAsJsonArray("typeChart").map { it.asJsonObject }.associate { type ->
        type["id"].asString to type.getAsJsonObject("damageTaken").entrySet().associate { it.key to it.value.asInt }
    }

    data class Result(val winner: String, val turns: Int, val rejected: Int, val misread: Int, val choices: List<String>,
                      /** The style of p1's and p2's team, or blank for random teams. */
                      val styles: List<String> = listOf("", "")) {
        // Outside the constructor so that equal battles stay equal: no two runs take as long.
        /** Time spent on the decisions of p1 and p2. */
        val nanos = LongArray(2)
        /** How many decisions p1 and p2 made. */
        val decisions = IntArray(2)
    }

    /** Plays one battle to the end. The same arguments always give the same battle. */
    fun play(seed: Int, swap: Boolean, p1: Bot, p2: Bot): Result {
        val choices = mutableListOf<String>()
        val nanos = LongArray(2)
        val decisions = IntArray(2)
        send(mapOf("start" to mapOf("seed" to seed, "swap" to swap, "teams" to realTeams)))
        var message = read()
        while (!message.has("end")) {
            val side = if (message["decide"].asString == "p1") 0 else 1
            val turn = Turn.parse(message.getAsJsonObject("view"), dex)
            turn.guesses = { count, mode, odds ->
                send(mapOf("guess" to count, "mode" to mode, "odds" to odds, "from" to turn.source, "plain" to turn.plain))
                read().getAsJsonArray("states").map { EngineState.load(it.asJsonObject) }
            }
            turn.messages = {
                send(mapOf("messages" to true))
                JsonParser.parseString(input.readLine()).asJsonArray.map { it.asJsonObject }.map { m ->
                    fun text(o: JsonObject, key: String) = o[key]?.takeUnless { it.isJsonNull }?.asString
                    fun flag(o: JsonObject, key: String) = o[key]?.takeUnless { it.isJsonNull }?.asBoolean
                    if (m.has("foe")) Turn.Message("", emptyList(), foe = Turn.foe(m.getAsJsonObject("foe")))
                    else if (m.has("hp")) Turn.Message("", emptyList(), m["hp"].asString, m["ours"].asBoolean, m["left"].asDouble)
                    else Turn.Message(m["key"].asString, m.getAsJsonArray("args").map { it.asJsonObject }.map { BattleTracker.Arg(text(it, "id")!!, text(it, "mon"), flag(it, "ours")) })
                }
            }
            turn.sets = { id ->
                send(mapOf("sets" to id, "from" to turn.source))
                GSON.fromJson(read(), Turn.RealSets::class.java)
            }
            // Up to the next message, because that is when a search the bot asked for is done.
            val started = System.nanoTime()
            val choice = (if (side == 0) p1 else p2).choose(turn)
            choices += choice
            send(mapOf("choose" to choice))
            message = read()
            nanos[side] += System.nanoTime() - started
            decisions[side]++
        }
        return Result(message["end"].asString, message["turns"].asInt, message["rejected"].asInt, message["misread"].asInt, choices, message.getAsJsonArray("styles").map { it.asString })
            .also {
                nanos.copyInto(it.nanos)
                decisions.copyInto(it.decisions)
            }
    }

    private fun send(message: Any) {
        output.write(GSON.toJson(message))
        output.newLine()
        output.flush()
    }

    private fun read(): JsonObject =
        JsonParser.parseString(input.readLine() ?: error("The battle engine stopped unexpectedly")).asJsonObject

    override fun close() {
        output.close()
        process.waitFor()
    }

    private companion object {
        val GSON = Gson()
    }
}
