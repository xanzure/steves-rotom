package com.xanzure.stevesrotom.battle

import com.cobblemon.mod.common.client.CobblemonClient
import com.google.gson.GsonBuilder
import com.xanzure.stevesrotom.StevesRotom
import com.xanzure.stevesrotom.brain.BattleAdvisor
import java.io.File
import java.util.UUID

/**
 * Writes every decision the advisor makes to disk, so a battle that went badly can
 * be read back afterwards instead of reconstructed from memory.
 *
 * This is a debugging record, not battle knowledge. The brain's memory deliberately
 * forgets everything between battles; this file deliberately keeps everything, and
 * the two never talk to each other. Nothing written here is ever read back into
 * the advisor.
 *
 * One JSON object per line (JSONL) at `stevesrotom/battle_log.jsonl`, appended, so
 * a crash mid-battle still leaves a readable file.
 */
object BattleRecorder {

    private val GSON = GsonBuilder().create()
    const val RELATIVE_PATH = "stevesrotom/battle_log.jsonl"

    var enabled = true

    private var lastKey: String? = null
    private var turnCounter = 0
    private var currentBattle: UUID? = null

    /**
     * Records one decision point. Called from the render path, so it de-duplicates
     * on the advice contents — a menu open for five seconds writes one line, not
     * three hundred.
     */
    fun record(advice: BattleAdvisor.Advice) {
        if (!enabled) return

        val battleId = CobblemonClient.battle?.battleId
        if (battleId != currentBattle) {
            currentBattle = battleId
            turnCounter = 0
            lastKey = null
        }

        val key = signature(advice)
        if (key == lastKey) return
        lastKey = key
        turnCounter++

        val entry = linkedMapOf<String, Any?>(
            "at" to System.currentTimeMillis(),
            "battleId" to battleId?.toString(),
            "decision" to turnCounter,
            "us" to linkedMapOf(
                "name" to advice.ourName,
                "hpPercent" to advice.ourHpPercent.round(),
                "status" to advice.ourStatus,
                "boosts" to advice.ourBoosts,
                "speed" to advice.ourSpeed.round()
            ),
            "them" to linkedMapOf(
                "name" to advice.opponentName,
                "hpPercent" to advice.opponentHpPercent.round(),
                "status" to advice.theirStatus,
                "types" to advice.opponentTypes,
                "boosts" to advice.theirBoosts,
                "speed" to advice.theirSpeed.round(),
                "revealedMoves" to advice.revealedMoveNames,
                // Measured rather than assumed, once they have attacked us.
                "measuredAtk" to advice.measuredPhysical,
                "measuredSpa" to advice.measuredSpecial,
                "speedBound" to advice.speedBound
            ),
            "threat" to linkedMapOf(
                "likelyIncomingPercent" to advice.likelyIncomingPercent?.round(),
                "worstIncomingPercent" to advice.worstIncomingPercent?.round(),
                "survivesWorstCase" to advice.survives,
                "critKills" to advice.critKills,
                "residualPercent" to advice.residualPercent.round()
            ),
            "options" to advice.assessments.map { a ->
                linkedMapOf<String, Any?>(
                    "move" to a.move.id,
                    "kind" to a.kind.name,
                    "score" to a.score.round(),
                    "effectiveness" to a.effectiveness,
                    "priority" to a.move.priority,
                    "movesFirst" to a.movesFirst,
                    "damage" to a.estimate?.let {
                        "${it.minPercent.round()}-${it.maxPercent.round()}%"
                    },
                    "kills" to a.killsNow,
                    "note" to a.note,
                    "usable" to a.slot.usable
                )
            },
            "switches" to advice.switchOptions.map { s ->
                linkedMapOf<String, Any?>(
                    "pokemon" to s.name,
                    "score" to s.score.round(),
                    "takesPercent" to s.incomingPercent.round(),
                    "dealsPercent" to s.outgoingPercent.round(),
                    "survives" to s.survives
                )
            },
            "chose" to advice.bestMoveId,
            "recommendedSwitch" to advice.recommendedSwitch?.name,
            "reason" to advice.reason
        )

        append(GSON.toJson(entry))
    }

    /** Records a plain battle-log line, so outcomes sit beside the predictions. */
    fun recordEvent(line: String) {
        if (!enabled) return
        val entry = linkedMapOf<String, Any?>(
            "at" to System.currentTimeMillis(),
            "battleId" to currentBattle?.toString(),
            "event" to line
        )
        append(GSON.toJson(entry))
    }

    private fun append(json: String) {
        runCatching {
            val file = File(RELATIVE_PATH).absoluteFile
            file.parentFile?.mkdirs()
            file.appendText(json + "\n")
        }.onFailure {
            StevesRotom.LOGGER.debug("Could not write battle log", it)
        }
    }

    /** Distinguishes genuinely new decisions from the same one re-rendered. */
    private fun signature(advice: BattleAdvisor.Advice) = buildString {
        append(advice.ourName).append(advice.ourHpPercent.toInt())
        append(advice.opponentName).append(advice.opponentHpPercent.toInt())
        append(advice.bestMoveId)
        append(advice.assessments.joinToString { "${it.move.id}${it.score.toInt()}" })
    }

    private fun Double.round() = Math.round(this * 10.0) / 10.0

    fun path(): String = File(RELATIVE_PATH).absoluteFile.path
}
