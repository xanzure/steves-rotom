package com.xanzure.stevesrotom.brain

/**
 * What every move, ability and item is, read from Cobblemon's own battle engine.
 *
 * The file behind this is generated: `./gradlew :arena:exportMechanics`. Rules that
 * are code in the engine rather than data (what Technician does, say) live in
 * [Damage], [Speed] and [EndOfTurn]. The arena tests all of it against the engine.
 */
object Mechanics {

    class Entry(val id: String, private val fields: Map<String, String>) {
        operator fun get(key: String): String? = fields[key]
        fun has(key: String) = key in fields
        fun int(key: String): Int = fields[key]?.toInt() ?: 0
        private val flags = fields["flags"]?.split(',')?.toSet() ?: emptySet()
        fun set(key: String): Set<String> = if (key == "flags") flags else sets.getOrPut(key) { fields[key]?.split(',')?.toSet() ?: emptySet() }
        /** "1/2" as a fraction, or 0. */
        fun fraction(key: String): Double =
            fields[key]?.split('/')?.let { (n, d) -> n.toDouble() / d.toDouble() } ?: 0.0
        /** "atk:2,spe:-1" as a map. */
        fun stages(key: String): Map<String, Int> =
            fields[key]?.split(',')?.associate { it.substringBefore(':') to it.substringAfter(':').toInt() } ?: emptyMap()

        private val sets = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()
    }

    private val records: Map<String, Map<String, Entry>> by lazy {
        val stream = Mechanics::class.java.getResourceAsStream("/stevesrotom/mechanics.tsv")
            ?: error("mechanics.tsv is missing from the jar")
        stream.bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() }.map { it.split('\t') }.groupBy({ it[0] }) { parts ->
                Entry(parts[1], parts.drop(2).associate { it.substringBefore('=') to it.substringAfter('=') })
            }.mapValues { (_, entries) -> entries.associateBy { it.id } }
        }
    }

    private val NONE = Entry("", emptyMap())
    fun move(id: String): Entry = records.getValue("move")[id] ?: NONE
    fun ability(id: String?): Entry = records.getValue("ability")[id] ?: NONE
    fun item(id: String?): Entry = records.getValue("item")[id] ?: NONE
    fun species(id: String?): Entry = records.getValue("species")[id] ?: NONE
    fun canStillEvolve(species: String): Boolean = species in records.getValue("unevolved")

    private val infos = java.util.concurrent.ConcurrentHashMap<String, MoveInfo>()
    /** A move as the brain describes it, from the data alone. */
    fun info(id: String): MoveInfo = infos.getOrPut(id) {
        val e = move(id)
        MoveInfo(id, id, e["type"] ?: "normal", e["cat"] == "physical", (e["bp"] ?: "0").toDouble(), (e["acc"] ?: "-1").toDouble(), e.int("pri"))
    }
    val moveIds: Set<String> get() = records.getValue("move").keys
}
