package com.xanzure.stevesrotom.client

import com.cobblemon.mod.common.client.CobblemonClient
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.math.Axis
import com.xanzure.stevesrotom.StevesRotom
import com.xanzure.stevesrotom.battle.BattleSession
import com.xanzure.stevesrotom.battle.RotomBrain
import com.xanzure.stevesrotom.brain.Line
import com.xanzure.stevesrotom.brain.Mood
import com.xanzure.stevesrotom.brain.RotomWords
import net.minecraft.Util
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.resources.ResourceLocation
import net.minecraft.util.FormattedCharSequence
import net.minecraft.network.chat.Component
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Rotom, his menu and his speech bubble, drawn inside Cobblemon's battle screen, so they
 * come and go with it.
 *
 * Everything is placed in real screen pixels, because the art only looks sharp when each of
 * its pixels covers a whole number of them: [menu] for the box, text and bubble, [body] for Rotom.
 */
object RotomGui {
    private enum class Page { MAIN, SETTINGS, WARNING, MOVING }

    /** One line of the menu. [check] draws a checkbox, [choice] a value between two arrows, [icon] a button. */
    private class Row(val label: String, val check: Boolean? = null, val choice: String? = null, val icon: String? = null, val click: (back: Boolean) -> Unit)

    private class Rect(val x: Int, val y: Int, val w: Int, val h: Int) {
        operator fun contains(p: Pair<Int, Int>) = p.first in x until x + w && p.second in y until y + h
    }

    private val settings get() = RotomSettings.current
    private val font get() = Minecraft.getInstance().font
    private val face = RotomFace()

    private var page = Page.MAIN
    private var open = true

    /** A reply to the player, shown until [replyUntil]. Otherwise he says [advice], if he has any. */
    private var reply: Line? = null
    private var replyUntil = 0L
    private var advice: Line? = null
    private var said: Line? = null
    private var saidAt = 0L

    /** When he starts vanishing, if he is hidden, or started appearing. */
    private var leavesAt = 0L
    private var cameAt = 0L

    private var seenThought: RotomBrain.Thought? = null
    private var seenBattle: Any? = null
    private var explained: RotomBrain.Stop? = null
    /** How far from the box's top middle the mouse took hold of him, and where he is until that is confirmed. */
    private var held: Pair<Double, Double>? = null
    private var moving = RotomSettings.Place()

    // Set by each frame, for the clicks that follow it.
    private var menu = 2
    private var body = 3
    private var rows: List<Row> = emptyList()
    private var box = Rect(0, 0, 0, 0)
    private var bubble: Rect? = null
    private var figure = Rect(0, 0, 0, 0)
    private var confirm = Rect(0, 0, 0, 0)
    private var cancel = Rect(0, 0, 0, 0)

    private fun now() = Util.getMillis()

    private fun say(text: String, mood: Mood = Mood.HAPPY) {
        reply = Line(text, mood)
        replyUntil = now() + typing(text) + 2500
    }
    private fun typing(text: String) = text.length * 1000L / LETTERS_PER_SECOND

    // ---- What he does ----

    fun toggleAutobattler() {
        RotomBrain.autobattle = !RotomBrain.autobattle
        explained = null
        if (RotomBrain.autobattle) say(ON.random(), Mood.LAUGH) else say(OFF.random())
        advice = null; seenThought = null
    }

    private fun toggleAdvisor() {
        change { advisor = !advisor }
        if (settings.advisor) say(ADVICE_ON.random()) else say(ADVICE_OFF.random(), Mood.NORMAL)
        advice = null; seenThought = null
    }

    fun toggleHidden() {
        change { hidden = !hidden }
        val now = now()
        if (settings.hidden) {
            page = Page.MAIN
            val still = if (RotomBrain.autobattle) "I'll keep battling. " else ""
            say("Bye! ${still}Press ${RotomKeyMappings.HIDE.translatedKeyMessage.string.uppercase()} to bring me back.")
            leavesAt = now + typing(reply!!.text) + 1500
        } else {
            cameAt = now
            say("I'm back!", Mood.LAUGH)
        }
    }

