package com.xanzure.stevesrotom.arena

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.xanzure.stevesrotom.brain.MoveDex
import com.xanzure.stevesrotom.brain.MoveInfo
import java.io.File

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

    data class Result(val winner: String, val turns: Int, val rejected: Int, val misread: Int, val choices: List<String>)

    /** Plays one battle to the end. The same arguments always give the same battle. */
    fun play(seed: Int, swap: Boolean, p1: Bot, p2: Bot): Result {
        val choices = mutableListOf<String>()
        send(mapOf("start" to mapOf("seed" to seed, "swap" to swap)))
        while (true) {
            val message = read()
            message["end"]?.let {
                return Result(it.asString, message["turns"].asInt, message["rejected"].asInt, message["misread"].asInt, choices)
            }
            val bot = if (message["decide"].asString == "p1") p1 else p2
            val choice = bot.choose(Turn.parse(message.getAsJsonObject("view"), dex))
            choices += choice
            send(mapOf("choose" to choice))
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
