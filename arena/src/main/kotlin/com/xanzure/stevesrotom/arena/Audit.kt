package com.xanzure.stevesrotom.arena

import com.xanzure.stevesrotom.brain.BattleEvent
import com.xanzure.stevesrotom.brain.BattleMath.Estimate
import com.xanzure.stevesrotom.brain.BattleMemory
import com.xanzure.stevesrotom.brain.BattleView
import com.xanzure.stevesrotom.brain.Estimates
import com.xanzure.stevesrotom.brain.MoveInfo
import kotlin.math.abs

/**
 * Compares damage predicted during real battles with the damage that followed.
 *
 * [MechanicsCheck] proves the arithmetic when everything is known. This measures the
 * other half: how good the guesses about a hidden opponent are.
 */
class Audit {
    /** Predictions for a hit, as percentages of the defender's HP. */
    fun interface Predictor { fun predict(view: BattleView, memory: BattleMemory, move: MoveInfo, ours: Boolean): Estimate? }

    class Tally {
        var hits = 0; var above = 0; var below = 0; var error = 0.0
        fun add(e: Estimate, actual: Double, slack: Double) {
            hits++
            if (actual > e.maxPercent + slack) above++
            if (actual < e.minPercent - slack) below++
            error += abs(actual - e.expectedPercent)
        }
        override fun toString() = "%5d hits  %4.1f%% above the range  %4.1f%% below it  average miss %.1f points".format(
            hits, above * 100.0 / hits, below * 100.0 / hits, error / hits
        )
    }

    val dealt = Tally()
    val taken = Tally()

    /** Wraps a bot so that everything it sees is scored, without changing what it does. */
    fun watch(bot: Bot, predictor: Predictor): Bot {
        val memory = BattleMemory()
        var before: BattleView? = null
        return Bot { turn ->
            before?.let { score(it, turn.events, memory, predictor) }
            turn.events.forEach(memory::observe)
            before = turn.view?.takeIf { !turn.forced }
            before?.let(memory.inference::onDecision)
            bot.choose(turn)
        }
    }

    private fun score(view: BattleView, events: List<BattleEvent>, memory: BattleMemory, predictor: Predictor) {
        var ourHp = view.active.hpPercent
        var foeHp = view.foe.hpPercent
        var used: BattleEvent.Used? = null
        var lost = 0.0
        fun settle() {
            val move = used ?: return
            used = null
            val left = if (move.ours) foeHp else ourHp
            // A knockout hides how much damage there really was.
            if (lost <= 0.0 || left <= 0.0) return
            val estimate = predictor.predict(view, memory, move.move, move.ours) ?: return
            if (move.ours) dealt.add(estimate, lost, 1.0) else taken.add(estimate, lost, 0.01)
        }
        for (event in events) when (event) {
            is BattleEvent.Used -> { settle(); lost = 0.0; if (event.user == (if (event.ours) view.active.id else view.foe.id)) used = event }
            is BattleEvent.Hp -> {
                val left = if (event.ours) event.left * 100.0 / view.active.maxHp else event.left
                if (event.target != view.active.id && event.target != view.foe.id) return
                val byThis = event.byMove && used?.ours == !event.ours
                if (byThis) lost += (if (event.ours) ourHp else foeHp) - left
                if (event.ours) ourHp = left else foeHp = left
            }
            // Critical hits are deliberately not part of the ordinary range.
            is BattleEvent.Crit -> used = null
            is BattleEvent.Changed -> { settle(); return }
        }
        settle()
    }

    companion object {
        val CURRENT = Predictor { view, memory, move, ours ->
            val estimates = Estimates(view, memory.inference)
            if (ours) estimates.dealt(move)
            else {
                val worst = estimates.taken(move, view.active, Estimates.Stance.WORST)
                estimates.taken(move, view.active, Estimates.Stance.LIKELY)?.copy(maxPercent = worst!!.maxPercent)
            }
        }
    }
}

@JvmName("audit")
fun audit(args: List<String>, predictor: Audit.Predictor = Audit.CURRENT) {
    val options = args.chunked(2).associate { (key, value) -> key.removePrefix("--") to value }
    val games = options["games"]?.toInt() ?: 200
    val seed = options["seed"]?.toInt() ?: 1
    val audit = Audit()
    var misread = 0
    Showdown().use { engine ->
        for (s in seed until seed + games) {
            misread += engine.play(s, false, audit.watch(AdvisorBot(engine.dex), predictor), MaxDamageBot()).misread
        }
    }
    println("Damage we deal:  ${audit.dealt}")
    println("Damage we take:  ${audit.taken}")
    println("Abilities or items read wrongly from messages: $misread")
}