    fun toggleNumbers() = change { numbers = !numbers }

    private fun change(edit: RotomSettings.() -> Unit) { settings.edit(); settings.save() }

    private fun rowsFor(page: Page): List<Row> = when (page) {
        Page.MAIN, Page.MOVING -> listOf(
            Row("Autobattler", check = RotomBrain.autobattle) { toggleAutobattler() },
            Row("Advisor", check = settings.advisor) { toggleAdvisor() },
            Row("Settings") { this.page = Page.SETTINGS },
            Row("Hide Rotom") { toggleHidden() }
        )
        Page.SETTINGS -> listOf(
            Row("Move Rotom") { moving = settings.place; reply = null; this.page = Page.MOVING },
            Row("Size", choice = listOf("Small", "Normal", "Large")[settings.size + 1]) { back -> change { size = (size + if (back) 3 else 5) % 3 - 1 } },
            Row("Battle wild Pokémon", check = settings.wild) { change { wild = !wild } },
            Row("Battle trainers", check = settings.trainers) { change { trainers = !trainers } },
            Row("Battle players", check = settings.players) {
                if (settings.players) change { players = false } else {
                    this.page = Page.WARNING
                    say("Careful! Some servers ban bots in battles against players. Turn it on anyway?", Mood.WORRIED)
                    replyUntil = Long.MAX_VALUE
                }
            },
            Row("Let me catch new ones", check = settings.stopToCatch) { change { stopToCatch = !stopToCatch } },
            Row("Show the numbers", check = settings.numbers) { toggleNumbers() },
            Row("Back", icon = "back") { this.page = Page.MAIN }
        )
        Page.WARNING -> listOf(
            Row("Turn it on", icon = "confirm") { change { players = true }; this.page = Page.SETTINGS; say("Okay! Check your server's rules first.", Mood.NORMAL) },
            Row("No thanks", icon = "cancel") { this.page = Page.SETTINGS; say("Good call!") }
        )
    }

    /** Called every game tick: decides what there is to say about the battle. */
    fun tick() {
        val battle = CobblemonClient.battle
        if (battle !== seenBattle) {
            seenBattle = battle; seenThought = null; advice = null; explained = null
            if (page == Page.MOVING) page = Page.MAIN
        }
        if (battle == null) return
        val auto = RotomBrain.autobattle
        if (RotomBrain.thinking) { advice = null; seenThought = null; return }

        val stop = RotomBrain.stop
        if (stop != null && stop != explained && (auto || stop == RotomBrain.Stop.DOUBLES && settings.advisor)) {
            explained = stop
            say(stop.says, stop.mood)
        }
        val thought = RotomBrain.thought
        val request = battle.getFirstUnansweredRequest()?.takeIf { battle.mustChoose }
        if (request == null) { if (!auto) advice = null; return }
        if (thought == null || thought === seenThought) return
        seenThought = thought
        advice = when {
            auto && stop == null -> RotomWords.play(thought.name, thought.label)
            settings.advisor && request.moveSet == null -> RotomWords.sendOut(thought.label)
            settings.advisor -> runCatching { BattleSession.analyse(request) }.getOrNull()?.let { RotomWords.advise(thought.name, thought.label, thought.winChance, it, stop == RotomBrain.Stop.SHINY || stop == RotomBrain.Stop.NEW) }
            else -> null
        }
    }

    // ---- Drawing ----

