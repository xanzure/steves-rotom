package com.xanzure.stevesrotom.brain

/** What never changes about a Pokémon during a battle, shared between all copies of it. */
class Sheet(
    /** Unique in the battle, and stable when the team's order changes. */
    val id: String, val level: Int, val maxHp: Int,
    /** Real stats without HP, by [StatId]. */
    val stats: Map<String, Int>,
    val moves: List<MoveInfo>,
    val weightKg: Double = 0.0, val gender: String = "", val friendship: Int = 255
)

/**
 * One Pokémon in a simulated battle. The maps and lists are never changed in place,
 * only replaced, so a copy can share them and costs next to nothing.
 */
class SimMon private constructor(val sheet: Sheet) {
    var hp = 0
        set(v) { field = v; cached = null }
    var status: String? = null
        set(v) { field = v; cached = null }
    /** Turns of sleep left, or how many bad poison hits it has taken. */
    var statusCount = 0
        set(v) { field = v; cached = null }
    /** Species id with its form, which some forms change for good. */
    var baseSpecies = ""
    var species = ""
        set(v) { field = v; cached = null }
    var baseTypes: List<String> = emptyList()
    var types: List<String> = emptyList()
        set(v) { field = v; cached = null }
    var baseAbility = ""
    var ability = ""
        set(v) { field = v; cached = null }
    var item = ""
        set(v) { field = v; cached = null }
    var lastItem = ""
    var stats: Map<String, Int> = sheet.stats
        set(v) { field = v; cached = null }
    var boosts: Map<String, Int> = emptyMap()
        set(v) { field = v; cached = null }
    /**
     * Temporary conditions.
     * What the number means depends on the condition. Mostly it is turns left, or 1 if it has no end.
     * Substitute: its HP. Confusion: moves left. Stockpile: layers. Protosynthesis and Quark Drive: 2 when
     * from Booster Energy. Two numbers in one: stall is counter * 10 + turns, lockedmove is real turns * 10 + turns.
     */
    var volatiles: Map<String, Int> = emptyMap()
        set(v) { field = v; cached = null }
    var moves: List<MoveInfo> = sheet.moves
    var pp: IntArray = IntArray(0)
    var basePp: IntArray = pp
    /** The move a Choice item, Outrage, Encore or a charging turn holds it to. */
    var choiceMove = ""
    var lockedMove = ""
    var encoreMove = ""
    var disabledMove = ""
    var lastMove = ""
    /** Moves tried and turns completed since coming in. */
    var moveActions = 0
    var activeTurns = 0
    var newlySwitched = true
    var fainted = false
    var hurtThisTurn = false
    var raisedThisTurn = false
    var loweredThisTurn = false
    /** Its stats just fell, which sets off an Eject Pack once the current action is over. */
    var ejecting = false
    var lastMoveFailed = false
    /** Damage of the last physical and special hit this turn, for Counter and Mirror Coat. */
    var physicalHit = 0
    var specialHit = 0
    /** Its types from before Roost took Flying away. */
    var typesBeforeRoost: List<String> = emptyList()
    var timesAttacked = 0
    /** Intrepid Sword and Dauntless Shield work once per battle. */
    var abilityUsed = false
    var transformed = false

    private var cached: Fighter? = null
    private var cachedSide: Map<String, Int>? = null
    private var cachedFallen = -1

    constructor(sheet: Sheet, species: String, types: List<String>, ability: String, item: String, pp: IntArray) : this(sheet) {
        hp = sheet.maxHp
        baseSpecies = species; this.species = species
        baseTypes = types; this.types = types
        baseAbility = ability; this.ability = ability
        this.item = item
        this.pp = pp; basePp = pp
    }

    val id get() = sheet.id
    /** Only Terapagos changes this in battle. */
    var maxHp = sheet.maxHp
        set(v) { field = v; cached = null }
    val alive get() = hp > 0 && !fainted
    fun has(volatile: String) = volatiles.isNotEmpty() && volatile in volatiles
    fun hasType(type: String) = type in types
    fun boost(stat: String) = if (boosts.isEmpty()) 0 else boosts[stat] ?: 0

    /** This Pokémon as the damage formula wants it. */
    fun fighter(side: SimSide): Fighter {
        cached?.let { if (cachedSide === side.conditions && cachedFallen == side.fainted) return it }
        return Fighter(
            species, types, sheet.level, hp, maxHp, stats, boosts, status, ability, item, volatiles.keys,
            sheet.weightKg, sheet.gender, sheet.friendship, null, types, side.conditions, side.fainted,
            if (status == BattleMath.TOXIC) statusCount else 0
        ).also { cached = it; cachedSide = side.conditions; cachedFallen = side.fainted }
    }

