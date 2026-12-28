package com.xanzure.stevesrotom.battle

import com.cobblemon.mod.common.client.gui.battle.subscreen.BattleMoveSelection
import com.xanzure.stevesrotom.brain.BattleAdvisor
import com.xanzure.stevesrotom.brain.BattleMath
import com.xanzure.stevesrotom.brain.TypeChart
import com.xanzure.stevesrotom.client.RotomSettings
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics

/**
 * Draws the battle assistant over Cobblemon's move selection screen.
 *
 * Detail lives in a panel beside the move grid rather than on the tiles: a tile is
 * 92x24 and already carries a name, PP counter, type icon and category icon, so
 * there is no room for a damage range without making it unreadable. Only the
 * effectiveness badge and the recommendation marker go on the tiles themselves.
 */
object BattleAssistRenderer {

    private const val PANEL_WIDTH = 168
    private const val LINE = 10
    private const val PAD = 5

    private const val COL_TEXT = 0xFFE8E8E8.toInt()
    private const val COL_DIM = 0xFF9A9A9A.toInt()
    private const val COL_GOOD = 0xFF66BB6A.toInt()
    private const val COL_WARN = 0xFFFFB74D.toInt()
    private const val COL_BAD = 0xFFE57373.toInt()
    private const val COL_PANEL = 0xD0101014.toInt()
    private const val COL_BORDER = 0xFF3A3A42.toInt()
    private const val COL_PICK = 0xFF66BB6A.toInt()

    fun render(context: GuiGraphics, selection: BattleMoveSelection, mouseX: Int, mouseY: Int) {
        val settings = RotomSettings.current
        if (!settings.numbers && !settings.advisor) return
        val advice = runCatching { BattleSession.analyse(selection.request) }.getOrNull() ?: return
        val font = Minecraft.getInstance().font

        drawTileMarkers(context, selection, advice)
        if (!settings.numbers) return

        // Panel sits to the right of the two-column move grid, clamped so it stays
        // on screen at small window sizes and large GUI scales.
        val screenW = Minecraft.getInstance().window.guiScaledWidth
        val screenH = Minecraft.getInstance().window.guiScaledHeight
        val lines = buildLines(advice)
        val panelH = lines.size * LINE + PAD * 2
        val panelX = (selection.x + (BattleMoveSelection.MOVE_WIDTH * 2) + 30)
            .coerceAtMost(screenW - PANEL_WIDTH - 2)
            .coerceAtLeast(2)
        val panelY = selection.y.coerceAtMost(screenH - panelH - 2).coerceAtLeast(2)

        context.fill(panelX, panelY, panelX + PANEL_WIDTH, panelY + panelH, COL_PANEL)
        context.fill(panelX, panelY, panelX + PANEL_WIDTH, panelY + 1, COL_BORDER)
        context.fill(panelX, panelY + panelH - 1, panelX + PANEL_WIDTH, panelY + panelH, COL_BORDER)
        context.fill(panelX, panelY, panelX + 1, panelY + panelH, COL_BORDER)
        context.fill(panelX + PANEL_WIDTH - 1, panelY, panelX + PANEL_WIDTH, panelY + panelH, COL_BORDER)

        lines.forEachIndexed { i, line ->
            context.drawString(font, line.text, panelX + PAD, panelY + PAD + i * LINE, line.colour, false)
        }
    }

    private data class Line(val text: String, val colour: Int)

