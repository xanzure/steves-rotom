package com.xanzure.stevesrotom.brain

/**
 * Follows a live battle through its messages, because Cobblemon sends clients no
 * weather, screens, items or abilities in any other form.
 *
 * It reads translation keys, never text, so the game's language does not matter.
 * [read] turns each message into the [BattleEvent]s it stands for and remembers the
 * rest. The arena does not need this: there the engine can simply be asked.
 */
class BattleTracker {

    /**
     * One argument of a message.
     * @param id its last word as a Showdown id: "leftovers", "icepunch"
     * @param mon the Pokémon it names, or null
     * @param ours whose side it names, or null when it names neither
     */
    data class Arg(val id: String, val mon: String? = null, val ours: Boolean? = null)

    /** Everything about one side that messages reveal. */
    class Side {
        val conditions = mutableMapOf<String, Int>()
        /** Conditions on the active Pokémon, dropped when it leaves. */
        val volatiles = mutableSetOf<String>()
        var toxicTurns = 0
        var hasActed = false
        var fainted = 0
        /** New type after Soak, Protean and the like. */
        var types: List<String>? = null

        /** The turn each of [conditions] and [volatiles] began. */
        val began = mutableMapOf<String, Int>()
        /** The Pokémon on the field, once a message or [BattleTracker.cameIn] has said which. */
        var out: String? = null; internal set
        internal var down = false
        /** The move Disable or Cursed Body blocks. */
        var disabled = ""
        /** Times Heal Bell has cured the whole team. */
        var bells = 0
        /** Who made a wish, and when. */
        var wisher = ""
        var wishTurn = -9

        internal fun cameIn() {
            out = null
            began -= volatiles
            volatiles.clear()
            toxicTurns = 0
            hasActed = false
            types = null
        }
    }

    /** What one Pokémon on either side has done. */
    class Notes {
        /** Uses of each of its own moves, by what they cost. */
        val used = mutableMapOf<String, Int>()
        var lastMove = ""
        var lastMoveTurn = 0
        /** How many turns in a row it has used [lastMove]. */
        var streak = 0
        /** Turns it has tried to act since it last came in, and the last of them. */
        var actions = 0
        var actedTurn = -1
        var cameInTurn = 0
        /** Turns it has slept through. */
        var asleep = 0
        var fainted = false
        /** The move it is charging, or "". */
        var charging = ""
        var transformed = false
        /** Protect and the like that worked in a row, and when the last one did. */
        var protects = 0
        var protectTurn = -9
        /** Its Protosynthesis or Quark Drive came from Booster Energy, so it stays. */
        var boosted = false
        /** It has lost its item since coming in, for Unburden. */
        var lostItem = false

        internal fun act(turn: Int) { if (actedTurn != turn) { actedTurn = turn; actions++ } }
    }

    private val notes = mutableMapOf<String, Notes>()
    fun notes(mon: String): Notes = notes.getOrPut(mon) { Notes() }

    /** 0 until the first turn begins. */
    var turn = 0; private set
    /** Pokémon that replace fainted ones come in when the turn is over, so what they start counts from the next one. */
    private var late = false
    private val now get() = if (late) turn + 1 else turn
    private var lastUser = ""
    /** The turn the weather, terrain and each room began. */
    val began = mutableMapOf<String, Int>()

    var weather = ""; private set
    var terrain = ""; private set
    private val rooms = mutableSetOf<String>()
    val field: Field get() = Field(weather, terrain, rooms.toSet())
    val ours = Side()
    val theirs = Side()

    private val abilities = mutableMapOf<String, String>()
    private val items = mutableMapOf<String, String>()
    private val teras = mutableMapOf<String, String>()

    /** What is known about one Pokémon: null for nothing, "" for an item that is gone. */
    fun ability(mon: String): String? = abilities[mon]
    fun item(mon: String): String? = items[mon]
    fun tera(mon: String): String? = teras[mon]

    private enum class Cause { NOTHING, MOVE, EFFECT }
    /** What the next change in HP is due to. Messages about effects come just before it. */
    private var cause = Cause.NOTHING