    fun copy() = SimMon(sheet).also {
        it.maxHp = maxHp; it.hp = hp; it.status = status; it.statusCount = statusCount
        it.baseSpecies = baseSpecies; it.species = species; it.baseTypes = baseTypes; it.types = types
        it.baseAbility = baseAbility; it.ability = ability; it.item = item; it.lastItem = lastItem
        it.stats = stats; it.boosts = boosts; it.volatiles = volatiles
        it.moves = moves; it.pp = pp; it.basePp = basePp
        it.choiceMove = choiceMove; it.lockedMove = lockedMove; it.encoreMove = encoreMove; it.disabledMove = disabledMove; it.lastMove = lastMove
        it.moveActions = moveActions; it.activeTurns = activeTurns; it.newlySwitched = newlySwitched; it.fainted = fainted
        it.hurtThisTurn = hurtThisTurn; it.raisedThisTurn = raisedThisTurn; it.loweredThisTurn = loweredThisTurn
        it.physicalHit = physicalHit; it.specialHit = specialHit; it.typesBeforeRoost = typesBeforeRoost
        it.lastMoveFailed = lastMoveFailed; it.timesAttacked = timesAttacked; it.abilityUsed = abilityUsed; it.transformed = transformed
        it.cached = cached; it.cachedSide = cachedSide; it.cachedFallen = cachedFallen
    }
}

/** One player's half. The Pokémon on the field is always the first of [mons], as in the engine. */
class SimSide(val mons: Array<SimMon>) {
    /** Hazards, screens and so on, with their layers. */
    var conditions: Map<String, Int> = emptyMap()
    /** Turns left for those that end by themselves. */
    var timers: Map<String, Int> = emptyMap()
    /** Turns until a wish comes true, and how much it heals. */
    var wishTurns = 0
    var wishHp = 0
    /** Healing Wish or Lunar Dance waits for the next Pokémon. */
    var healingWish = ""
    /** Future Sight's turns left, the move, and who used it. */
    var futureTurns = 0
    var futureMove = ""
    var futureSource = ""
    var fainted = 0
    var request = Request.MOVE
    /** Why it has to switch: "" after fainting, otherwise the move, such as "uturn". */
    var switchReason = ""

    val active get() = mons[0]
    val left get() = mons.count { !it.fainted }
    fun canSwitch() = (1 until mons.size).any { !mons[it].fainted }

    fun copy() = SimSide(Array(mons.size) { mons[it].copy() }).also {
        it.conditions = conditions; it.timers = timers; it.wishTurns = wishTurns; it.wishHp = wishHp; it.healingWish = healingWish
        it.futureTurns = futureTurns; it.futureMove = futureMove; it.futureSource = futureSource
        it.fainted = fainted; it.request = request; it.switchReason = switchReason
    }
}

enum class Request { MOVE, SWITCH, WAIT }

/** Something still to happen this turn. */
class SimAction(val kind: Kind, val side: Int, val monId: String = "", val move: MoveInfo? = null,
    /** Custap Berry or Quick Claw lets it act first within its priority. */
    val early: Boolean = false) {
    enum class Kind { SWITCH, MOVE, RESIDUAL, ENTER }
}

/** A whole battle. [copy] it before playing a turn to keep the original. */
class SimState(val sides: Array<SimSide>) {
    var turn = 1
    var field = Field()
    var weatherTurns = 0
    var terrainTurns = 0
    var roomTurns: Map<String, Int> = emptyMap()
    /** What was still to come when the turn stopped for a switch. */
    var queue: List<SimAction> = emptyList()
    /** The winning side, [TIE], or null while it is still going. */
    var winner: Int? = null

    fun copy() = SimState(arrayOf(sides[0].copy(), sides[1].copy())).also {
        it.turn = turn; it.field = field; it.weatherTurns = weatherTurns; it.terrainTurns = terrainTurns
        it.roomTurns = roomTurns; it.queue = queue; it.winner = winner
    }

    companion object { const val TIE = -1 }
}

/** Every random draw of a simulated battle. [next] gives a whole number from 0 up to [n], not including it. */
fun interface Dice {
    fun next(n: Int): Int
    fun chance(numerator: Int, denominator: Int) = next(denominator) < numerator
}
