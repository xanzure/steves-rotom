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
        val realAttack = 194
        val memory = BattleMemory()
        val view = view()
        advisor(memory).analyse(view)
        val attacker = Estimates.opponent(gyarados, view, Estimates.Build.TYPICAL, "", "", mapOf("atk" to realAttack))
        val hit = Damage.of(fall, attacker, Estimates(view, memory.inference).us)
        memory.observe(BattleEvent.Used("foe", false, fall))
        memory.observe(BattleEvent.Hp("us", true, 175.0 - hit.rolls[8], byMove = true))
        val measured = assertNotNull(memory.inference.measured(gyarados, "atk"))
        assertTrue(realAttack in measured.low..measured.high, "$measured")
        assertTrue(measured.high - measured.low < 60, "$measured")
    }

    @Test
    fun `nothing is measured once the situation has changed`() {
        val memory = BattleMemory()
        advisor(memory).analyse(view())
        memory.observe(BattleEvent.Changed)
        memory.observe(BattleEvent.Used("foe", false, fall))
        memory.observe(BattleEvent.Hp("us", true, 120.0, byMove = true))
        assertEquals(null, memory.inference.measured(gyarados, "atk"))
    }

    @Test
    fun `move order limits their speed from both directions`() {
        val memory = BattleMemory()
        advisor(memory).analyse(view())
        memory.observe(BattleEvent.Used("foe", false, fall))
        memory.observe(BattleEvent.Used("us", true, claw))
        assertEquals(122, memory.inference.speedBound(gyarados)?.atLeast)
        memory.inference.onDecision(view())
        memory.observe(BattleEvent.Used("us", true, claw))
        memory.observe(BattleEvent.Used("foe", false, fall))
        assertEquals(122, memory.inference.speedBound(gyarados)?.atMost)
    }

    @Test
    fun `damage and move order point to the right set`() {
        fun set(attack: Int, speed: Int) = Candidate(mapOf("hp" to 170, "atk" to attack, "def" to 99, "spa" to 80, "spd" to 120, "spe" to speed), "moxie", "")
        val (slow, strong, weak) = listOf(set(200, 60), set(200, 160), set(120, 160))
        val attacker = Estimates(view(), BattleInference()).them(ability = "moxie", item = "", stats = mapOf("atk" to 200))
        val hit = Damage.of(fall, attacker, Estimates(view(), BattleInference()).us)
        val clues = Clues()
        clues.onDecision(view())
        clues.observe(BattleEvent.Used("foe", false, fall))
        clues.observe(BattleEvent.Hp("us", true, garchomp.hp - hit.rolls[8], byMove = true))
        clues.observe(BattleEvent.Used("us", true, claw))
        val odds = clues.odds("foe", gyarados.species, listOf(slow, strong, weak))
        assertEquals(1.0, odds[1])
        assertTrue(odds[0] <= 0.05 && odds[2] <= 0.05, "$odds")
    }

    /** Switch-ins that would faint once scored 0, above survivors with a negative score. */
    @Test
    fun `a switch that would faint never ranks above one that lives`() {
        val frail = garchomp.copy(id = "frail", hp = 1.0)
        val sturdy = garchomp.copy(id = "sturdy", moves = listOf(dance), stats = stats + ("def" to 300) + ("spd" to 300))
        val ranked = advisor().rankSwitches(view().copy(bench = listOf(frail, sturdy)))
        assertEquals(listOf("sturdy", "frail"), ranked.map { it.pokemon.id })
    }

    @Test
    fun `hazards count when switching in`() {
        val flyer = garchomp.copy(id = "flyer", types = listOf("fire", "flying"), hp = 80.0)
        val view = view().copy(bench = listOf(flyer), ourSide = mapOf("stealthrock" to 1))
        assertTrue(!advisor().rankSwitches(view).single().survives)
    }

    @Test
    fun `a possible immunity is part of the estimate`() {
        val quake = MoveInfo("earthquake", "Earthquake", "ground", true, 100.0, 100.0, 0)
        val foe = gyarados.copy(types = listOf("electric"), abilities = listOf("levitate", "static"))
        val estimate = assertNotNull(Estimates(view(foe = foe), BattleInference()).dealt(quake))
        assertEquals(0.0, estimate.minPercent)
        assertTrue(estimate.maxPercent > 50)
    }

    // ---- Following a live battle --------------------------------------------

    private fun BattleTracker.say(key: String, vararg args: BattleTracker.Arg) = read(key, args.toList()) { id -> fall.takeIf { it.id == id } }
    private val us = BattleTracker.Arg("garchomp", "us", true)
    private val them = BattleTracker.Arg("gyarados", "foe", false)

    @Test
    fun `follows weather, hazards and items through the messages`() {
        val t = BattleTracker()
        t.say("battle.weather.raindance.start")
        t.say("battle.sidestart.opponent.spikes"); t.say("battle.sidestart.opponent.spikes")
        t.say("battle.sidestart.ally.reflect"); t.say("battle.sideend.ally.reflect")
        t.say("battle.heal.leftovers", them, BattleTracker.Arg("leftovers"))
        t.say("battle.ability.generic", them, BattleTracker.Arg("intimidate"))
        assertEquals("raindance", t.field.weather)
        assertEquals(mapOf("spikes" to 2), t.theirs.conditions.toMap())
        assertTrue(t.ours.conditions.isEmpty())
        assertEquals("leftovers", t.item("foe"))
        assertEquals("intimidate", t.ability("foe"))
        t.say("battle.enditem.knockoff", them, BattleTracker.Arg("leftovers"), us)
        assertEquals("", t.item("foe"))
    }

    @Test
    fun `remembers what was used, and what a called move does not prove`() {
        val t = BattleTracker()
        fun use(move: String) = t.read("battle.used_move", listOf(them, BattleTracker.Arg(move))) { Mechanics.info(it) }
        t.say("battle.turn", BattleTracker.Arg("1"))
        use("sleeptalk"); use("earthquake")
        assertEquals(mapOf("sleeptalk" to 1), t.notes("foe").used.toMap())
        t.say("battle.damage.item", them, BattleTracker.Arg("rowapberry"))
        assertEquals(null, t.item("foe"))
        // Two turns of Outrage cost one PP, and Protect counts only when it worked.
        t.say("battle.turn", BattleTracker.Arg("2")); use("outrage")
        t.say("battle.turn", BattleTracker.Arg("3")); use("outrage")
        assertEquals(1, t.notes("foe").used["outrage"])
        t.say("battle.turn", BattleTracker.Arg("4")); use("protect"); t.say("battle.singleturn.protect", them)
        assertEquals(1, t.notes("foe").protects)
        t.say("battle.turn", BattleTracker.Arg("5")); use("protect"); t.say("battle.fail")
        assertEquals(0, t.notes("foe").protects)
    }

    /** It once used Protect nine turns running instead of taking a knockout. */
    @Test
    fun `never goes round in circles`() {
        val battle = LiveBattle(java.util.SplittableRandom(1))
        fun stuck(name: String) = battle.stuck(name)
        fun use(name: String) = battle.observe(BattleEvent.Used("us", true, Mechanics.info(name)))
        assertTrue(!stuck("protect"))
        use("protect")
        assertTrue(stuck("protect") && stuck("kingsshield") && !stuck("leechseed"))
        use("leechseed"); use("swordsdance")
        assertTrue(stuck("protect") && stuck("leechseed") && !stuck("earthquake") && !stuck(">scizor"))
        use("earthquake")
        assertTrue(!stuck("protect") && !stuck("leechseed"))
    }

    @Test
    fun `tells a hit from the damage that follows it`() {
        val t = BattleTracker()
        assertEquals(listOf<BattleEvent>(BattleEvent.Used("foe", false, fall)), t.say("battle.used_move_on", them, BattleTracker.Arg("waterfall"), us))
        assertEquals(BattleEvent.Hp("us", true, 100.0, byMove = true), t.hp("us", true, 100.0))
        t.say("status.poison.hurt", us)
        assertEquals(BattleEvent.Hp("us", true, 90.0, byMove = false), t.hp("us", true, 90.0))
        assertEquals(1, t.ours.toxicTurns)
        t.say("battle.switch.self", BattleTracker.Arg("snorlax"))
        assertEquals(0, t.ours.toxicTurns)
    }
}
