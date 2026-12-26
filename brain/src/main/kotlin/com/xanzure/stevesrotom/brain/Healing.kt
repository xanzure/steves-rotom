package com.xanzure.stevesrotom.brain

import com.xanzure.stevesrotom.brain.Matchup.Companion.SUN

/** HP a move gives back or costs its user, and HP lost to entry hazards. */
object Healing {

    /** HP restored to [user] by a healing move, before its missing HP caps it. Liquid Ooze makes it negative. 0 for anything else. */
    fun restored(move: MoveInfo, user: Fighter, target: Fighter, field: Field): Int {
        if (!move.status || "healblock" in user.volatiles) return 0
        val m = Matchup(user, target, field, false)
        val max = user.maxHp
        val amount = when (move.id) {
            "moonlight", "morningsun", "synthesis" -> when (m.userWeather) {
                in SUN -> Chain.fraction(max, 0.667)
                "", "deltastream" -> Chain.fraction(max, 0.5)
                else -> Chain.fraction(max, 0.25)
            }
            "shoreup" -> Chain.fraction(max, if (m.openWeather == "sandstorm") 0.667 else 0.5)
            "junglehealing", "lunarblessing" -> Chain.fraction(max, 0.25)
            "rest" -> if (user.status == BattleMath.SLEEP || m.userAbility in SLEEPLESS || awake(m, field)) 0 else max
            "strengthsap" -> if (target.stage(StatId.ATK) == -6) 0 else {
                val drained = Chain.staged(target.stats.getValue(StatId.ATK), target.stage(StatId.ATK))
                val amount = if (m.userItem == "bigroot") Chain.modify(drained, 5324) else drained
                if (m.targetAbility != "liquidooze") amount else if (m.userAbility == "magicguard") 0 else -amount
            }
            "wish" -> max / 2
            else -> Math.round(max * move.data.fraction("heal")).toInt()
        }
        return amount
    }

    /** What the user gains (or loses, when negative) from dealing [dealt] damage with [move]. */
    fun fromAttacking(move: MoveInfo, user: Fighter, target: Fighter, field: Field, dealt: Int): Int {
        if (dealt <= 0) return 0
        val m = Matchup(user, target, field, false)
        val data = move.data
        val canHeal = "healblock" !in user.volatiles
        // One step at a time: draining at full HP is wasted, and nothing happens after fainting.
        var hp = user.hp
        fun change(by: Int) { if (hp > 0) hp = (hp + by).coerceIn(0, user.maxHp) }
        if (data.has("drain")) {
            val drained = Math.round(dealt * data.fraction("drain")).toInt().let { if (m.userItem == "bigroot") Chain.modify(it, 5324) else it }
            if (m.targetAbility == "liquidooze") { if (m.userAbility != "magicguard") change(-(drained)) } else if (canHeal) change(drained)
        }
        if (data.has("recoil") && m.userAbility != "rockhead" && m.userAbility != "magicguard") {
            change(-(Math.round(dealt * data.fraction("recoil")).toInt().coerceAtLeast(1)))
        }
        if (data.has("struggle")) change(-(Math.round(user.maxHp / 4.0).toInt().coerceAtLeast(1)))
        if (data.has("halfHpCost") && m.userAbility != "magicguard" && !(move.id == "chloroblast" && m.userAbility == "rockhead")) {
            change(-(Math.round(user.maxHp / 2.0).toInt()))
        }
        if (m.userItem == "lifeorb" && m.userAbility != "magicguard" && !(m.userAbility == "sheerforce" && data.has("sheerForce"))) {
            change(-((user.maxHp / 10).coerceAtLeast(1)))
        }
        if (m.userItem == "shellbell" && canHeal && !(m.userAbility == "sheerforce" && data.has("sheerForce"))) change((dealt / 8).coerceAtLeast(1))
        return hp - user.hp
    }

    /** HP lost to Stealth Rock and Spikes by coming in. */
    fun entryHazards(f: Fighter, field: Field): Int {
        val m = Matchup(f, f, field, false)
        if (m.userItem == "heavydutyboots" || m.userAbility == "magicguard") return 0
        var lost = 0
        if ("stealthrock" in f.side) {
            // Stealth Rock cares about types alone, so this works in eighths and rounds down.
            lost += (f.maxHp * TypeChart.against("rock", f.types) / 8).toInt().coerceAtLeast(1)
        }
        val layers = f.side["spikes"] ?: 0
        if (layers > 0 && m.userGrounded) lost += (f.maxHp * SPIKES[layers.coerceAtMost(3)] / 24).coerceAtLeast(1)
        return lost.coerceAtMost(f.hp)
    }

    private fun awake(m: Matchup, field: Field) =
        m.userGrounded && (field.terrain == "electricterrain" || field.terrain == "mistyterrain")

    private val SLEEPLESS = setOf("insomnia", "vitalspirit", "sweetveil", "comatose", "purifyingsalt")
    private val SPIKES = intArrayOf(0, 3, 4, 6)
}
