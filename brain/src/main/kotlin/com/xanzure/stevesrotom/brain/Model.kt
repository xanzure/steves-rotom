package com.xanzure.stevesrotom.brain

/**
 * What the brain is allowed to see, as plain data.
 *
 * Nothing in this module knows about Minecraft, Cobblemon or Showdown. The mod
 * builds these from the live client and the arena builds them from a simulated
 * battle, so both exercise exactly the same decision code.
 *
 * Types, stats and statuses are Showdown ids: "fire", "atk", "par".
 */
object StatId {
    const val HP = "hp"
    const val ATK = "atk"
    const val DEF = "def"
    const val SPA = "spa"
    const val SPD = "spd"
    const val SPE = "spe"
}

data class MoveInfo(
    val id: String,
    val name: String,
    val type: String,
    val physical: Boolean,
    val power: Double,
    /** Percent. Moves that cannot miss are negative, as Cobblemon stores them. */
    val accuracy: Double,
    val priority: Int,
    /** A status move, which never deals damage directly. */
    val status: Boolean = Mechanics.move(id)["cat"].let { if (it == null) power <= 0.0 else it == "status" }
) {
    /** Everything else the engine says about this move. Empty for moves it does not have. */
    val data: Mechanics.Entry get() = entry ?: Mechanics.move(id).also { entry = it }
    /** Looked up once, because simulating battles asks for it all the time. */
    @Transient private var entry: Mechanics.Entry? = null
}

/** One of the four buttons on the move screen. */
data class MoveSlot(val move: MoveInfo, val pp: Int, val disabled: Boolean) {
    val usable: Boolean get() = !disabled && pp != 0
}

/** One of our own Pokémon. Everything about it is known exactly. */
data class OwnMon(
    val id: String,
    val name: String,
    val types: List<String>,
    val level: Int,
    val hp: Double,
    val maxHp: Int,
    /** Real stats before stages, by [StatId]. */
    val stats: Map<String, Int>,
    val status: String?,
    /** Stat stages. Empty for anything on the bench. */
    val boosts: Map<String, Int>,
    val moves: List<MoveInfo>,
    /** Showdown species id, form included. */
    val species: String = "",
    val ability: String = "",
    val item: String = "",
    /** Temporary conditions such as "leechseed", by Showdown id. */
    val volatiles: Set<String> = emptySet(),
    val weightKg: Double = 0.0,
    val gender: String = "",
    val friendship: Int = 255,
    val tera: String? = null,
    val originalTypes: List<String> = types,
    val toxicTurns: Int = 0,
    /** It has not had a turn since coming in, which Fake Out needs. */
    val firstTurnOut: Boolean = true
) {
    val hpPercent: Double get() = if (maxHp <= 0) 0.0 else hp / maxHp * 100.0
    fun stat(id: String): Int = stats[id] ?: 1
    fun stage(id: String): Int = boosts[id] ?: 0
}

/** The opposing Pokémon. Only what is public or has been revealed. */
data class FoeMon(
    val id: String,
    val name: String,
    val types: List<String>,
    val level: Int,
    val baseStats: Map<String, Int>,
    val hpPercent: Double,
    val status: String?,
    val boosts: Map<String, Int>,
    /** Showdown species id, form included. */
    val species: String = "",
    /** Every ability it could have. Just one when it has been revealed or there is no choice. */
    val abilities: List<String> = emptyList(),
    /** Its item: null while unknown, "" once it is known to hold nothing. */
    val item: String? = null,
    val volatiles: Set<String> = emptySet(),
    val weightKg: Double = 0.0,
    val gender: String = "",
    val tera: String? = null,
    val originalTypes: List<String> = types,
    val toxicTurns: Int = 0,
    val firstTurnOut: Boolean = true,
    /** False for a wild Pokémon, which has no effort values. */
    val trained: Boolean = true
) {
    fun stage(id: String): Int = boosts[id] ?: 0
    val knownAbility: String? get() = abilities.singleOrNull()
}

/** Everything needed to make one decision. */
data class BattleView(
    val active: OwnMon,
    val moves: List<MoveSlot>,
    /** Living teammates that are not on the field. */
    val bench: List<OwnMon>,
    val foe: FoeMon,
    /** How many Pokémon the opponent brought, or null if that is not known. */
    val foeTeamSize: Int?,
    val field: Field = Field(),
    /** Screens, hazards and so on, with their layers. */
    val ourSide: Map<String, Int> = emptyMap(),
    val theirSide: Map<String, Int> = emptyMap(),
    val ourFainted: Int = 0,
    val theirFainted: Int = 0
)

/** Move lookup, supplied by whichever host is running the brain. */
class MoveDex(moves: Collection<MoveInfo>) {
    private val byId = moves.associateBy { it.id }

    /** Sorted, so that searches do not depend on the order the host loaded moves in. */
    val all: List<MoveInfo> = byId.values.sortedBy { it.id }

    operator fun get(id: String): MoveInfo? = byId[id]
}