    private fun buildLines(advice: BattleAdvisor.Advice): List<Line> {
        val out = mutableListOf<Line>()

        val types = advice.opponentTypes.joinToString("/") { it.replaceFirstChar(Char::uppercase) }
        val hp = advice.opponentHpPercent.toInt()
        out += Line("${advice.opponentName ?: "Opponent"}  [$types] ${hp}%", COL_TEXT)

        // Two threat numbers, because one was misleading. The likely figure is what
        // to expect; the worst-case figure is what survival is actually gated on,
        // and it assumes a trained, item-holding opponent landing a critical hit.
        val likely = advice.likelyIncomingPercent
        val worst = advice.worstIncomingPercent
        if (worst != null) {
            val seen = advice.revealedMoveCount
            val basis = if (seen >= 4) "all seen" else if (seen > 0) "$seen seen + guesses" else "guessing"
            val colour = when {
                advice.survives == false -> COL_BAD
                worst >= 50 -> COL_WARN
                else -> COL_DIM
            }
            val likelyPart = likely?.let { "~${it.toInt()}%" } ?: "?"
            // "measured" means we solved their attack stat from damage they have
            // actually dealt, rather than assuming a worst-case spread.
            val measured = advice.measuredPhysical != null || advice.measuredSpecial != null
            val tag = if (measured) "measured" else basis
            out += Line("Incoming $likelyPart, worst ${worst.toInt()}%  ($tag)", colour)
        } else {
            out += Line("Incoming: unknown", COL_DIM)
        }

        if (advice.survives == false) {
            out += Line("! May not survive the turn", COL_BAD)
        } else if (advice.critKills) {
            out += Line("! Survives, but a crit kills", COL_WARN)
        }

        // Status on either side changes the maths, so say so explicitly.
        statusLabel(advice.ourStatus)?.let {
            val chip = if (advice.residualPercent > 0) " (-${advice.residualPercent.toInt()}%/turn)" else ""
            out += Line("You: $it$chip", COL_WARN)
        }
        statusLabel(advice.theirStatus)?.let { out += Line("Them: $it", COL_GOOD) }

        out += Line(if (advice.weFaster == true) "You outspeed" else "You move second", COL_DIM)
        out += Line("", COL_DIM)

        // Per-move line: damage or role, effectiveness, and why it scored.
        advice.assessments.forEach { a ->
            val name = a.move.name.take(13)
            val estimate = a.estimate
            val right = when {
                a.kind != BattleAdvisor.Kind.DAMAGE && estimate == null -> a.note ?: a.kind.name.lowercase()
                estimate == null -> "-"
                estimate.effectiveness == 0.0 -> "no effect"
                else -> "${estimate.minPercent.toInt()}-${estimate.maxPercent.toInt()}%"
            }
            val eff = TypeChart.label(a.effectiveness)?.let { " $it" } ?: ""
            // Flag priority moves; they beat the speed comparison shown above.
            val prio = if (a.move.priority > 0) " +" else ""
            val colour = when {
                !a.slot.usable -> COL_DIM
                a.killsNow -> COL_GOOD
                a.effectiveness == 0.0 -> COL_BAD
                a.score <= 2.0 -> COL_DIM
                else -> COL_TEXT
            }
            // Mark what actually finishes them from where they are now.
            val kill = if (a.killsNow) " KO" else ""
            out += Line("$name  $right$eff$prio$kill", colour)
        }

        // Switching is a real option, so it gets shown as one. The search weighs switches itself.
        advice.recommendedSwitch?.takeIf { RotomBrain.thought == null && !RotomBrain.thinking }?.let { s ->
            out += Line("", COL_DIM)
            out += Line("Switch: ${s.name} (takes ${s.incomingPercent.toInt()}%)", COL_PICK)
        }

        out += Line("", COL_DIM)
        val thought = RotomBrain.thought
        if (RotomBrain.thinking) out += Line("> thinking...", COL_DIM)
        else if (thought != null) out += Line("> ${thought.label} (${(thought.winChance * 100).toInt()}% to win)", COL_PICK)
        else advice.bestMoveId?.let {
            val label = advice.assessments.firstOrNull { a -> a.move.id == it }
                ?.move?.name ?: it
            out += Line("> $label", COL_PICK)
            wrap(advice.reason, 30).forEach { r -> out += Line("  $r", COL_DIM) }
        }

        return out
    }

    /** Outlines the recommended tile and badges each with its effectiveness. */
    private fun drawTileMarkers(
        context: GuiGraphics,
        selection: BattleMoveSelection,
        advice: BattleAdvisor.Advice
    ) {
        val font = Minecraft.getInstance().font
        val pick = if (RotomBrain.thinking) null else RotomBrain.thought?.name ?: advice.bestMoveId
        selection.moveTiles.forEach { tile ->
            val assessment = advice.assessments.firstOrNull { it.move.id == tile.move.id } ?: return@forEach
            val x = tile.x.toInt()
            val y = tile.y.toInt()
            val w = BattleMoveSelection.MOVE_WIDTH
            val h = BattleMoveSelection.MOVE_HEIGHT

            TypeChart.label(assessment.effectiveness)?.let { label ->
                val lx = x + w - font.width(label) - 3
                context.drawString(font, label, lx, y + 3, TypeChart.colour(assessment.effectiveness), true)
            }

            if (tile.move.id == pick) {
                context.fill(x, y, x + w, y + 1, COL_PICK)
                context.fill(x, y + h - 1, x + w, y + h, COL_PICK)
                context.fill(x, y, x + 1, y + h, COL_PICK)
                context.fill(x + w - 1, y, x + w, y + h, COL_PICK)
            }
        }
    }

    /** Human-readable status name, or null when there is none. */
    private fun statusLabel(status: String?): String? = when (status) {
        BattleMath.BURN -> "burned"
        BattleMath.PARALYSIS -> "paralysed"
        BattleMath.POISON -> "poisoned"
        BattleMath.TOXIC -> "badly poisoned"
        BattleMath.SLEEP -> "asleep"
        BattleMath.FROZEN -> "frozen"
        else -> null
    }

    private fun wrap(text: String, width: Int): List<String> {
        if (text.length <= width) return listOf(text)
        val words = text.split(" ")
        val lines = mutableListOf<String>()
        var current = StringBuilder()
        words.forEach { word ->
            if (current.isEmpty()) current.append(word)
            else if (current.length + 1 + word.length <= width) current.append(' ').append(word)
            else { lines += current.toString(); current = StringBuilder(word) }
        }
        if (current.isNotEmpty()) lines += current.toString()
        return lines
    }
}
