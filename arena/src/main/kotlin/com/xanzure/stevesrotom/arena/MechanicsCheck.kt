package com.xanzure.stevesrotom.arena

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.xanzure.stevesrotom.brain.BattleMath
import com.xanzure.stevesrotom.brain.BattleView
import com.xanzure.stevesrotom.brain.Damage
import com.xanzure.stevesrotom.brain.EndOfTurn
import com.xanzure.stevesrotom.brain.Field
import com.xanzure.stevesrotom.brain.Fighter
import com.xanzure.stevesrotom.brain.Healing
import com.xanzure.stevesrotom.brain.Mechanics
import com.xanzure.stevesrotom.brain.FoeMon
import com.xanzure.stevesrotom.brain.MoveEffects
import com.xanzure.stevesrotom.brain.MoveInfo
import com.xanzure.stevesrotom.brain.OwnMon
import com.xanzure.stevesrotom.brain.Speed
import com.xanzure.stevesrotom.brain.TurnFacts
import java.io.File
import kotlin.concurrent.thread

/** Compares the brain's calculations with what the real engine does in random situations. */
object MechanicsCheck {

    class Mismatch(val what: String, val case: String, val detail: String)
    class Report(val cases: Int, val damaging: Int, val broken: List<String>, val mismatches: List<Mismatch>)

    fun moveInfo(id: String): MoveInfo {
        val e = Mechanics.move(id)
        return MoveInfo(id, id, e["type"] ?: "normal", e["cat"] == "physical", (e["bp"] ?: "0").toDouble(), (e["acc"] ?: "-1").toDouble(), e.int("pri"))
    }

    private class Ailment(val move: String, val guard: String?, val landed: Boolean)
    private class Build(
        val base: Map<String, Int>, val ivs: Map<String, Int>, val evs: Map<String, Int>, val plus: String, val minus: String,
        val stats: Map<String, Int>, val hiddenPower: String
    )
    private class Heal(val move: String, val before: Int, val after: Int)
    private class Case(
        val seed: Int, val error: String?, val move: String, val moveType: String, val crit: Boolean, val turn: TurnFacts,
        val user: Fighter, val target: Fighter, val field: Field, val speeds: List<Int>,
        val afterTurn: List<Int>?, val rolls: List<Double>?, val priority: Int,
        val hazards: Map<String, Int>, val afterEntry: Int, val heal: Heal, val ailment: Ailment, val build: Build, val dealt: Int, val hpAfterMove: Int
    )