    /** @param key without its "cobblemon." prefix, such as "battle.weather.raindance.start" */
    fun read(key: String, args: List<Arg>, move: (String) -> MoveInfo?): List<BattleEvent> {
        val parts = key.split('.')
        if (parts[0] == "status") return status(parts, args)
        if (parts[0] != "battle" || parts.size < 2) return emptyList()
        val what = parts.getOrNull(2) ?: ""
        val who = args.getOrNull(0)
        val second = args.getOrNull(1)
        val side = who?.ours?.let { if (it) ours else theirs }

        when (parts[1]) {
            "used_move", "used_move_on" -> {
                cause = Cause.MOVE
                side?.hasActed = true
                val used = second?.let { move(it.id) } ?: return listOf(BattleEvent.Changed)
                if (who?.mon == null) return listOf(BattleEvent.Changed)
                notes(who.mon).let {
                    // A second move in one turn was called by the first, as Sleep Talk does, so it may not know it.
                    if (it.lastMove.isEmpty() || it.lastMoveTurn != turn) {
                        it.streak = if (it.lastMove == used.id && it.lastMoveTurn == turn - 1) it.streak + 1 else 1
                        // The second half of Fly and the rest of Outrage were paid for by the first use.
                        val paid = it.charging == used.id || used.id in RAMPAGES && it.streak > 1
                        if (!it.transformed && !paid) it.used.merge(used.id, 1, Int::plus)
                        it.lastMove = used.id
                        it.lastMoveTurn = turn
                        it.act(turn)
                        if (!used.data.has("stalls")) it.protects = 0
                        if (used.id == "wish") side?.let { s -> s.wisher = who.mon; s.wishTurn = turn }
                    }
                    lastUser = who.mon
                    it.charging = ""
                }
                return listOf(BattleEvent.Used(who.mon, who.ours == true, used))
            }
            "crit", "crit_spread" -> return listOf(BattleEvent.Crit)
            "damage", "heal", "sethp" -> {
                cause = Cause.EFFECT
                revealedByHp(what, who, second)
                if (parts[1] == "damage" && what == "confusion") who?.mon?.let { notes(it).act(turn) }
                if (parts[1] == "heal" && what == "poisonheal") side?.let { it.toxicTurns++ }
                if (parts[1] == "heal" && what == "wish") side?.wishTurn = -9
                return emptyList()
            }
            "cant" -> { side?.hasActed = true; who?.mon?.let { notes(it).act(turn); notes(it).protects = 0 }; return emptyList() }
            "fainted" -> { side?.let { it.fainted++; it.down = true }; who?.mon?.let { notes(it).fainted = true }; return emptyList() }
            "turn" -> { who?.id?.toIntOrNull()?.let { turn = it; late = false }; return emptyList() }
            "fail" -> {
                notes(lastUser).protects = 0
                if (notes(lastUser).lastMove == "wish") listOf(ours, theirs).firstOrNull { it.wisher == lastUser && it.wishTurn == turn }?.wishTurn = -9
                return emptyList()
            }
            "singleturn" -> { who?.mon?.let { if (Mechanics.move(notes(it).lastMove).has("stalls")) { notes(it).protects++; notes(it).protectTurn = turn } }; return emptyList() }
            "prepare" -> {
                // These don't wait in the right weather, though the message still comes.
                val now = when (who?.mon?.let { notes(it).lastMove }) { "solarbeam", "solarblade" -> weather in SUN; "electroshot" -> weather in RAIN; else -> false }
                if (!now) who?.mon?.let { notes(it).charging = notes(it).lastMove }; return emptyList() }
            "weather" -> {
                val stage = parts.getOrNull(3)
                if (stage == "start") began["weather"] = now
                weather = if (stage == "end") "" else what
                return if (stage == "upkeep") emptyList() else listOf(BattleEvent.Changed)
            }
            "fieldstart" -> if (what.endsWith("terrain")) { terrain = what; began["terrain"] = now } else { rooms += what; began[what] = now }
            "fieldend" -> if (what.endsWith("terrain")) { if (terrain == what) terrain = "" } else rooms -= what
            "sidestart", "sideend" -> {
                val target = if (what == "ally") ours else theirs
                val id = parts.getOrNull(3) ?: ""
                if (parts[1] == "sideend") { target.conditions -= id; target.began -= id }
                else target.began.putIfAbsent(id, now).also { target.conditions[id] = ((target.conditions[id] ?: 0) + 1).coerceAtMost(LAYERS[id] ?: 1) }
            }
            "switch" -> cameIn((if (what == "self") who else second)?.mon, what == "self", true)
            "dragged_out" -> who?.ours?.let { cameIn(who.mon, it, true) }
            "start" -> start(what, side, who, second, args)
            "end" -> side?.let { it.volatiles -= if (what in TRAPS) "partiallytrapped" else PARADOX.firstOrNull(what::startsWith) ?: what }
            "singlemove" -> side?.let { it.volatiles += what }
            "terastallize" -> if (who?.mon != null && second != null) teras[who.mon] = second.id
            "transform", "endability" -> who?.mon?.let { abilities -= it; if (parts[1] == "transform") notes(it).transformed = true }
            "ability" -> ability(what, args)
            "item" -> item(what, args)
            "enditem" -> who?.mon?.let { 
                items[it] = ""
                notes(it).lostItem = true
                if (second?.id == "boosterenergy") notes(it).boosted = true
                if (what == "powerherb" || second?.id == "powerherb") notes(it).charging = ""
            }
            "activate" -> when (what) {
                "courtchange" -> {
                    val swap = ours.conditions.toMap()
                    ours.conditions.clear(); ours.conditions += theirs.conditions
                    theirs.conditions.clear(); theirs.conditions += swap
                }
                "healbell", "aromatherapy" -> side?.let { it.bells++ }
                in TRAPS -> side?.let { it.volatiles += "partiallytrapped"; it.began["partiallytrapped"] = turn }
                // Whoever touched it gets the ability.
                "mummy", "lingeringaroma" -> second?.mon?.let { abilities[it] = what }
                "skillswap", "wanderingspirit" -> if (who?.mon != null && second?.mon != null) {
                    val (one, other) = abilities.remove(who.mon) to abilities.remove(second.mon)
                    one?.let { abilities[second.mon] = it }
                    other?.let { abilities[who.mon] = it }
                }
            }
            in QUIET -> return emptyList()
        }
        return listOf(BattleEvent.Changed)
    }

