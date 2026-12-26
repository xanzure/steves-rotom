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

    /** Tells the memory about something that happened, in order. */
    fun observe(event: BattleEvent) {
        // Struggle is what is left when a Pokémon has no moves, not one of its four.
        if (event is BattleEvent.Used && !event.ours && event.move.id != "struggle") {
            revealed.getOrPut(event.user) { LinkedHashSet() } += event.move
        }
        inference.observe(event)
    }

    fun revealedMoves(foe: FoeMon): List<MoveInfo> = revealed[foe.id].orEmpty().toList()
}