    fun render(context: GuiGraphics, opacity: Float) {
        RotomKeyMappings.pollInBattle()
        val window = Minecraft.getInstance().window
        val now = now()
        val leaving = settings.hidden && now >= leavesAt
        if (leaving && now >= leavesAt + ZAP_LENGTH) return
        if (Minecraft.getInstance().screen == null) return

        val scale = window.guiScale
        menu = max(1, (scale / 2).roundToInt() + settings.size)
        body = max(1, (menu * 1.5).roundToInt())
        val mouse = mouse()
        val shown = open && !settings.hidden && now > cameAt + ZAP_LENGTH
        rows = if (shown) rowsFor(page) else emptyList()

        // The box's top middle is what stays put. Rotom stands behind it, 42 of his 56 rows showing.
        val boxW = if (rows.isEmpty()) 0 else (rows.maxOf(::rowWidth) + 30) * menu
        val boxH = if (rows.isEmpty()) 0 else (rows.size * ROW + 14) * menu
        val place = if (page == Page.MOVING) moving else settings.place
        val side = max(32 * body, boxW / 2)
        val cx = (place.x * window.width).toInt().coerceIn(side, max(side, window.width - side))
        val top = (place.y * window.height).toInt().coerceIn(42 * body, max(42 * body, window.height - max(boxH, 14 * body)))
        box = Rect(cx - boxW / 2, top, boxW, boxH)
        figure = Rect(cx - 12 * body, top - 36 * body, 24 * body, 36 * body)

        val pose = context.pose()
        pose.pushPose()
        pose.translate(0.0, 0.0, 300.0)
        pose.scale((1 / scale).toFloat(), (1 / scale).toFloat(), 1f)
        RenderSystem.enableBlend()
        RenderSystem.setShaderColor(1f, 1f, 1f, opacity)

        val line = currentLine(now)
        if (line != said) { said = line; saidAt = now }
        val typed = line?.let { ((now - saidAt) * LETTERS_PER_SECOND / 1000).toInt().coerceAtMost(it.text.length) } ?: 0
        val talking = line != null && typed < line.text.length

        drawRotom(context, now, cx, top, line, talking)
        if (page == Page.MOVING && shown) drawMoving(context, mouse, cx, top)
        else {
            if (rows.isNotEmpty()) drawMenu(context, mouse)
            bubble = if (line != null && typed > 0 && !leaving) drawBubble(context, line.text, typed, cx, top, window.width) else null
        }
        context.flush()
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
        pose.popPose()
    }

    private fun currentLine(now: Long): Line? = when {
        page == Page.MOVING || now < cameAt + ZAP_LENGTH -> null
        now < replyUntil && reply != null -> reply
        settings.hidden -> null
        else -> advice
    }

    private fun drawRotom(context: GuiGraphics, now: Long, cx: Int, top: Int, line: Line?, talking: Boolean) {
        val pose = context.pose()
        val sway = sin(now / 850.0)
        pose.pushPose()
        // (0, 0) becomes the corner of his 64 x 56 canvas. His body is centred on x = 31.5.
        pose.translate(cx - 31.5 * body + sway * 1.5 * body, top - 42.0 * body + sin(now / 520.0) * 1.5 * body, 0.0)
        pose.scale(body.toFloat(), body.toFloat(), 1f)

        val zap = when {
            settings.hidden && now >= leavesAt -> ((now - leavesAt) / ZAP_FRAME).toInt() + 1
            now < cameAt + ZAP_LENGTH -> 6 - ((now - cameAt) / ZAP_FRAME).toInt()
            else -> 0
        }
        if (zap in 1..6) { draw(context, "zap_$zap", 0, 0, 64, 56); pose.popPose(); return }

        val busy = RotomBrain.thinking && (settings.advisor || RotomBrain.autobattle)
        val mood = if (busy && line == null) Mood.THINKING else line?.mood ?: Mood.NORMAL
        val frame = face.at(now, mood, talking)
        pose.translate(0f, frame.lift.toFloat(), 0f)
        turn(context, 31.5f, 30f, (sway * 2.5).toFloat())
        val arm = ARMS[(now / 200 % ARMS.size).toInt()]
        for ((name, shoulder, way) in listOf(Triple("leftarm", 22f, 1), Triple("rightarm", 40f, -1))) {
            pose.pushPose()
            turn(context, shoulder, 35f, (sin(now / 850.0 - 0.7) * 4 * way).toFloat())
            // With the menu open his arms are up: the same art upside down, row y moving to 69 - y.
            if (rows.isNotEmpty()) draw(context, "$name$arm", 0, 14, 64, 56, flipY = true) else draw(context, "$name$arm", 0, 0, 64, 56)
            pose.popPose()
        }
        for (layer in listOf("body", "shine", frame.mouth, frame.eyes)) draw(context, layer, 0, 0, 64, 56)
        if (mood == Mood.THINKING) draw(context, "thinking_${now / 350 % 3 + 1}", 24, -4, 16, 8)
        if (mood == Mood.WORRIED) draw(context, "sweat", 42, 15, 8, 8)
        if (mood == Mood.SURPRISED) draw(context, "sparkle_${now / 180 % 3 + 1}", 44, 8, 12, 12)
        pose.popPose()
    }

