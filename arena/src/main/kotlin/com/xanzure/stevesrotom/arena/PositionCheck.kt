package com.xanzure.stevesrotom.arena

import com.xanzure.stevesrotom.brain.SimMon
import com.xanzure.stevesrotom.brain.SimSide
import com.xanzure.stevesrotom.brain.SimState
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Compares the positions the mod works out from messages with the engine's own, in everything a
 * player can know. What is hidden or down to luck, such as turns of sleep left, is not compared.
 */
object PositionCheck {
    private class Tally { var count = 0; var example = "" }

    fun run(games: Int, seed: Int) {
        val wrong = HashMap<String, Tally>()
        var positions = 0
        var flawed = 0
        val next = AtomicInteger()
        List(6) {
            thread {
                Showdown().use { engine ->
                    while (true) {
                        val game = next.getAndIncrement()
                        if (game >= games) break
                        val bots = List(2) { side ->
                            LiveBot(seed + game * 2 + side, 100, 1) { turn, ours ->
                                val real = turn.guesses(1, "guess", emptyMap())[0]
                                val found = compare(turn, ours, real)
                                synchronized(wrong) {
                                    positions++
                                    if (found.isNotEmpty()) flawed++
                                    for ((what, detail) in found) wrong.getOrPut(what) { Tally() }.let { it.count++; if (it.count == 1) it.example = "game ${seed + game}, turn ${real.turn}: $detail" }
                                }
                            }
                        }
                        engine.play(seed + game, false, bots[0], bots[1])
                    }
                }
            }
        }.forEach { it.join() }
        println("$positions positions, $flawed with a difference")
        for ((what, tally) in wrong.entries.sortedByDescending { it.value.count }) println("  %5d  %-28s %s".format(tally.count, what, tally.example))
    }

    /** Pairs of what differs and how: "mod's / engine's". */
    private fun compare(turn: Turn, mod: SimState, engine: SimState): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        fun <T> same(what: String, a: T, b: T, about: String = "") { if (a != b) out += what to "$about $a / $b" }
        same("turn", mod.turn, engine.turn)
        same("field", mod.field, engine.field)
        same("weather turns", mod.weatherTurns, engine.weatherTurns)
        same("terrain turns", mod.terrainTurns, engine.terrainTurns)
        same("room turns", mod.roomTurns, engine.roomTurns)
        same("queue", mod.queue.map { it.kind }, engine.queue.map { it.kind })
        val us = engine.sides.indexOfFirst { s -> s.mons.any { it.id == turn.active.id } }
        for ((i, who) in listOf("our", "their").withIndex()) side(who, mod.sides[i], engine.sides[if (i == 0) us else 1 - us], ::same)
        return out
    }

    private fun side(who: String, mod: SimSide, engine: SimSide, same: (String, Any?, Any?, String) -> Unit) {
        same("$who conditions", mod.conditions, engine.conditions, "")
        same("$who condition turns", mod.timers, engine.timers, "")
        same("$who fainted", mod.fainted, engine.fainted, "")
        same("$who request", mod.request, engine.request, "")
        same("$who switch reason", mod.switchReason, engine.switchReason, "")
        same("$who wish", mod.wishTurns, engine.wishTurns, "")
        same("$who healing wish", mod.healingWish, engine.healingWish, "")
        same("$who future move", mod.futureTurns to mod.futureMove, engine.futureTurns to engine.futureMove, "")
        same("$who active", mod.active.id, engine.active.id, "")
        same("$who team left", mod.left, engine.left, "")
        if (mod.active.id != engine.active.id) return // Illusion
        for (a in mod.mons) {
            val b = engine.mons.firstOrNull { it.id == a.id } ?: continue
            val out = a.id == engine.active.id
            mon(if (out) "$who active" else "$who bench", a, b, out && b.alive, who == "our", same)
        }
    }

    private fun mon(who: String, a: SimMon, b: SimMon, out: Boolean, ours: Boolean, same: (String, Any?, Any?, String) -> Unit) {
        same("$who mon fainted", a.fainted, b.fainted, a.species)
        if (b.fainted) return
        // The opponent's real HP depends on the guess, but the share does not.
        if (ours) same("$who hp", a.hp, b.hp, a.species) else if ((out || "regenerator" !in setOf(a.ability, b.ability)) && kotlin.math.abs(a.hp * 100.0 / a.maxHp - b.hp * 100.0 / b.maxHp) > 1.5) same("$who hp", a.hp * 100 / a.maxHp, b.hp * 100 / b.maxHp, a.species)
        same("$who species", a.species, b.species, a.species)
        if (out || "naturalcure" !in setOf(a.ability, b.ability)) same("$who status", a.status, b.status, a.species)
        if (out && a.status == "tox") same("$who toxic count", a.statusCount, b.statusCount, a.species)
        if (ours) {
            same("$who ability", a.ability, b.ability, a.species)
            same("$who item", a.item, b.item, a.species)
            same("$who moves", a.moves.map { it.id }, b.moves.map { it.id }, a.species)
            same("$who pp", a.pp.toList(), b.pp.toList(), a.species)
        }
        if (!out) return
        same("$who types", a.types.filter(::typed), b.types.filter(::typed), a.species)
        same("$who boosts", a.boosts, b.boosts.filterValues { it != 0 }, a.species)
        val hidden = if (ours) emptySet() else setOf("unburden") // depends on the guessed ability
        same("$who volatiles", (a.volatiles.keys - hidden).toSortedSet(), (b.volatiles.keys - hidden).toSortedSet(), a.species)
        for (id in a.volatiles.keys.intersect(b.volatiles.keys) - LUCK) same("$who turns of $id", a.volatiles[id], b.volatiles[id], a.species)
        // Whether it holds a Choice item is a guess for the opponent.
        if (ours) same("$who choice", a.choiceMove, b.choiceMove, a.species + " " + a.item)
        same("$who locked", a.lockedMove, b.lockedMove, a.species)
        same("$who encore", a.encoreMove, b.encoreMove, a.species)
        same("$who disabled", a.disabledMove, b.disabledMove, a.species)
        same("$who last move", a.lastMove, b.lastMove, a.species)
        same("$who actions", a.moveActions.coerceAtMost(2), b.moveActions.coerceAtMost(2), a.species)
        same("$who turns out", a.activeTurns.coerceAtMost(1), b.activeTurns.coerceAtMost(1), a.species)
        same("$who transformed", a.transformed, b.transformed, a.species)
    }

    /** Burn Up leaves an empty type behind. */
    private fun typed(type: String) = type.isNotEmpty() && type != "???"

    /** Numbers the game keeps to itself. */
    private val LUCK = setOf("confusion", "substitute", "partiallytrapped", "lockedmove")
}