    fun run(firstSeed: Int, count: Int, workers: Int): Report {
        val broken = java.util.Collections.synchronizedList(mutableListOf<String>())
        val bad = java.util.Collections.synchronizedList(mutableListOf<Mismatch>())
        val damaging = java.util.concurrent.atomic.AtomicInteger()
        val each = count / workers
        (0 until workers).map { w ->
            thread {
                val process = ProcessBuilder(
                    "node", File(System.getProperty("worker")).resolveSibling("mechanics-cases.js").path,
                    System.getProperty("showdown"), "${firstSeed + w * each}", "$each"
                ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
                process.inputStream.bufferedReader().forEachLine { line ->
                    val json = JsonParser.parseString(line).asJsonObject
                    if (json.has("error")) broken += line
                    else {
                        // Gson skips constructors, so fill in what a real caller always has.
                        json.getAsJsonObject("user").run { add("originalTypes", get("types")) }
                        json.getAsJsonObject("target").run { add("originalTypes", get("types")) }
                        val case = GSON.fromJson(json, Case::class.java)
                        if (case.rolls != null) damaging.incrementAndGet()
                        runCatching { bad += compare(case, line) }.onFailure { bad += Mismatch("crash", line, it.stackTraceToString().take(300)) }
                    }
                }
            }
        }.forEach { it.join() }
        return Report(each * workers, damaging.get(), broken, bad)
    }

    private fun compare(c: Case, line: String): List<Mismatch> = buildList {
        val move = moveInfo(c.move).let { if (c.move == "hiddenpower") it.copy(type = c.moveType) else it }
        if (c.move !in Damage.UNPREDICTABLE && c.move !in SPECIAL_TIMING) {
            val ours = Damage.of(move, c.user, c.target, c.field, c.turn, c.crit)
            val theirs = c.rolls?.map { it.toInt() }
            val mine = if (ours.blocked != null) null else ours.rolls.toList()
            // A move that "hits" for zero and one that never connects are the same to us.
            if (mine != theirs && !(mine == null && theirs!!.all { it == 0 })) {
                add(Mismatch("damage", line, "ours ${ours.blocked ?: mine} engine $theirs"))
            }
        }
        val entering = c.user.copy(side = c.user.side + c.hazards)
        val entry = c.user.hp - Healing.entryHazards(entering, c.field)
        if (entry != c.afterEntry) add(Mismatch("entry hazards", line, "ours $entry engine ${c.afterEntry} from ${c.user.hp} ${c.hazards}"))
        if (c.dealt > 0 && c.target.ability !in HURTS_ATTACKER && c.target.item !in HURTS_ATTACKER && !Mechanics.item(c.user.item).has("berry")) {
            val own = (c.user.hp + Healing.fromAttacking(move, c.user, c.target, c.field, c.dealt)).coerceIn(0, c.user.maxHp)
            if (own != c.hpAfterMove && !move.data.has("selfKo")) add(Mismatch("recoil and drain", line, "ours $own engine ${c.hpAfterMove} from ${c.user.hp}/${c.user.maxHp}, dealt ${c.dealt}"))
        }
        val stats = c.build.base.mapValues { (id, base) ->
            val nature = 100 + (if (id == c.build.plus) 10 else 0) - (if (id == c.build.minus) 10 else 0)
            BattleMath.statFrom(base, c.user.level, c.build.ivs.getValue(id), c.build.evs.getValue(id), nature, id == "hp")
        }
        if (stats != c.build.stats) add(Mismatch("stats", line, "ours $stats engine ${c.build.stats}"))
        val hidden = BattleMath.hiddenPowerType(c.build.ivs)
        if (hidden != c.build.hiddenPower) add(Mismatch("hidden power", line, "ours $hidden engine ${c.build.hiddenPower}"))
        val status = moveInfo(c.ailment.move)
        val tag = MoveEffects.of(status.id).tags.first { it in MoveEffects.STATUS_TAGS }
        val lands = MoveEffects.statusCanApply(tag, status, publicView(c))
        // Yawn takes hold even where the sleep that follows cannot, and we only care about the sleep.
        if (lands != c.ailment.landed && !(status.id == "yawn" && !lands) &&
            // The test uses the move directly, without the priority step that makes Dark types immune.
            !(c.user.ability == "prankster" && "dark" in c.target.types)) add(Mismatch("status moves", line, "${status.id} ours $lands engine ${c.ailment.landed}"))
        val healed = (c.user.hp + Healing.restored(moveInfo(c.heal.move), c.user, c.target, c.field)).coerceIn(0, c.user.maxHp)
        if (healed != c.heal.after) add(Mismatch("healing", line, "${c.heal.move}: ours $healed engine ${c.heal.after} from ${c.user.hp}/${c.user.maxHp}"))
        val priority = Damage.priority(move, c.user, c.field)
        if (priority != c.priority) add(Mismatch("priority", line, "ours $priority engine ${c.priority}"))
        val speeds = listOf(Speed.of(c.user, c.target, c.field), Speed.of(c.target, c.user, c.field))
        // With paralysis the engine rounds in a random order, so a point either way is right.
        val slack = listOf(c.user, c.target).map { if (it.status == "par") 2 else 0 }
        if (speeds.indices.any { kotlin.math.abs(speeds[it] - c.speeds[it]) > slack[it] }) add(Mismatch("speed", line, "ours $speeds engine ${c.speeds}"))
        // Speed ties are settled by a coin flip.
        if (c.afterTurn != null && c.speeds[0] != c.speeds[1]) {
            val after = EndOfTurn.hpAfter(c.user, c.target, c.field).toList()
            if (after != c.afterTurn) add(Mismatch("end of turn", line, "ours $after engine ${c.afterTurn} from ${c.user.hp}, ${c.target.hp}"))
        }
    }

    /** The same situation as a player would see it, with the target's ability and item revealed. */
    private fun publicView(c: Case): BattleView {
        val u = c.user
        val t = c.target
        val us = OwnMon(
            "us", "us", u.types, u.level, u.hp.toDouble(), u.maxHp, u.stats, null, u.boosts, emptyList(),
            u.species, u.ability, u.item, u.volatiles, u.weightKg
        )
        val them = FoeMon(
            "them", "them", t.types, t.level, emptyMap(), 100.0, null, t.boosts, t.species, listOf(t.ability), t.item, t.volatiles, t.weightKg
        )
        return BattleView(us, emptyList(), emptyList(), them, null, c.field, u.side, t.side + listOfNotNull(c.ailment.guard).associateWith { 1 })
    }

    /** Damage lands on a later turn, or only after something this test does not set up. */
    private val SPECIAL_TIMING = setOf("futuresight", "doomdesire", "lastresort", "spitup", "upperhand", "focuspunch", "shelltrap")

    /** These hurt the attacker on contact, which is a separate rule from recoil. */
    private val HURTS_ATTACKER = setOf("roughskin", "ironbarbs", "aftermath", "innardsout", "rockyhelmet", "jabocaberry", "rowapberry")

    private val GSON = Gson()
}

@JvmName("check")
fun mechanicsCheck(args: Array<String>) {
    val options = args.toList().chunked(2).associate { (key, value) -> key.removePrefix("--") to value }
    val report = MechanicsCheck.run(options["seed"]?.toInt() ?: 1, options["cases"]?.toInt() ?: 20000, options["workers"]?.toInt() ?: 6)
    println("${report.cases} situations, ${report.damaging} dealt damage, ${report.broken.size} the engine could not run")
    report.broken.take(3).forEach { println("  $it") }
    val show = options["show"]?.toInt() ?: 3
    for ((what, list) in report.mismatches.groupBy { it.what }) {
        println("$what: ${list.size} mismatches")
        list.take(show).forEach { println("  ${it.detail}\n    ${it.case}") }
    }
    options["dump"]?.let { File(it).writeText(report.mismatches.joinToString("\n") { m -> m.what + "\t" + m.detail + "\t" + m.case }) }
}
