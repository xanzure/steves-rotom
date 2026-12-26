package com.xanzure.stevesrotom.brain

/**
 * What has been seen so far in one battle. Create a new one for every battle:
 * servers customise movesets heavily, so nothing learned about a species in one
 * fight can be trusted in the next.
 */
class BattleMemory {

    val inference = BattleInference()

    /** Foe id -> the moves we have watched it use. */
    private val revealed = mutableMapOf<String, LinkedHashSet<MoveInfo>>()

    /**
     * Moves our own side has used. Side conditions are not sent to clients, so
     * this is the only way to know we already laid a hazard.
     */
    private val usedByUs = mutableSetOf<String>()

    /**
     * Records a move being used, in the order it happened.
     * @param ourSpeed our active Pokémon's effective Speed at that moment
     */
    fun observeMove(move: MoveInfo, userId: String, ours: Boolean, ourSpeed: Double?) {
        if (ours) usedByUs += move.id else revealed.getOrPut(userId) { LinkedHashSet() } += move
        inference.observeMove(move, userId, ours, ourSpeed)
    }

    fun revealedMoves(foe: FoeMon): List<MoveInfo> = revealed[foe.id].orEmpty().toList()

    fun weHaveUsed(moveId: String): Boolean = moveId in usedByUs
}
