package com.xanzure.stevesrotom.arena

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.xanzure.stevesrotom.brain.SimState
import com.xanzure.stevesrotom.brain.Simulator
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Plays the same turns in the simulator and the real engine, with the same luck, and compares what is left. */
object TurnCheck {

    class Mismatch(val what: List<String>, val case: JsonObject)
    class Report(val turns: Int, val skipped: Int, val broken: List<String>, val mismatches: List<Mismatch>, val seen: Map<String, Int>)

    fun run(firstSeed: Int, battles: Int, workers: Int): Report {
        val broken = Collections.synchronizedList(mutableListOf<String>())
        val bad = Collections.synchronizedList(mutableListOf<Mismatch>())
        val seen = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val turns = AtomicInteger()
        val skipped = AtomicInteger()
        val each = (battles + workers - 1) / workers
        (0 until workers).map { w ->
            thread {
                val process = ProcessBuilder(
                    "node", File(System.getProperty("worker")).resolveSibling("turn-cases.js").path,
                    System.getProperty("showdown"), "${firstSeed + w * each}", "$each", realTeams ?: ""
                ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
                process.inputStream.bufferedReader().forEachLine { line ->
                    val case = JsonParser.parseString(line).asJsonObject
                    if (case.has("error")) { broken += line; return@forEachLine }
                    val found = runCatching { compare(case) }.getOrElse { listOf("crash: " + it.stackTraceToString().lines().take(4).joinToString(" ")) }
                    if (found == null) { skipped.incrementAndGet(); return@forEachLine }
                    turns.incrementAndGet()
                    for (tag in tags(case)) seen.merge(tag, 1, Int::plus)
                    if (found.isNotEmpty()) bad += Mismatch(found, case)
                }
                process.waitFor()
            }
        }.forEach { it.join() }
        return Report(turns.get(), skipped.get(), broken, bad, seen)
    }

    /** Turns per second on one thread, each on a fresh copy of the battle, as a search would play them. */
    fun speed(firstSeed: Int): Int {
        val process = ProcessBuilder(
            "node", File(System.getProperty("worker")).resolveSibling("turn-cases.js").path, System.getProperty("showdown"), "$firstSeed", "20"
        ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val states = process.inputStream.bufferedReader().readLines().map { JsonParser.parseString(it).asJsonObject }
            .filter { it.has("before") }.map { EngineState.load(it.getAsJsonObject("before")) }
        val random = java.util.SplittableRandom(1)
        fun play(seconds: Double): Int {
            val end = System.nanoTime() + (seconds * 1e9).toLong()
            var n = 0
            while (System.nanoTime() < end) {
                val sim = Simulator(states[n++ % states.size].copy()) { random.nextInt(it) }
                val picks = (0..1).map { side -> sim.choices(side).let { if (it.isEmpty()) null else it[random.nextInt(it.size)] } }
                sim.play(picks[0], picks[1])
            }
            return n
        }
        play(4.0)
        return (play(4.0) / 4.0).toInt()
    }

    /** What differs after the turn, or null when the two cannot be compared. */
    private fun compare(case: JsonObject): List<String>? {
        val before = case.getAsJsonObject("before")
        val after = case.getAsJsonObject("after")
        // Illusion shows a Pokémon that is not there, which the simulator does not model.
        if (listOf(before, after).any { s -> s.getAsJsonArray("sides").any { it.asJsonObject.getAsJsonArray("mons")[0].asJsonObject["illusion"].asBoolean } }) return null
        val u = case["u"].asDouble
        val sim = Simulator(EngineState.load(before)) { n -> (u * n).toInt() }
        // The engine breaks speed ties with a shuffle, which has no fixed answer to compare with.
        if (sim.speeds().let { it.first == it.second }) return null
        val out = mutableListOf<String>()
        before.getAsJsonArray("sides").forEachIndexed { i, side ->
            val theirs = side.asJsonObject.getAsJsonArray("legal").map { it.asJsonArray[1].asString }.toSet()
            val ours = sim.choices(i).toSet()
            if (ours != theirs) out += "choices: ours ${ours - theirs} engine ${theirs - ours}"
        }
        val picks = case.getAsJsonArray("picks").map { if (it.isJsonNull) null else it.asString }
        sim.play(picks[0], picks[1])
        if (sim.speeds().let { it.first == it.second }) return null
        val ours = describe(sim.state)
        val theirs = describe(EngineState.load(after))
        for (key in (ours.keys + theirs.keys).sorted()) if (ours[key] != theirs[key]) out += "$key: ours ${ours[key]} engine ${theirs[key]}"
        return out
    }

    private fun describe(s: SimState): Map<String, String> = buildMap {
        put("winner", "${s.winner}")
        if (s.winner != null) return@buildMap
        put("weather", "${s.field.weather} ${s.weatherTurns}")
        put("terrain", "${s.field.terrain} ${s.terrainTurns}")
        put("rooms", "${s.roomTurns.toSortedMap()}")
        s.sides.forEachIndexed { i, side ->
            put("request", (this["request"] ?: "") + " ${side.request}")
            put("side$i", "${side.conditions.toSortedMap()} ${side.timers.toSortedMap()} wish ${side.wishTurns}")
            put("active", (this["active"] ?: "") + " ${side.active.id}")
            for (mon in side.mons) {
                val at = if (mon === side.active) "" else "bench "
                fun field(name: String, value: Any?) = put("$at$name", (this["$at$name"] ?: "") + " ${mon.id}=$value")
                field("hp", mon.hp)
                field("status", "${mon.status} ${if (mon.status == "slp" || (mon.status == "tox" && at.isEmpty())) mon.statusCount else 0}")
                field("item", mon.item)
                field("pp", mon.pp.toList())
                if (at.isEmpty() && !mon.fainted) {
                    field("ability", mon.ability)
                    field("species", mon.species)
                    field("types", mon.types)
                    field("boosts", mon.boosts.toSortedMap())
                    field("volatiles", mon.volatiles.filterKeys { it != "typechanged" }.toSortedMap())
                    field("held", "${mon.choiceMove}/${mon.lockedMove}/${mon.encoreMove}/${mon.disabledMove}")
                }
            }
        }
    }

    /** What was involved in a turn, to find out what the mismatches have in common. */
    fun tags(case: JsonObject): Set<String> = buildSet {
        case.getAsJsonArray("picks").filterNot { it.isJsonNull }.forEach { if (it.asString[0] != '>') add("move " + it.asString) else add("switching") }
        val sides = case.getAsJsonObject("before").getAsJsonArray("sides").map { it.asJsonObject.getAsJsonArray("mons") }
        val out = case.getAsJsonObject("after").getAsJsonArray("sides").map { it.asJsonObject.getAsJsonArray("mons")[0].asJsonObject["id"].asString }.toSet()
        for (mons in sides) mons.map { it.asJsonObject }.forEachIndexed { i, m ->
            if (i == 0 || m["id"].asString in out) {
                add("ability " + m["ability"].asString); add("item " + m["item"].asString)
                m.getAsJsonObject("volatiles").keySet().forEach { add("volatile $it") }
            }
        }
    }
}

@JvmName("turns")
fun turnCheck(args: List<String>) {
    val options = args.chunked(2).associate { (key, value) -> key.removePrefix("--") to value }
    realTeams = options["teams"]
    val started = System.nanoTime()
    val report = TurnCheck.run(options["seed"]?.toInt() ?: 1, options["battles"]?.toInt() ?: 350, options["workers"]?.toInt() ?: 7)
    val n = report.turns
    println("$n turns compared, ${report.skipped} skipped, ${report.broken.size} the engine could not run, %.0fs".format((System.nanoTime() - started) / 1e9))
    report.broken.take(2).forEach { println("  ${it.take(300)}") }
    println("%d differ (%.2f%% match)".format(report.mismatches.size, 100.0 * (n - report.mismatches.size) / n))
    println("By field: " + report.mismatches.flatMap { m -> m.what.map { it.substringBefore(':') }.distinct() }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.joinToString { "${it.key} ${it.value}" })
    val blamed = report.mismatches.flatMap { TurnCheck.tags(it.case) }.groupingBy { it }.eachCount()
    val average = report.mismatches.size.toDouble() / n
    println("Most suspicious (wrong/seen):")
    blamed.entries.filter { it.value >= 2 }.sortedByDescending { it.value - 2 * average * report.seen.getValue(it.key) }
        .take(options["show"]?.toInt() ?: 40).forEach { println("  %-28s %d/%d".format(it.key, it.value, report.seen[it.key])) }
    println("Speed: ${TurnCheck.speed(1)} turns a second on one thread")
    options["dump"]?.let { path ->
        File(path).bufferedWriter().use { out ->
            for (m in report.mismatches) {
                out.write("${m.case["seed"]}/${m.case["step"]} u=${m.case["u"]} ${m.case["picks"]} [${TurnCheck.tags(m.case).filterNot { it.startsWith("move") }.joinToString()}]\n")
                m.what.forEach { out.write("    $it\n") }
                out.write("    LOG ${m.case.getAsJsonArray("log").joinToString(" ") { it.asString }.take(1500)}\n")
            }
        }
    }
}