    /** Call when [mon] is seen on the field, in case the message about it didn't say which one it was. */
    fun cameIn(mon: String, isOurs: Boolean) = cameIn(mon, isOurs, false)

    private fun cameIn(mon: String?, isOurs: Boolean, announced: Boolean) {
        val side = if (isOurs) ours else theirs
        if (announced) {
            if (side.down) late = true
            side.down = false
            side.cameIn()
            // Whoever held the other in Whirlpool or the like is gone.
            (if (isOurs) theirs else ours).volatiles -= "partiallytrapped"
        }
        if (mon == null || side.out == mon) return
        side.out = mon
        notes(mon).let { it.actions = 0; it.cameInTurn = turn; it.lastMove = ""; it.charging = ""; it.transformed = false; it.protects = 0; it.boosted = false; it.lostItem = false }
    }

    /** A change in HP: points for our side, percent for theirs. */
    fun hp(mon: String, isOurs: Boolean, left: Double): BattleEvent {
        val byMove = cause == Cause.MOVE
        // A second hit of the same move, or anything unannounced, is not worth guessing about.
        cause = Cause.NOTHING
        return BattleEvent.Hp(mon, isOurs, left, byMove)
    }

    private fun status(parts: List<String>, args: List<Arg>): List<BattleEvent> {
        val side = args.firstOrNull()?.ours?.let { if (it) ours else theirs }
        return when (parts.getOrNull(2)) {
            "hurt" -> {
                cause = Cause.EFFECT
                // Bad poison reads as ordinary poison here. For that the count simply isn't used.
                if (parts[1] == "poison") side?.let { it.toxicTurns++ }
                emptyList()
            }
            "is" -> { side?.hasActed = true; args.firstOrNull()?.mon?.let { notes(it).act(turn); notes(it).protects = 0 }; if (parts[1] == "sleep") args.firstOrNull()?.mon?.let { notes(it).asleep++ }; emptyList() }
            else -> { side?.toxicTurns = 0; args.firstOrNull()?.mon?.let { notes(it).asleep = 0 }; listOf(BattleEvent.Changed) }
        }
    }

