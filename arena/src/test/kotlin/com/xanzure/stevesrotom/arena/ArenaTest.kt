package com.xanzure.stevesrotom.arena

import com.xanzure.stevesrotom.brain.TypeChart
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
            foeMoves += turn.events.count { !it.ours }
            assertTrue(turn.events.filter { it.ours }.all { e -> e.user.first() == turn.active.id.first() })
            assertTrue(turn.events.filter { !it.ours }.all { e -> e.user.first() != turn.active.id.first() })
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
}
