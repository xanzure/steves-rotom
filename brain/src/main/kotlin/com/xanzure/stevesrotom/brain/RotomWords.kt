package com.xanzure.stevesrotom.brain

enum class Mood { NORMAL, HAPPY, LAUGH, WORRIED, SURPRISED, THINKING }

/** Something Rotom says, and the face he makes saying it. */
data class Line(val text: String, val mood: Mood = Mood.NORMAL)

/** Turns a decision into something Rotom would say. */
object RotomWords {

    /** The autobattler announcing its choice. */
    fun play(name: String, label: String) =
        Line(if (name.startsWith(">")) "Switching to ${label.removePrefix("Switch to ")}!" else "Going for $label!", Mood.HAPPY)

    /** Who to send out when there is no move to choose, after a faint or a move like U-turn. */
    fun sendOut(label: String) = Line("I'd send out ${label.removePrefix("Switch to ")} next.")

    /** The advisor's suggestion: what to do, why, and how the battle looks. [toCatch] is for one the player may want to keep. */
    fun advise(name: String, label: String, winChance: Double, advice: BattleAdvisor.Advice, toCatch: Boolean = false): Line {
        val foe = advice.opponentName ?: "They"
        val doomed = advice.survives == false
        if (name.startsWith(">")) {
            val why = if (doomed) "$foe could take out ${advice.ourName} here." else "It's a better match for $foe."
            return Line("I'd ${label.replaceFirstChar(Char::lowercase)}. $why", if (doomed) Mood.WORRIED else Mood.NORMAL)
        }
        val move = advice.assessments.firstOrNull { it.move.id == name }
        val hits = move != null && move.kind == BattleAdvisor.Kind.DAMAGE
        val knocksOut = move != null && move.killsNow
        if (knocksOut && toCatch) return Line("Easy! $label could knock out $foe. Try catching it first.", Mood.SURPRISED)
        val first = when {
            knocksOut -> "Go for $label! It should knock out $foe."
            hits && move!!.effectiveness > 1 -> "Go for $label! It's super effective."
            hits && move!!.estimate != null -> "Go for $label. It should do ${move.estimate!!.minPercent.toInt()}-${move.estimate.maxPercent.toInt()}%."
            else -> "I'd use $label here."
        }
        return when {
            doomed && !(knocksOut && move!!.movesFirst) -> Line("$first Careful, ${advice.ourName} might not last the turn.", Mood.WORRIED)
            winChance <= 0.25 -> Line("$first This one's tough.", Mood.WORRIED)
            winChance >= 0.75 -> Line("$first We're looking good!", if (knocksOut) Mood.LAUGH else Mood.HAPPY)
            else -> Line(first, if (knocksOut) Mood.HAPPY else Mood.NORMAL)
        }
    }
}
