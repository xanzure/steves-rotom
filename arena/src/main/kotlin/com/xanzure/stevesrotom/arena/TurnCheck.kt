package com.xanzure.stevesrotom.arena

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.xanzure.stevesrotom.brain.Field
import com.xanzure.stevesrotom.brain.Mechanics
import com.xanzure.stevesrotom.brain.Request
import com.xanzure.stevesrotom.brain.Sheet
import com.xanzure.stevesrotom.brain.SimAction
import com.xanzure.stevesrotom.brain.SimMon
import com.xanzure.stevesrotom.brain.SimSide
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
                    System.getProperty("showdown"), "${firstSeed + w * each}", "$each"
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
            .filter { it.has("before") }.map { load(it.getAsJsonObject("before")) }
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
        val sim = Simulator(load(before)) { n -> (u * n).toInt() }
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
        val theirs = describe(load(after))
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

    // ---- Reading the engine's state -------------------------------------------------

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
        val sheet = Sheet(
            json.text("id"), json.int("level"), json.int("maxHp"), json.ints("baseStats") - "hp", base.map { Mechanics.info(it[0].asString) },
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
        mon.moves = now.map { Mechanics.info(it[0].asString) }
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

    /** What was involved in a turn, to find out what the mismatches have in common. */
    fun tags(case: JsonObject): Set<String> = buildSet {
        case.getAsJsonArray("picks").filterNot { it.isJsonNull }.forEach { if (it.asString[0] != '>') add("move " + it.asString) else add("switching") }
        val sides = case.getAsJsonObject("before").getAsJsonArray("sides").map { it.asJsonObject.getAsJsonArray("mons") }
        val out = case.getAsJsonObject("after").getAsJsonArray("sides").map { it.asJsonObject.getAsJsonArray("mons")[0].asJsonObject.text("id") }.toSet()
        for (mons in sides) mons.map { it.asJsonObject }.forEachIndexed { i, m ->
            if (i == 0 || m.text("id") in out) {
                add("ability " + m.text("ability")); add("item " + m.text("item"))
                m.getAsJsonObject("volatiles").keySet().forEach { add("volatile $it") }
            }
        }
    }
}

@JvmName("turns")
fun turnCheck(args: List<String>) {
    val options = args.chunked(2).associate { (key, value) -> key.removePrefix("--") to value }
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