    private fun turn(context: GuiGraphics, x: Float, y: Float, degrees: Float) =
        context.pose().rotateAround(Axis.ZP.rotationDegrees(degrees), x, y, 0f)

    private fun drawMenu(context: GuiGraphics, mouse: Pair<Int, Int>) {
        inArt(context, box.x, box.y) {
            val w = box.w / menu
            stretch(context, "box", 0, 0, w, box.h / menu, 24, 24, 8, 8)
            rows.forEachIndexed { i, row ->
                val y = 7 + i * ROW
                val on = rowAt(mouse) == i
                if (on) stretch(context, "highlight", 7, y, w - 14, ROW, 24, 12, 8, 4)
                write(context, "${i + 1}", 11, y + 3, on, NUMBER)
                write(context, row.label, 20, y + 3, on, INK)
                row.check?.let { draw(context, if (it) "checkbox_on" else "checkbox_off", w - 20, y + 2, 9, 9) }
                row.icon?.let { draw(context, if (on) "${it}_hover" else it, w - 22, y, 12, 12) }
                row.choice?.let {
                    val left = w - 11 - CHOICE
                    val back = on && isBack(mouse)
                    draw(context, if (back) "arrow_hover" else "arrow", left, y + 2, 8, 8, flipX = true)
                    write(context, it, left + (CHOICE - font.width(it)) / 2, y + 3, on, INK)
                    draw(context, if (on && !back) "arrow_hover" else "arrow", w - 19, y + 2, 8, 8)
                }
            }
        }
    }

    /** Sits at his upper right, or upper left where the screen ends. It grows upwards. */
    private fun drawBubble(context: GuiGraphics, text: String, typed: Int, cx: Int, top: Int, screenW: Int): Rect {
        val lines = font.split(Component.literal(text), BUBBLE_TEXT)
        val w = max(30, lines.maxOf { font.width(it) } + 13)
        val h = lines.size * 10 + 11
        val flip = cx + (20 + w) * menu > screenW
        val x = if (flip) max(0, cx - (20 + w) * menu) else cx + 20 * menu
        val y = max(0, top - 32 * body - (h + 5) * menu)
        inArt(context, x, y) {
            stretch(context, "bubble", 0, 0, w, h, 24, 24, 8, 8)
            draw(context, "bubble_tail", if (flip) w - 16 else 8, h - 3, 8, 8, flipX = flip)
            var left = typed
            lines.forEachIndexed { i, line ->
                val shown = first(line, left)
                left -= shown.second
                context.drawString(font, shown.first, 7, 6 + i * 10, INK, false)
            }
        }
        return Rect(x, y, w * menu, (h + 5) * menu)
    }

    /** The first [count] letters of a line, and how many there were. Wrapped first, so words don't jump lines. */
    private fun first(line: FormattedCharSequence, count: Int): Pair<String, Int> {
        val out = StringBuilder(); var n = 0
        line.accept { _, _, letter -> if (n < count) { out.appendCodePoint(letter); n++ }; true }
        return out.toString() to n
    }

