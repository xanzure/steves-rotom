package com.xanzure.stevesrotom.arena

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.sqrt

/** Two games with the same teams and dice, with the teams swapped for the second. */
data class PairResult(
    val seed: Int, val points: Double, val turns: Int, val ties: Int, val rejected: Int,
    /** Time spent deciding and number of decisions, for bot a and then bot b. */
    val nanos: List<Long>, val decisions: List<Int>
)

/** Plays [pairs] pairs of games between two bots and returns one row per pair. */
fun playMatch(a: String, b: String, pairs: Int, firstSeed: Int, workers: Int): List<PairResult> {
    val botA = BOTS[a] ?: error("No bot called '$a'. Choose from ${BOTS.keys}")
    val botB = BOTS[b] ?: error("No bot called '$b'. Choose from ${BOTS.keys}")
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
                            engine.play(seed, swap, botA(engine.dex, seed * 2), botB(engine.dex, seed * 2 + 1))
                        }
                        rows += PairResult(
                            seed,
                            games.sumOf { if (it.winner == "p1") 1.0 else if (it.winner == "") 0.5 else 0.0 } / 2,
                            games.sumOf { it.turns }, games.count { it.winner == "" }, games.sumOf { it.rejected },
                            List(2) { side -> games.sumOf { it.nanos[side] } }, List(2) { side -> games.sumOf { it.decisions[side] } }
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
    options["fast-iterations"]?.let { fastIterations = it.toInt() }
    options["fast-depth"]?.let { fastDepth = it.toInt() }
    options["guesses"]?.let { fastGuesses = it.toInt() }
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
            "%-10s vs %-10s %5.1f%% wins  (95%%: %.1f to %.1f)  %.1f turns/game  %d ties  %d rejected  %.0fs  %.2f / %.2f ms/decision".format(
                a, b, mean * 100, (mean - margin) * 100, (mean + margin) * 100,
                rows.sumOf { it.turns } / (2.0 * n), rows.sumOf { it.ties }, rows.sumOf { it.rejected },
                (System.nanoTime() - started) / 1e9, msA, msB
            )
        )
    }
}
