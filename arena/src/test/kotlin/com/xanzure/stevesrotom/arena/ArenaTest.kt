package com.xanzure.stevesrotom.arena

import com.xanzure.stevesrotom.brain.BattleEvent
import com.xanzure.stevesrotom.brain.TypeChart
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ArenaTest {

    @Test
    fun `the same seed plays the same battle`() = Showdown().use { engine ->
        fun game() = engine.play(42, false, AdvisorBot(engine.dex), RandomBot(1))
        val first = game()
        assertTrue(first.choices.size > 10)
        assertEquals(first, game())
    }

    @Test
    fun `our type chart matches the engine`() = Showdown().use { engine ->
        val multiplier = mapOf(0 to 1.0, 1 to 2.0, 2 to 0.5, 3 to 0.0)
        for (attacker in TypeChart.types()) for (defender in TypeChart.types()) {
            val code = engine.typeChart.getValue(defender).getValue(attacker.replaceFirstChar(Char::uppercase))
            assertEquals(multiplier[code], TypeChart.against(attacker, listOf(defender)), "$attacker into $defender")
        }
    }

    @Test
    fun `bots are only ever shown and only ever make legal moves`() = Showdown().use { engine ->
        var foeMoves = 0
        var foeSeen = 0
        fun watched(bot: Bot) = Bot { turn ->
            if (turn.foe != null) foeSeen++
            foeMoves += turn.events.count { it is BattleEvent.Used && !it.ours }
            assertTrue(turn.events.filterIsInstance<BattleEvent.Used>().filter { it.ours }.all { e -> e.user.first() == turn.active.id.first() })
            assertTrue(turn.events.filterIsInstance<BattleEvent.Used>().filter { !it.ours }.all { e -> e.user.first() != turn.active.id.first() })
            bot.choose(turn).also { choice -> if (turn.legal.isNotEmpty()) assertTrue(choice in turn.legal, "$choice of ${turn.legal}") }
        }
        for (seed in 1..20) engine.play(seed, seed % 2 == 0, watched(AdvisorBot(engine.dex)), watched(MaxDamageBot()))
        assertTrue(foeSeen > 200)
        assertTrue(foeMoves > 200)
    }

    @Test
    fun `a bot playing itself comes out even`() {
        val rows = playMatch("maxdamage", "maxdamage", pairs = 100, firstSeed = 1, workers = 2)
        // With identical players, swapping teams must turn most wins into losses.
        assertTrue(rows.sumOf { it.points } / rows.size in 0.42..0.58)
    }

    /** Illusion and speed ties are skipped. */
    @Test
    fun `the brain guesses exactly what guess js does`() {
        org.junit.jupiter.api.Assumptions.assumeTrue(java.io.File(System.getProperty("worker")).resolve("../../../../teams/stats.json").normalize().exists(), "needs stats.js to have run")
        assertEquals(emptyList<String>(), GuessCheck.run(cases = 300, seed = 5))
    }

    @Test
    fun `whole turns play out as in the engine`() {
        val report = TurnCheck.run(firstSeed = 90_001, battles = 60, workers = 4)
        assertTrue(report.broken.isEmpty(), report.broken.firstOrNull())
        assertTrue(report.turns > 2_000)
        assertTrue(report.mismatches.size <= report.turns / 200, "${report.mismatches.size} of ${report.turns}: ${report.mismatches.take(5).map { it.what }}")
    }

    /** The few that remain are rare moves at tiny numbers; see MechanicsCheck for how situations are made. */
    @Test
    fun `our calculations match the engine`() {
        val report = MechanicsCheck.run(firstSeed = 1, count = 12_000, workers = 4)
        assertTrue(report.broken.isEmpty(), report.broken.firstOrNull())
        assertTrue(report.damaging > 9_000)
        assertTrue(report.mismatches.size <= 12, report.mismatches.groupingBy { it.what }.eachCount().toString())
    }

    @Test
    fun `the shipped move data is what the engine says`() {
        val fresh = File.createTempFile("mechanics", ".tsv")
        val script = File(System.getProperty("worker")).resolveSibling("export-data.js").path
        ProcessBuilder("node", script, System.getProperty("showdown"), fresh.path).inheritIO().start().waitFor()
        val shipped = TypeChart::class.java.getResource("/stevesrotom/mechanics.tsv")!!.readText()
        assertEquals(fresh.readText(), shipped, "Run ./gradlew :arena:exportMechanics")
        fresh.delete()
    }

    @Test
    fun `abilities and items are read correctly from messages`() = Showdown().use { engine ->
        assertEquals(0, (1..60).sumOf { engine.play(it, false, MaxDamageBot(), MaxDamageBot()).misread })
    }

    /** Among them: what the opponent hides must not change what the search picks. */
    @Test
    fun `the search and set guesser pass their own tests`() {
        val tests = File("src/test/js").listFiles { f -> f.name.endsWith(".test.js") }!!.map { it.path }
        assertTrue(tests.isNotEmpty())
        val run = ProcessBuilder(listOf("node", "--test") + tests).redirectErrorStream(true)
            .apply { environment()["SHOWDOWN"] = System.getProperty("showdown") }.start()
        val output = run.inputStream.bufferedReader().readText()
        assertEquals(0, run.waitFor(), output)
    }
}
