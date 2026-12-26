package com.xanzure.stevesrotom.brain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BrainTest {
    private val claw = MoveInfo("dragonclaw", "Dragon Claw", "dragon", true, 80.0, 100.0, 0)
    private val dance = MoveInfo("swordsdance", "Swords Dance", "normal", false, 0.0, -1.0, 0)
    private val fall = MoveInfo("waterfall", "Waterfall", "water", true, 80.0, 100.0, 0)
    private val stats = mapOf("hp" to 175, "atk" to 150, "def" to 115, "spa" to 100, "spd" to 105, "spe" to 122)
    private val garchomp = OwnMon("us", "Garchomp", listOf("dragon", "ground"), 50, 175.0, 175, stats, null, emptyMap(), listOf(claw, dance))
    private val gyarados = FoeMon(
        "foe", "Gyarados", listOf("water", "flying"), 50,
        mapOf("hp" to 95, "atk" to 125, "def" to 79, "spa" to 60, "spd" to 100, "spe" to 81), 100.0, null, emptyMap()
    )

    private fun view(us: OwnMon = garchomp, foe: FoeMon = gyarados) =
        BattleView(us, us.moves.map { MoveSlot(it, 10, false) }, emptyList(), foe, 1)

    private fun advisor(memory: BattleMemory = BattleMemory()) = BattleAdvisor(MoveDex(listOf(claw, dance, fall)), memory)

    /** Opponents at full health were once read as nearly dead, so everything "killed". */
    @Test
    fun `a healthy opponent is not a knockout`() {
        val advice = advisor().analyse(view())
        assertTrue(advice.assessments.none { it.killsNow })
    }

    @Test
    fun `an almost fainted opponent is`() {
        val advice = advisor().analyse(view(foe = gyarados.copy(hpPercent = 5.0)))
        assertEquals("dragonclaw", advice.bestMoveId)
        assertTrue(advice.assessments.first { it.move.id == "dragonclaw" }.killsNow)
    }

    @Test
    fun `damage taken reveals the attack stat that caused it`() {
        val realAttack = 194.0
        val memory = BattleMemory()
        val advisor = advisor(memory)
        advisor.analyse(view())
        memory.observeMove(fall, "foe", ours = false, ourSpeed = null)
        // Neutral, same-type, average roll.
        val inner = kotlin.math.floor(22.0 * 80 * realAttack / 115)
        val damage = (kotlin.math.floor(inner / 50) + 2) * 1.5 * 0.92
        advisor.analyse(view(us = garchomp.copy(hp = 175 - damage)))
        val measured = assertNotNull(memory.inference.measuredFor(gyarados).first)
        assertTrue(realAttack.toInt() in measured.low..measured.high, "$measured")
    }

    /** Moves with a target were once read as "Ice Punch on Garchomp" and thrown away. */
    @Test
    fun `reads the move from the battle log with and without a target`() {
        val parser = UsedMoveParser(listOf("%1\$s used %2\$s!", "%1\$s used %2\$s on %3\$s!"))
        assertEquals(UsedMoveParser.UsedMove("Weavile", "Ice Punch"), parser.parse("Weavile used Ice Punch on Steve's Garchomp!"))
        assertEquals(UsedMoveParser.UsedMove("Weavile", "Swords Dance"), parser.parse("Weavile used Swords Dance!"))
        assertEquals(null, parser.parse("It's super effective!"))
    }
}
