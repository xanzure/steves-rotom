package com.xanzure.stevesrotom.arena

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.xanzure.stevesrotom.brain.BattleEvent
import com.xanzure.stevesrotom.brain.MoveInfo
import com.xanzure.stevesrotom.brain.OwnMon
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Claude Haiku playing the way a person would: it reads the battle as text and picks from the
 * same buttons. It is a stand-in for a human opponent, not a measurement of one.
 *
 * Each battle is one conversation with the `claude` command line tool, so it remembers earlier
 * turns. It gets only what [Turn] holds, and no damage numbers from us. If the tool fails, for
 * example at a usage limit, the match stops rather than letting something else play on.
 */
class HaikuBot : Bot, AutoCloseable {
    private val game = games.incrementAndGet()
    private val log = File("build/haiku").apply { mkdirs() }.resolve("${ProcessHandle.current().pid()}-$game.txt").printWriter()
    private val process = ProcessBuilder(
        "claude", "-p", "--model", MODEL, "--effort", "low", "--system-prompt", PROMPT, "--tools", "", "--strict-mcp-config",
        "--setting-sources", "", "--disable-slash-commands", "--no-session-persistence",
        "--input-format", "stream-json", "--output-format", "stream-json", "--verbose"
    ).directory(emptyFolder).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    private val input = process.outputStream.bufferedWriter()
    private val output = process.inputStream.bufferedReader()

    private val names = mutableMapOf<String, String>()
    /** Opponents seen so far, as last seen. */
    private val foes = linkedMapOf<String, String>()
    private val foeMoves = mutableMapOf<String, MutableSet<String>>()

    override fun choose(turn: Turn): String {
        val legal = turn.legal
        if (legal.isEmpty()) return "default"
        val screen = describe(turn, legal)
        if (legal.size == 1) return legal.single()
        var answer = ask(screen)
        repeat(2) {
            pick(answer, legal)?.let { decisions.incrementAndGet(); return it }
            unreadable.incrementAndGet()
            answer = ask("That wasn't one of the options. End with a line like \"CHOICE: 1\", using a number from 1 to ${legal.size}.")
        }
        return pick(answer, legal) ?: error("Haiku gave no usable answer three times: $answer")
    }

    private fun pick(answer: String, legal: List<String>): String? =
        CHOICE.findAll(answer).lastOrNull()?.let { legal.getOrNull(it.groupValues[1].toInt() - 1) }

    private fun ask(text: String): String {
        val content = JsonObject().apply { addProperty("role", "user"); addProperty("content", text) }
        input.write(JsonObject().apply { addProperty("type", "user"); add("message", content) }.toString() + "\n")
        input.flush()
        while (true) {
            val line = output.readLine() ?: error("The claude tool stopped")
            val message = JsonParser.parseString(line).asJsonObject
            if (message["type"].asString != "result") continue
            val answer = message["result"]?.asString ?: ""
            check(!message["is_error"].asBoolean) { "The claude tool failed: $answer" }
            log.println("$text\n\n>>> $answer\n"); log.flush()
            return answer
        }
    }

