package com.xanzure.stevesrotom.brain

/**
 * Judges a position by who beats whom, on top of [Position]'s count of HP, status and boosts.
 *
 * Before searching, it works out once how hard every Pokémon hits every opponent. From then on
 * a position can cheaply be asked: one against one, with the HP and boosts they have now, who
 * is left standing? A side is close to winning when one of its Pokémon beats everything the
 * opponent has left, and in trouble when something on the other side has no answer.
 */
class WinPlan(start: SimState, private val sweep: Double = SWEEP, private val answer: Double = ANSWER) {

    /** Damage of the best physical and special attack in HP, per hit and allowing for misses. */
    private class Hits(val physical: Double, val special: Double)

    private val index = start.sides.map { s -> s.mons.withIndex().associate { (i, m) -> m.id to i } }
    private val hits = Array(2) { side ->
        val us = start.sides[side]
        val them = start.sides[1 - side]
        Array(us.mons.size) { i -> Array(them.mons.size) { j -> hits(us, us.mons[i], them, them.mons[j]) } }
    }

    private fun hits(us: SimSide, user: SimMon, them: SimSide, target: SimMon): Hits {
        // Fresh in, so that boosts can be put on top later without counting twice.
        val attacker = user.fighter(us).copy(boosts = emptyMap(), hp = user.maxHp)
        val defender = target.fighter(them).copy(boosts = emptyMap(), hp = target.maxHp, volatiles = emptySet())
        var physical = 0.0
        var special = 0.0
        for (move in user.moves) {
            if (move.status || "futuremove" in move.data.set("flags") || move.data.has("selfKo")) continue
            val result = Damage.of(move, attacker, defender)
            if (result.blocked != null) continue
            var damage = result.rolls[7] * result.averageHits
            if (move.accuracy > 0) damage *= move.accuracy / 100
            // Two turns for one hit.
            if ("charge" in move.data.set("flags") || move.data.has("recharges")) damage /= 2
            if (result.physical) physical = maxOf(physical, damage) else special = maxOf(special, damage)
        }
        return Hits(physical, special)
    }

    fun winChance(state: SimState, side: Int): Double =
        if (state.winner != null) Position.winChance(state, side) else Position.winChance(state, side, plan(state, side) - plan(state, 1 - side))

    /** Points for what [side]'s team can still beat. */
    private fun plan(state: SimState, side: Int): Double {
        val us = state.sides[side]
        val them = state.sides[1 - side]
        var beaten = 0 // a bit for each opponent that somebody beats
        var best = 0
        var left = 0
        for (foe in them.mons) if (foe.alive) left++
        if (left == 0) return 0.0
        for (mon in us.mons) {
            if (!mon.alive) continue
            var count = 0
            them.mons.forEachIndexed { j, foe -> if (foe.alive && beats(state, side, mon, foe)) { count++; beaten = beaten or (1 shl j) } }
            if (count > best) best = count
        }
        return sweep * best / left + answer * Integer.bitCount(beaten) / left
    }

    /** One against one from here, trading best hits. */
    private fun beats(state: SimState, side: Int, mon: SimMon, foe: SimMon): Boolean {
        val i = index[side][mon.id] ?: return false
        val j = index[1 - side][foe.id] ?: return false
        val ours = turnsToBeat(hits[side][i][j], mon, foe)
        val theirs = turnsToBeat(hits[1 - side][j][i], foe, mon)
        if (ours == NEVER) return false
        return ours < theirs || (ours == theirs && (speed(mon) > speed(foe)) != ("trickroom" in state.field.rooms))
    }

    private fun turnsToBeat(hits: Hits, user: SimMon, target: SimMon): Int {
        var physical = hits.physical
        var special = hits.special
        if (user.boosts.isNotEmpty() || target.boosts.isNotEmpty()) {
            physical *= stage(user.boost(StatId.ATK)) / stage(target.boost(StatId.DEF))
            special *= stage(user.boost(StatId.SPA)) / stage(target.boost(StatId.SPD))
        }
        val damage = maxOf(physical, special)
        if (damage < target.maxHp / 20.0) return NEVER
        return Math.ceil(target.hp / damage).toInt()
    }

    private fun speed(mon: SimMon): Double {
        var speed = mon.stats.getValue(StatId.SPE) * stage(mon.boost(StatId.SPE))
        if (mon.item == "choicescarf") speed *= 1.5
        if (mon.status == BattleMath.PARALYSIS) speed /= 2
        return speed
    }

    private fun stage(n: Int) = if (n >= 0) (2.0 + n) / 2 else 2.0 / (2 - n)

    private companion object {
        const val NEVER = 99
        /** Points for a Pokémon that beats everything left, and for having an answer to everything left. */
        const val SWEEP = 60.0
        const val ANSWER = 60.0
    }
}