    private fun start(what: String, side: Side?, who: Arg?, second: Arg?, args: List<Arg>) {
        when {
            what == "typechange" -> second?.let { side?.types = listOf(it.id); side?.volatiles?.add("typechanged") }
            // "%1 cut its own HP and put a curse on %2" is about the second one.
            what == "curse" -> args.getOrNull(1)?.ours?.let { (if (it) ours else theirs).volatiles += "curse" }
            else -> (PARADOX.firstOrNull(what::startsWith) ?: what).let { side?.volatiles?.add(it); side?.began?.set(it, now) }
        }
        if (what == "disable") side?.disabled = second?.id ?: ""
        // These last a turn longer on someone who has already moved.
        if (what in setOf("encore", "taunt") && who?.mon?.let { notes(it).actedTurn } == turn) side?.began?.set(what, turn + 1)
        // It lasts two turns when it comes from Psychic Noise, instead of five.
        if (what == "healblock" && notes(lastUser).lastMove == "psychicnoise") side?.began?.set("healblock", now - 3)
        if (what == "flashfire") who?.mon?.let { abilities[it] = "flashfire" }
    }

    private fun ability(what: String, args: List<Arg>) {
        val mon = args.getOrNull(0)?.mon ?: return
        when (what) {
            // Calyrex announces parts of As One as if they were abilities of their own.
            "generic", "replace" -> args.getOrNull(1)?.id?.takeIf { Mechanics.ability(it).id == it }?.let { abilities[mon] = it }
            "trace" -> args.getOrNull(2)?.let { traced ->
                abilities[mon] = traced.id
                args[1].mon?.let { abilities[it] = traced.id }
            }
            "sturdy", "unnerve", "anticipation", "magicbounce" -> abilities[mon] = what
        }
    }

    private fun item(what: String, args: List<Arg>) {
        val mon = args.getOrNull(0)?.mon ?: return
        val item = args.getOrNull(1)?.id ?: return
        items[mon] = if (what == "eat") "" else item
        notes(mon).lostItem = what == "eat"
        if (what == "thief" || what == "bestow") args.getOrNull(2)?.mon?.let { items[it] = "" }
    }

    /** "%1 restored a little HP using its Leftovers!" */
    private fun revealedByHp(what: String, who: Arg?, second: Arg?) {
        when (what) {
            // These two berries hurt whoever hit their holder.
            "leftovers", "item" -> if (second?.id !in setOf("jabocaberry", "rowapberry") && who?.mon != null && second != null && items[who.mon] != "") items[who.mon] = second.id
            "lifeorb" -> who?.mon?.let { items[it] = "lifeorb" }
            "rockyhelmet" -> second?.mon?.let { items[it] = "rockyhelmet" }
        }
    }

    internal companion object {
        val LAYERS = mapOf("spikes" to 3, "toxicspikes" to 2)
        val RAMPAGES = setOf("outrage", "petaldance", "thrash", "ragingfury")
        val TRAPS = setOf("bind", "clamp", "firespin", "infestation", "magmastorm", "sandtomb", "snaptrap", "thundercage", "whirlpool", "wrap")
        val SUN = setOf("sunnyday", "desolateland")
        val RAIN = setOf("raindance", "primordialsea")
        val PARADOX = listOf("protosynthesis", "quarkdrive")
        /** Messages that change nothing a calculation depends on. */
        val QUIET = setOf(
            "superEffective", "superEffective_spread", "resisted", "resisted_spread", "hit_count", "hit_count_singular", "immune",
            "missed", "nothing", "damage_dealt", "center", "block", "recharge", "withdraw", "crash",
            "waiting", "win", "lose", "flee", "forfeit", "ui"
        )
    }
}
