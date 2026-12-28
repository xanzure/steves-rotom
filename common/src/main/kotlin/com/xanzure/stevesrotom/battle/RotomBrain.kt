package com.xanzure.stevesrotom.battle

import com.cobblemon.mod.common.api.battles.model.actor.ActorType
import com.cobblemon.mod.common.api.pokedex.PokedexEntryProgress
import com.cobblemon.mod.common.battles.MoveActionResponse
import com.cobblemon.mod.common.battles.SwitchActionResponse
import com.cobblemon.mod.common.client.CobblemonClient
import com.cobblemon.mod.common.client.battle.ClientBattle
import com.cobblemon.mod.common.client.battle.SingleActionRequest
import com.xanzure.stevesrotom.StevesRotom
import com.xanzure.stevesrotom.brain.BattleTracker
import com.xanzure.stevesrotom.brain.FoeMon
import com.xanzure.stevesrotom.brain.LiveBattle
import com.xanzure.stevesrotom.brain.Mechanics
import com.xanzure.stevesrotom.brain.Mood
import com.xanzure.stevesrotom.client.RotomSettings
import java.util.SplittableRandom
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Runs the search beside the game. Everything about the battle goes through one background
 * thread, in the order it happened, so the game never waits and nothing needs locking.
 */
object RotomBrain {
    /** What it would do now. [name] is a move id, or ">" and a Pokémon's id. */
    class Thought(val name: String, val label: String, val winChance: Double)

    /** Chooses for the player. Off until asked for. */
    @Volatile var autobattle = false
        set(on) { field = on; ticks = 0 }

    /** Why it isn't choosing for the player. */
    enum class Stop(val says: String, val mood: Mood) {
        DOUBLES("I only know one-on-one battles. This one's all you!", Mood.WORRIED),
        PLAYER("I'm sitting this one out. You can let me battle players in Settings.", Mood.NORMAL),
        TURNED_OFF("You asked me to sit these out. This one's yours!", Mood.NORMAL),
        SHINY("It's a shiny! I'm not touching that. Go catch it!", Mood.SURPRISED),
        NEW("You haven't caught this one yet! I'll leave it to you.", Mood.SURPRISED)
    }
    var stop: Stop? = null; private set

    @Volatile var thought: Thought? = null; private set
    @Volatile var thinking = false; private set

    private const val LINES = 5000
    private const val GUESSES = 16
    private const val LIMIT_NANOS = 3_000_000_000L
    /** How long the choice is shown before it is played. */
    private const val PAUSE_TICKS = 20

    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "Steve's Rotom").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    /** Only touched on [worker]. */
    private var live = LiveBattle(SplittableRandom())

    // The rest is only changed on the game's own thread.
    @Volatile private var asked: SingleActionRequest? = null
    private var foe: FoeMon? = null
    private var ticks = 0
    /** The active Pokémon and turn for which a switch was last sent, in case it is refused. */
    private var switchedFrom: Pair<UUID?, Int>? = null

    private fun work(task: () -> Unit) = worker.execute {
        // A battle must never break over advice.
        try { task() } catch (e: Exception) { StevesRotom.LOGGER.warn("Lost track of the battle", e) }
    }

    fun newBattle() {
        asked = null; foe = null; stop = null; thought = null; thinking = false; switchedFrom = null
        work { live = LiveBattle(SplittableRandom()) }
    }

    fun message(key: String, args: List<BattleTracker.Arg>) = work {
        live.tracker.read(key, args) { id -> Mechanics.info(id).takeIf { id in Mechanics.moveIds } }.forEach(live::observe)
    }

    fun hp(mon: String, isOurs: Boolean, left: Double) = work { live.observe(live.tracker.hp(mon, isOurs, left)) }

    /** Called every game tick, whether or not the battle menu is open. */
    fun tick() {
        val battle = CobblemonClient.battle ?: run { if (asked != null || thought != null) newBattle(); return }
        if (battle.spectating) return
        BattleSession.memory()
        BattleSession.foe()?.let { now -> if (now != foe) { foe = now; work { live.sight(now) } } }

        val request = battle.getFirstUnansweredRequest()?.takeIf { battle.mustChoose } ?: return
        stop = reasonToStop(battle)
        // Nobody is listening. Turning something on later in the turn still gets an answer.
        if (!autobattle && !RotomSettings.current.advisor && !RotomSettings.current.numbers) return
        if (request !== asked) { asked = request; ticks = 0; think(request) }
        ticks++
        val choice = thought
        if (autobattle && !thinking && choice != null && ticks >= PAUSE_TICKS && stop == null) play(battle, request, choice.name)
    }

    private fun think(request: SingleActionRequest) {
        thought = null
        val d = BattleSession.decisionFor(request) ?: return
        // Shadow Tag and the like can refuse a switch we had no way of ruling out. Don't ask twice.
        val refused = !d.forced && switchedFrom == request.activePokemon.battlePokemon?.uuid to BattleSession.tracker.turn
        val moves = d.moves.filter { it.usable }.associate { it.move.id to it.move.name }
        val switches = if (refused || d.trapped) emptyMap() else d.bench.associate { ">${it.id}" to "Switch to ${it.name}" }
        val names = moves + switches
        if (names.isEmpty()) return
        thinking = true
        work {
            try {
                val started = System.nanoTime()
                val states = live.positions(d.active, d.moves, d.bench, d.foe, d.foeTeamSize, d.forced, GUESSES)
                val best = live.think(states, LINES, started + LIMIT_NANOS).firstOrNull { it.name in names }
                StevesRotom.LOGGER.debug("Chose {} in {} ms", best?.name, (System.nanoTime() - started) / 1_000_000)
                if (asked === request) thought = best?.let { Thought(it.name, names.getValue(it.name), it.winChance) }
            } finally {
                if (asked === request) thinking = false
            }
        }
    }

    private fun reasonToStop(battle: ClientBattle): Stop? {
        val settings = RotomSettings.current
        if (battle.sides.any { side -> side.activeClientBattlePokemon.count() > 1 }) return Stop.DOUBLES
        val others = battle.sides.flatMap { it.actors }.filterNot(BattleScout::isOurs)
        if (others.any { it.type == ActorType.PLAYER }) return Stop.PLAYER.takeUnless { settings.players }
        val wild = battle.wildActor?.activePokemon?.firstOrNull()?.battlePokemon ?: return Stop.TURNED_OFF.takeUnless { settings.trainers }
        if (settings.stopToCatch) {
            if ("shiny" in wild.state.currentAspects) return Stop.SHINY
            if (battle.knowledge != PokedexEntryProgress.OWNED) return Stop.NEW
        }
        return Stop.TURNED_OFF.takeUnless { settings.wild }
    }

    /** Answers the way Cobblemon's own buttons do. An open menu notices and closes itself. */
    private fun play(battle: ClientBattle, request: SingleActionRequest, name: String) {
        request.response = if (name.startsWith(">")) {
            switchedFrom = request.activePokemon.battlePokemon?.uuid to BattleSession.tracker.turn
            SwitchActionResponse(UUID.fromString(name.drop(1)))
        } else {
            val move = request.moveSet?.moves?.firstOrNull { it.id == name } ?: return
            MoveActionResponse(name, move.target.targetList(request.activePokemon)?.singleOrNull()?.getPNX())
        }
        battle.checkForFinishedChoosing()
    }
}