    private fun describe(turn: Turn, legal: List<String>): String = buildString {
        (turn.bench + turn.active).forEach { names[it.id] = it.name }
        turn.foe?.let { names[it.id] = it.name }
        val happened = turn.events.mapNotNull { event ->
            when (event) {
                is BattleEvent.Used -> {
                    if (!event.ours) foeMoves.getOrPut(event.user) { linkedSetOf() } += event.move.name
                    "${who(event.user, event.ours)} used ${event.move.name}."
                }
                is BattleEvent.Hp -> "${who(event.target, event.ours)} is at ${event.left.toInt()}${if (event.ours) " HP" else "%"}."
                BattleEvent.Crit -> "A critical hit!"
                else -> null
            }
        }
        if (happened.isNotEmpty()) appendLine("Since your last choice: " + happened.joinToString(" ")).appendLine()

        val foe = turn.foe
        if (foe == null) appendLine("The opponent's Pokémon has fainted.") else {
            val facts = listOfNotNull(
                "${foe.name} (${foe.types.joinToString("/")}, level ${foe.level})", "${foe.hpPercent.toInt()}% HP", foe.status, boosts(foe.boosts),
                foe.abilities.singleOrNull()?.let { "ability $it" }, foe.item?.let { if (it == "") "no item" else "item $it" },
                foe.volatiles.joinToString(", ").ifEmpty { null }, foeMoves[foe.id]?.let { "moves seen: ${it.joinToString(", ")}" }
            ).joinToString("; ")
            foes[foe.id] = facts
            appendLine("Opponent's Pokémon out now: $facts")
        }
        val others = foes.filterKeys { it != foe?.id }.values
        if (others.isNotEmpty()) appendLine("Opponent's others, as last seen: " + others.joinToString(" | "))
        turn.view?.let { view ->
            appendLine("Opponent has ${turn.foeTeamSize - view.theirFainted} of ${turn.foeTeamSize} Pokémon left.")
            val field = listOf(view.field.weather, view.field.terrain).filter { it.isNotEmpty() } + view.field.rooms
            if (field.isNotEmpty()) appendLine("Field: ${field.joinToString()}")
            if (view.ourSide.isNotEmpty()) appendLine("On your side: ${layers(view.ourSide)}")
            if (view.theirSide.isNotEmpty()) appendLine("On their side: ${layers(view.theirSide)}")
        }
        appendLine(if (turn.forced) "You must send in a Pokémon." else "Your Pokémon out now: ${own(turn.active)}")
        appendLine().appendLine("Options:")
        val bench = turn.switches.entries.associate { (id, slot) -> "switch $slot" to turn.bench.find { it.id == id } }
        legal.forEachIndexed { i, choice ->
            val text = if (choice.startsWith("move")) {
                val slot = turn.moves[choice.substringAfter(' ').toInt() - 1]
                "Use ${move(slot.move)}, ${slot.pp} PP left"
            } else bench[choice]?.let { "Switch to ${own(it)}; moves: ${it.moves.joinToString { m -> move(m) }}" } ?: "Pick the Pokémon in slot ${choice.substringAfter(' ')}"
            appendLine("${i + 1}. $text")
        }
    }

    private fun who(id: String, ours: Boolean) = (if (ours) "Your " else "Their ") + (names[id] ?: "Pokémon")
    private fun layers(side: Map<String, Int>) = side.entries.joinToString { if (it.value > 1) "${it.key} x${it.value}" else it.key }
    private fun boosts(stages: Map<String, Int>) =
        stages.filterValues { it != 0 }.entries.joinToString { "${it.key} %+d".format(it.value) }.ifEmpty { null }

    private fun own(mon: OwnMon) = listOfNotNull(
        "${mon.name} (${mon.types.joinToString("/")}, level ${mon.level})", "${mon.hp.toInt()}/${mon.maxHp} HP", mon.status, boosts(mon.boosts),
        "ability ${mon.ability}", mon.item.ifEmpty { null }?.let { "item $it" }, mon.volatiles.joinToString(", ").ifEmpty { null },
        "stats " + mon.stats.filterKeys { it != "hp" }.entries.joinToString(" ") { "${it.key} ${it.value}" }
    ).joinToString("; ")

    private fun move(m: MoveInfo): String {
        val kind = if (m.status) "status" else "${if (m.physical) "physical" else "special"}, ${if (m.power > 0) "power ${m.power.toInt()}" else "power varies"}"
        return "${m.name} (${m.type}, $kind${if (m.accuracy > 0) ", ${m.accuracy.toInt()}% accurate" else ""})"
    }

    override fun close() {
        runCatching { input.close() }
        log.close()
        process.destroy()
    }

    companion object {
        const val MODEL = "claude-haiku-5-5"
        val decisions = AtomicInteger()
        /** Answers that named no option and had to be asked for again. */
        val unreadable = AtomicInteger()
        private val games = AtomicInteger()
        private val CHOICE = Regex("""CHOICE:\W*(\d{1,2})""", RegexOption.IGNORE_CASE)
        /** Somewhere without a CLAUDE.md or project files, so that it knows nothing about this bot. */
        private val emptyFolder = kotlin.io.path.createTempDirectory("haiku").toFile().apply { deleteOnExit() }
        private const val PROMPT =
            "You are a regular person who has played Pokémon for years and is now in a 6v6 singles battle online. You know type matchups, " +
                "common moves and the usual tricks, and you want to win. Each turn you see what is on your screen and pick one option. " +
                "Both players choose at the same time, and switching uses up your turn. There is no Terastallizing, Mega Evolution or Dynamax. " +
                "Think it over in one to three short sentences, the way a player would, then end with a line like \"CHOICE: 2\"."
    }
}