    private fun drawMoving(context: GuiGraphics, mouse: Pair<Int, Int>, cx: Int, top: Int) {
        val w = box.w / menu; val h = box.h / menu
        confirm = Rect(box.x + (w - 16) * menu, box.y + (h - 16) * menu, 12 * menu, 12 * menu)
        cancel = Rect(confirm.x - 15 * menu, confirm.y, 12 * menu, 12 * menu)
        inArt(context, box.x, box.y) {
            dots(context, w, h)
            draw(context, if (mouse in confirm) "confirm_hover" else "confirm", w - 16, h - 16, 12, 12)
            draw(context, if (mouse in cancel) "cancel_hover" else "cancel", w - 31, h - 16, 12, 12)
        }
        val screenW = Minecraft.getInstance().window.width
        val x = if (cx + 110 * menu > screenW) cx - 110 * menu else cx + 20 * menu
        inArt(context, x, max(0, top - 32 * body - 36 * menu)) { dots(context, 90, 31) }
    }

    private fun dots(context: GuiGraphics, w: Int, h: Int) {
        context.fill(0, 0, w, h, 0x30FFFFFF)
        // White dashes on dark teal show up on any background. They creep along, to say "drag me".
        val step = (now() / 150 % 6).toInt()
        fun dash(at: Int) = if ((at + 6 - step) % 6 < 3) DOT else INK
        for (x in 0 until w) { context.fill(x, 0, x + 1, 1, dash(x)); context.fill(x, h - 1, x + 1, h, dash(w - x)) }
        for (y in 1 until h - 1) { context.fill(w - 1, y, w, y + 1, dash(y)); context.fill(0, y, 1, y + 1, dash(h - y)) }
    }

    /** Draws with one unit to an art pixel of the menu, from a corner given in screen pixels. */
    private inline fun inArt(context: GuiGraphics, x: Int, y: Int, draw: () -> Unit) {
        context.pose().pushPose()
        context.pose().translate(x.toFloat(), y.toFloat(), 0f)
        context.pose().scale(menu.toFloat(), menu.toFloat(), 1f)
        draw()
        context.flush()
        context.pose().popPose()
    }

    private fun write(context: GuiGraphics, text: String, x: Int, y: Int, lit: Boolean, colour: Int) {
        if (lit) context.drawString(font, text, x + 1, y + 1, SHADOW, false)
        context.drawString(font, text, x, y, if (lit) -1 else colour, false)
        context.flush()
    }

    private fun art(name: String) = TEXTURES.getOrPut(name) { ResourceLocation.fromNamespaceAndPath(StevesRotom.ID, "textures/gui/$name.png") }

    private fun draw(context: GuiGraphics, name: String, x: Int, y: Int, w: Int, h: Int, flipX: Boolean = false, flipY: Boolean = false) =
        context.blit(art(name), x, y, w, h, if (flipX) w.toFloat() else 0f, if (flipY) h.toFloat() else 0f, if (flipX) -w else w, if (flipY) -h else h, w, h)

    /** Stretches the middle of a picture and leaves its corners alone. */
    private fun stretch(context: GuiGraphics, name: String, x: Int, y: Int, w: Int, h: Int, artW: Int, artH: Int, edgeX: Int, edgeY: Int) {
        val across = listOf(Triple(0, 0, edgeX), Triple(edgeX, edgeX, w - 2 * edgeX), Triple(w - edgeX, artW - edgeX, edgeX))
        val down = listOf(Triple(0, 0, edgeY), Triple(edgeY, edgeY, h - 2 * edgeY), Triple(h - edgeY, artH - edgeY, edgeY))
        down.forEachIndexed { j, (dy, v, dh) ->
            across.forEachIndexed { i, (dx, u, dw) ->
                context.blit(art(name), x + dx, y + dy, dw, dh, u.toFloat(), v.toFloat(), if (i == 1) artW - 2 * edgeX else edgeX, if (j == 1) artH - 2 * edgeY else edgeY, artW, artH)
            }
        }
    }

    private fun rowWidth(row: Row) = font.width(row.label) + when {
        row.choice != null -> CHOICE + 4
        row.check != null || row.icon != null -> 18
        else -> 0
    }

