package com.xanzure.stevesrotom.client

import com.xanzure.stevesrotom.brain.Mood

/**
 * Which eyes and mouth to draw at a given moment. A change of mood is hidden behind a quick
 * blink, except surprise, which makes him hop. Times are in milliseconds.
 */
class RotomFace {
    /** [lift] is how many art pixels lower (or, below zero, higher) he is drawn. */
    data class Frame(val eyes: String, val mouth: String, val lift: Int = 0)

    private var mood = Mood.NORMAL
    private var change: List<Pair<Frame, Int>> = emptyList()
    private var changedAt = 0L

    fun at(now: Long, wanted: Mood, talking: Boolean): Frame {
        if (wanted != mood) { change = steps(mood, wanted); changedAt = now; mood = wanted }
        var passed = now - changedAt
        for ((frame, length) in change) { if (passed < length) return frame; passed -= length }
        val (eyes, mouth) = LOOKS.getValue(mood)
        val blinking = if (eyes == "eyes_happy") eyes else when (now % BLINK_EVERY) {
            in 0 until 50 -> "eyes_half"; in 50 until 130 -> "eyes_closed"; in 130 until 180 -> "eyes_half"; else -> eyes
        }
        return Frame(blinking, if (talking) TALK[(now / 90 % TALK.size).toInt()] else mouth)
    }

    private fun steps(from: Mood, to: Mood): List<Pair<Frame, Int>> {
        val (oldEyes, oldMouth) = LOOKS.getValue(from)
        val (eyes, mouth) = LOOKS.getValue(to)
        if (to == Mood.SURPRISED) return listOf(-2 to 50, -3 to 100, -1 to 50, 1 to 50).map { (lift, ms) -> Frame(eyes, mouth, lift) to ms }
        val shut = oldEyes == "eyes_happy"
        val staysShut = eyes == "eyes_happy"
        return buildList {
            if (!shut) add(Frame("eyes_half", oldMouth) to 50)
            if (!shut || !staysShut) add(Frame("eyes_closed", oldMouth, 1) to 50)
            if (!staysShut) { add(Frame("eyes_closed", mouth, 1) to 50); add(Frame("eyes_half", mouth) to 50) }
            add(Frame(eyes, mouth, -1) to 100)
        }
    }

    companion object {
        private const val BLINK_EVERY = 4300L
        private val TALK = listOf("mouth_closed", "mouth_half", "mouth_open", "mouth_half")
        private val LOOKS = mapOf(
            Mood.NORMAL to ("eyes_open" to "mouth_closed"), Mood.HAPPY to ("eyes_happy" to "mouth_closed"),
            Mood.LAUGH to ("eyes_happy" to "mouth_open"), Mood.WORRIED to ("eyes_worried" to "mouth_worried"),
            Mood.SURPRISED to ("eyes_surprised" to "mouth_surprised"), Mood.THINKING to ("eyes_thinking" to "mouth_thinking")
        )
    }
}
