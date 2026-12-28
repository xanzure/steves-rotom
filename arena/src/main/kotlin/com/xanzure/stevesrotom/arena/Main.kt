package com.xanzure.stevesrotom.arena

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.sqrt

/** Two games with the same teams and dice, with the teams swapped for the second. */
data class PairResult(
    val seed: Int, val points: Double, val turns: Int, val ties: Int, val rejected: Int,
    /** Time spent deciding and number of decisions, for bot a and then bot b. */
    val nanos: List<Long>, val decisions: List<Int>,
    /** Points from the first and the second game. A steady gap would mean something favours one seating. */
    val each: List<Double>,
    /** The styles of a's and b's team in the first game. The second swaps them. */
    val styles: List<String> = listOf("", "")
)

/** Plays [pairs] pairs of games between two bots and returns one row per pair. */
fun playMatch(a: String, b: String, pairs: Int, firstSeed: Int, workers: Int): List<PairResult> {
    val botA = bot(a)
    val botB = bot(b)
    val next = AtomicInteger(firstSeed)
    val rows = ConcurrentLinkedQueue<PairResult>()
    val failure = ConcurrentLinkedQueue<Throwable>()
    (1..workers).map {
        thread {
            runCatching {
                Showdown().use { engine ->
                    while (failure.isEmpty()) {
                        val seed = next.getAndIncrement()
                        if (seed >= firstSeed + pairs) break
                        val games = listOf(false, true).map { swap ->
                            val players = listOf(botA(engine.dex, seed * 2), botB(engine.dex, seed * 2 + 1))
                            try {
                                engine.play(seed, swap, players[0], players[1]).also {
                                    // Slow games are reported one by one, so that a match cut short still says something.
                                    if (players.any { it is HaikuBot }) System.err.println("game seed=$seed swap=$swap winner=${it.winner} turns=${it.turns}")
                                }
                            } finally {
                                players.forEach { (it as? AutoCloseable)?.close() }
                            }
                        }
                        val each = games.map { if (it.winner == "p1") 1.0 else if (it.winner == "") 0.5 else 0.0 }
                        rows += PairResult(
                            seed, each.average(),
                            games.sumOf { it.turns }, games.count { it.winner == "" }, games.sumOf { it.rejected },
                            List(2) { side -> games.sumOf { it.nanos[side] } }, List(2) { side -> games.sumOf { it.decisions[side] } }, each, games[0].styles
                        )
                    }
                }
            }.onFailure { failure += it }
        }
    }.forEach { it.join() }
    failure.firstOrNull()?.let { throw it }
    return rows.sortedBy { it.seed }
}

fun main(args: Array<String>) {
    if (args.firstOrNull() == "check") return mechanicsCheck(args.drop(1).toTypedArray())
    if (args.firstOrNull() == "turns") return turnCheck(args.drop(1))
    if (args.firstOrNull() == "guesses") {
        val options = args.drop(1).chunked(2).associate { (key, value) -> key.removePrefix("--") to value.toInt() }
        val cases = options["cases"] ?: 2000
        val wrong = GuessCheck.run(cases, options["seed"] ?: 1)
        wrong.take(5).forEach(::println)
        return println("$cases situations, ${wrong.size} guesses that differ")
    }
    if (args.firstOrNull() == "positions") {
        val options = args.drop(1).chunked(2).associate { (key, value) -> key.removePrefix("--") to value }
        realTeams = options["teams"]
        return PositionCheck.run(options["games"]?.toInt() ?: 100, options["seed"]?.toInt() ?: 1)
    }
    if (args.firstOrNull() == "audit") return audit(args.drop(1))
    val options = args.toList().chunked(2).associate { (key, value) -> key.removePrefix("--") to value }
    val games = options["games"]?.toInt() ?: 1000
    val seed = options["seed"]?.toInt() ?: 1
    val workers = options["workers"]?.toInt() ?: (Runtime.getRuntime().availableProcessors() - 2).coerceAtLeast(1)
    options["iterations"]?.let { searchIterations = it.toInt() }
    options["depth"]?.let { searchDepth = it.toInt() }
    realTeams = options["teams"]
    val matches = if ("a" in options || "b" in options) {
        listOf((options["a"] ?: "advisor") to (options["b"] ?: "maxdamage"))
    } else {
        listOf("maxdamage" to "random", "advisor" to "random", "advisor" to "maxdamage")
    }

    println("6v6 singles, $games games per match, seeds from $seed")
    for ((a, b) in matches) {
        val started = System.nanoTime()
        val rows = playMatch(a, b, games / 2, seed, workers)
        val n = rows.size
        val mean = rows.sumOf { it.points } / n
        // Games in a pair share teams, so the pair is the independent sample, not the game.
        val spread = sqrt(rows.sumOf { (it.points - mean) * (it.points - mean) } / (n - 1).coerceAtLeast(1))
        val margin = 1.96 * spread / sqrt(n.toDouble())
        val (msA, msB) = List(2) { side -> rows.sumOf { it.nanos[side] } / 1e6 / rows.sumOf { it.decisions[side] } }
        println(
            "%-10s vs %-10s %5.1f%% wins  (95%%: %.1f to %.1f)  %.1f turns/game  %d ties  %d rejected  %.0fs  %.2f / %.2f ms/decision  first/swapped %.0f%% / %.0f%%".format(
                a, b, mean * 100, (mean - margin) * 100, (mean + margin) * 100,
                rows.sumOf { it.turns } / (2.0 * n), rows.sumOf { it.ties }, rows.sumOf { it.rejected },
                (System.nanoTime() - started) / 1e9, msA, msB, rows.sumOf { it.each[0] } * 100 / n, rows.sumOf { it.each[1] } * 100 / n
            )
        )
        if (realTeams != null) printStyles(rows)
    }
    if (HaikuBot.decisions.get() > 0) println("Haiku made ${HaikuBot.decisions.get()} choices, with ${HaikuBot.unreadable.get()} unreadable answers asked again")
}

/** How bot a did when it played each style, and when it faced each style. */
private fun printStyles(rows: List<PairResult>) {
    // Each pair is two games: a with the first team, then a with the second.
    val games = rows.flatMap { r -> listOf(Triple(r.styles[0], r.styles[1], r.each[0]), Triple(r.styles[1], r.styles[0], r.each[1])) }
    fun List<Triple<String, String, Double>>.show() = if (isEmpty()) "-" else "%5.1f%% ±%-4.1f".format(map { it.third }.average() * 100, 98 / sqrt(size.toDouble()))
    println("    %-13s %6s  %-13s %-13s".format("style", "games", "playing it", "facing it"))
    for (style in games.map { it.first }.distinct().sorted()) {
        val (own, foe) = games.filter { it.first == style } to games.filter { it.second == style }
        println("    %-13s %6d  %-13s %-13s".format(style, own.size, own.show(), foe.show()))
    }
}