    // ---- The mouse ----

    private fun mouse(): Pair<Int, Int> {
        val client = Minecraft.getInstance(); val window = client.window
        return (client.mouseHandler.xpos() * window.width / window.screenWidth).toInt() to (client.mouseHandler.ypos() * window.height / window.screenHeight).toInt()
    }

    private fun rowAt(mouse: Pair<Int, Int>): Int? {
        if (mouse !in box) return null
        val y = (mouse.second - box.y) / menu - 7
        return if (y < 0) null else (y / ROW).takeIf { it in rows.indices }
    }

    /** Whether the mouse is on the left half of a row's choice. */
    private fun isBack(mouse: Pair<Int, Int>) = (mouse.first - box.x) / menu < box.w / menu - 11 - CHOICE / 2

    /** The mouse moved with a button down, in the game's own units. True if it was moving Rotom. */
    fun drag(x: Double, y: Double): Boolean {
        val hold = held ?: return false
        if (page != Page.MOVING) return false
        val window = Minecraft.getInstance().window
        val (w, h) = window.width.toDouble() to window.height.toDouble()
        val side = max(32 * body, box.w / 2)
        moving = RotomSettings.Place(
            (x * window.guiScale - hold.first).coerceAtMost(w - side).coerceAtLeast(side.toDouble()) / w,
            (y * window.guiScale - hold.second).coerceAtMost(h - box.h).coerceAtLeast(42.0 * body) / h
        )
        return true
    }

    /** A click in the battle screen, in screen pixels. True if it was meant for Rotom. */
    fun click(at: Pair<Int, Int>, button: Int): Boolean {
        held = null
        if (button != 0 || settings.hidden) return false
        if (page == Page.MOVING) {
            when (at) {
                in confirm -> { settings.put(moving); page = Page.MAIN; say("I like it here!") }
                in cancel -> { page = Page.MAIN; say("Back where I was!", Mood.NORMAL) }
                in box, in figure -> held = at.first - (box.x + box.w / 2.0) to at.second - box.y.toDouble()
                else -> return false
            }
            return true
        }
        rowAt(at)?.let { rows[it].click(isBack(at)); return true }
        if (at in box) return true
        if (bubble?.contains(at) == true) {
            // Finish the line, or put it away once it has been read.
            val line = said ?: return true
            if (now() - saidAt < typing(line.text)) saidAt = now() - typing(line.text) - 1
            else if (line == reply && page != Page.WARNING) replyUntil = 0 else if (line == advice) advice = null
            return true
        }
        if (at in figure) { open = !open; if (!open) page = Page.MAIN; return true }
        return false
    }

    fun click(x: Double, y: Double, button: Int): Boolean {
        val scale = Minecraft.getInstance().window.guiScale
        return click((x * scale).toInt() to (y * scale).toInt(), button)
    }

    private const val LETTERS_PER_SECOND = 40
    private const val ZAP_FRAME = 70L
    private const val ZAP_LENGTH = 6 * ZAP_FRAME
    private const val ROW = 13
    private const val CHOICE = 56
    private const val BUBBLE_TEXT = 120
    private const val INK = 0xFF0F4650.toInt()
    private const val NUMBER = 0xFF1F8A9B.toInt()
    private const val SHADOW = 0xFFC54A19.toInt()
    private const val DOT = 0xFFFFFFFF.toInt()
    private val ARMS = listOf(1, 2, 1, 3)
    private val TEXTURES = HashMap<String, ResourceLocation>()

    private val ON = listOf("Let's get autobattling!", "Leave it to me!", "Time to battle!")
    private val OFF = listOf("Control back to you!", "Okay, you're up!", "Your turn to shine!")
    private val ADVICE_ON = listOf("I'll give you some tips!", "Advice coming right up!", "Two heads are better than one!")
    private val ADVICE_OFF = listOf("Okay, I'll keep quiet.", "You've got this!", "Call me if you need me!")
}
