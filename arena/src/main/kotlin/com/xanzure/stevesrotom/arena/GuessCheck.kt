package com.xanzure.stevesrotom.arena

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.xanzure.stevesrotom.brain.Guesser
import com.xanzure.stevesrotom.brain.Known
import com.xanzure.stevesrotom.brain.Mechanics
import com.xanzure.stevesrotom.brain.RealSet
import java.io.File

/** Gives the brain's guesser and guess.js the same situations and the same luck. Every guess must match. */
object GuessCheck {
    /** Returns a description of every difference. */
    fun run(cases: Int, seed: Int): List<String> {
        val script = File(System.getProperty("worker")).resolveSibling("guess-cases.js")
        val process = ProcessBuilder("node", script.path, System.getProperty("showdown"), "$cases", "$seed").redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val wrong = ArrayList<String>()
        var read = 0
        process.inputStream.bufferedReader().forEachLine { line ->
            read++
            val case = JsonParser.parseString(line).asJsonObject
            val rolls = case.getAsJsonArray("rolls").map { it.asDouble }.iterator()
            fun JsonObject.text(key: String) = this[key]?.takeUnless { it.isJsonNull }?.asString
            fun JsonObject.texts(key: String) = getAsJsonArray(key).map { it.asString }
            val seen = case.getAsJsonArray("seen").map { it.asJsonObject }.map { s ->
                Known(s.text("species")!!, s.texts("moves"), s.text("ability"), s.text("item"), s.texts("not").toSet(),
                    s["odds"].takeUnless { it.isJsonNull }?.asJsonArray?.map { it.asDouble })
            }
            val opponent = Guesser { rolls.next() }.Opponent(seen, 0.5)
            fun show(set: RealSet, ability: String, item: String, moves: List<String>) =
                listOf(set.species, ability, item, moves, set.stats(Mechanics.species(set.species).stages("stats"), 77).toSortedMap()).toString()
            fun show(o: JsonObject) = listOf(o.text("species"), o.text("ability"), o.text("item"), o.texts("moves"), o.getAsJsonObject("stats").entrySet().associate { it.key to it.value.asInt }.toSortedMap()).toString()
            val expected = case.getAsJsonArray("sets").map { show(it.asJsonObject) } + listOfNotNull(case["hidden"].takeUnless { it.isJsonNull }?.asJsonObject?.let(::show))
            val found = seen.map { k -> opponent.set(k)!!.let { show(it.real, it.ability, it.item, it.moves) } } +
                if (case["hidden"].isJsonNull) emptyList() else listOf(opponent.unseen().let { show(it, it.ability, it.item, it.moves) })
            expected.zip(found).filter { (a, b) -> a != b }.forEach { (a, b) -> wrong += "case $read\n  js     $a\n  kotlin $b" }
        }
        check(process.waitFor() == 0 && read == cases) { "guess-cases.js stopped after $read cases" }
        return wrong
    }
}
