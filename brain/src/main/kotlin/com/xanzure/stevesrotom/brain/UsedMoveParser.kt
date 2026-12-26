package com.xanzure.stevesrotom.brain

/**
 * Reads "Weavile used Ice Punch on Garchomp!" out of the battle log.
 *
 * Built from the game's own translation templates, such as `%1$s used %2$s!`, so
 * it works in any language the client is set to.
 */
class UsedMoveParser(templates: List<String>) {

    data class UsedMove(val user: String, val move: String)

    /**
     * Most placeholders first. The short template also matches the long message,
     * and would read the move as "Ice Punch on Garchomp".
     */
    private val patterns = templates
        .map { it.split(PLACEHOLDER) }
        .sortedByDescending { it.size }
        .map { parts -> Regex("^" + parts.joinToString("(.+?)") { Regex.escape(it) } + "$") }

    fun parse(line: String): UsedMove? = patterns.firstNotNullOfOrNull { it.find(line.trim()) }
        ?.groupValues?.takeIf { it.size > 2 }?.let { UsedMove(it[1], it[2].trim()) }

    private companion object {
        val PLACEHOLDER = Regex("%\\d+\\\$s")
    }
}
