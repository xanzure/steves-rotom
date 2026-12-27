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
    val each: List<Double>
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
                            List(2) { side -> games.sumOf { it.nanos[side] } }, List(2) { side -> games.sumOf { it.decisions[side] } }, each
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
    if (args.firstOrNull() == "audit") return audit(args.drop(1))
    val options = args.toList().chunked(2).associate { (key, value) -> key.removePrefix("--") to value }
    val games = options["games"]?.toInt() ?: 1000
    val seed = options["seed"]?.toInt() ?: 1
    val workers = options["workers"]?.toInt() ?: (Runtime.getRuntime().availableProcessors() - 2).coerceAtLeast(1)
    options["iterations"]?.let { searchIterations = it.toInt() }
    options["depth"]?.let { searchDepth = it.toInt() }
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
    }
    if (HaikuBot.decisions.get() > 0) println("Haiku made ${HaikuBot.decisions.get()} choices, with ${HaikuBot.unreadable.get()} unreadable answers asked again")
}
