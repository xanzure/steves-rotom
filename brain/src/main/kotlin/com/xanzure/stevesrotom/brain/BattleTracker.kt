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

        internal fun cameIn() {
            volatiles.clear()
            toxicTurns = 0
            hasActed = false
            types = null
        }
    }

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
                return listOf(BattleEvent.Used(who.mon, who.ours == true, used))
            }
            "crit", "crit_spread" -> return listOf(BattleEvent.Crit)
            "damage", "heal", "sethp" -> {
                cause = Cause.EFFECT
                revealedByHp(what, who, second)
                return emptyList()
            }
            "cant" -> { side?.hasActed = true; return emptyList() }
            "fainted" -> { side?.let { it.fainted++ }; return emptyList() }
            "weather" -> {
                val stage = parts.getOrNull(3)
                weather = if (stage == "end") "" else what
                return if (stage == "upkeep") emptyList() else listOf(BattleEvent.Changed)
            }
            "fieldstart" -> if (what.endsWith("terrain")) terrain = what else rooms += what
            "fieldend" -> if (what.endsWith("terrain")) { if (terrain == what) terrain = "" } else rooms -= what
            "sidestart", "sideend" -> {
                val target = if (what == "ally") ours else theirs
                val id = parts.getOrNull(3) ?: ""
                if (parts[1] == "sideend") target.conditions -= id
                else target.conditions[id] = ((target.conditions[id] ?: 0) + 1).coerceAtMost(LAYERS[id] ?: 1)
            }
            "switch" -> (if (what == "self") ours else theirs).cameIn()
            "dragged_out" -> side?.cameIn()
            "start" -> start(what, side, who, second, args)
            "end" -> side?.let { it.volatiles -= PARADOX.firstOrNull(what::startsWith) ?: what }
            "singlemove" -> side?.let { it.volatiles += what }
            "terastallize" -> if (who?.mon != null && second != null) teras[who.mon] = second.id
            "transform", "endability" -> who?.mon?.let { abilities -= it }
            "ability" -> ability(what, args)
            "item" -> item(what, args)
            "enditem" -> who?.mon?.let { items[it] = "" }
            "activate" -> if (what == "courtchange") {
                val swap = ours.conditions.toMap()
                ours.conditions.clear(); ours.conditions += theirs.conditions
                theirs.conditions.clear(); theirs.conditions += swap
            }
            in QUIET -> return emptyList()
        }
        return listOf(BattleEvent.Changed)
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
                if (parts[1] == "poisonbadly") side?.let { it.toxicTurns++ }
                emptyList()
            }
            "is" -> { side?.hasActed = true; emptyList() }
            else -> { side?.toxicTurns = 0; listOf(BattleEvent.Changed) }
        }
    }

    private fun start(what: String, side: Side?, who: Arg?, second: Arg?, args: List<Arg>) {
        when {
            what == "typechange" -> second?.let { side?.types = listOf(it.id); side?.volatiles?.add("typechanged") }
            // "%1 cut its own HP and put a curse on %2" is about the second one.
            what == "curse" -> args.getOrNull(1)?.ours?.let { (if (it) ours else theirs).volatiles += "curse" }
            else -> side?.volatiles?.add(PARADOX.firstOrNull(what::startsWith) ?: what)
        }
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
        if (what == "thief" || what == "bestow") args.getOrNull(2)?.mon?.let { items[it] = "" }
    }

    /** "%1 restored a little HP using its Leftovers!" */
    private fun revealedByHp(what: String, who: Arg?, second: Arg?) {
        when (what) {
            "leftovers", "item" -> if (who?.mon != null && second != null && items[who.mon] != "") items[who.mon] = second.id
            "lifeorb" -> who?.mon?.let { items[it] = "lifeorb" }
            "rockyhelmet" -> second?.mon?.let { items[it] = "rockyhelmet" }
        }
    }

    private companion object {
        val LAYERS = mapOf("spikes" to 3, "toxicspikes" to 2)
        val PARADOX = listOf("protosynthesis", "quarkdrive")
        /** Messages that change nothing a calculation depends on. */
        val QUIET = setOf(
            "superEffective", "superEffective_spread", "resisted", "resisted_spread", "hit_count", "hit_count_singular", "immune",
            "missed", "fail", "nothing", "turn", "damage_dealt", "center", "prepare", "block", "recharge", "withdraw", "crash",
            "singleturn", "waiting", "win", "lose", "flee", "forfeit", "ui"
        )
    }
}
