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
    val priority: Int
)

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
    val moves: List<MoveInfo>
) {
    val hpPercent: Double get() = if (maxHp <= 0) 0.0 else hp / maxHp * 100.0
    fun stat(id: String): Int = stats[id] ?: 1
    fun stage(id: String): Int = boosts[id] ?: 0
}

/** The opposing Pokémon. Only what is public; its real stats, item and ability are not. */
data class FoeMon(
    val id: String,
    val name: String,
    val types: List<String>,
    val level: Int,
    val baseStats: Map<String, Int>,
    val hpPercent: Double,
    val status: String?,
    val boosts: Map<String, Int>
) {
    fun stage(id: String): Int = boosts[id] ?: 0
}

/** Everything needed to make one decision. */
data class BattleView(
    val active: OwnMon,
    val moves: List<MoveSlot>,
    /** Living teammates that are not on the field. */
    val bench: List<OwnMon>,
    val foe: FoeMon,
    /** How many Pokémon the opponent brought, or null if that is not known. */
    val foeTeamSize: Int?
)

/** Move lookup, supplied by whichever host is running the brain. */
class MoveDex(moves: Collection<MoveInfo>) {
    private val byId = moves.associateBy { it.id }

    /** Sorted, so that searches do not depend on the order the host loaded moves in. */
    val all: List<MoveInfo> = byId.values.sortedBy { it.id }

    operator fun get(id: String): MoveInfo? = byId[id]
}
