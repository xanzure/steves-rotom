package com.xanzure.stevesrotom.brain

import kotlin.test.Test
import kotlin.test.assertEquals

class RotomWordsTest {
    private fun advice(kills: Boolean, survives: Boolean) = BattleAdvisor.Advice(
        listOf(BattleAdvisor.Assessment(MoveSlot(Mechanics.info("earthquake"), 10, true), BattleAdvisor.Kind.DAMAGE, 2.0, null, 0.0, killsNow = kills)),
        emptyList(), null, null, "", null, null, false, survives, false, "Garchomp", 100.0, 100.0, emptyMap(), "Gliscor", 50.0, 100.0, emptyMap(), 0, emptyList(), null, null, null, emptyList(), null, null, 0.0)
    private fun say(name: String, label: String, odds: Double, kills: Boolean = false, survives: Boolean = true, toCatch: Boolean = false) =
        RotomWords.advise(name, label, odds, advice(kills, survives), toCatch)

    @Test fun `says what to do and why`() {
        assertEquals(Line("Go for Earthquake! It should knock out Gliscor. We're looking good!", Mood.LAUGH), say("earthquake", "Earthquake", 0.9, kills = true))
        assertEquals(Line("Go for Earthquake! It's super effective. Careful, Garchomp might not last the turn.", Mood.WORRIED), say("earthquake", "Earthquake", 0.9, survives = false))
        assertEquals(Line("I'd switch to Scizor. Gliscor could take out Garchomp here.", Mood.WORRIED), say(">1", "Switch to Scizor", 0.5, survives = false))
        assertEquals(Mood.SURPRISED, say("earthquake", "Earthquake", 0.9, kills = true, toCatch = true).mood)
        assertEquals("I'd send out Scizor next.", RotomWords.sendOut("Switch to Scizor").text)
        assertEquals("Switching to Scizor!", RotomWords.play(">1", "Switch to Scizor").text)
    }
}
