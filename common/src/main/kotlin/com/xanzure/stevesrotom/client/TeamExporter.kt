package com.xanzure.stevesrotom.client

import com.cobblemon.mod.common.client.CobblemonClient
import com.cobblemon.mod.common.pokemon.Pokemon
import com.google.gson.GsonBuilder
import com.xanzure.stevesrotom.StevesRotom
import net.minecraft.core.registries.BuiltInRegistries
import java.io.File

/**
 * Dumps the player's party and any synced PC boxes to a JSON file, so the roster can
 * be read outside the game (e.g. to talk through team comps). Read-only client state;
 * nothing is written back to the server.
 *
 * The PC is only as complete as what the server has streamed to the client — open the
 * PC once to make sure every box is present before exporting.
 */
object TeamExporter {
    private val GSON = GsonBuilder().setPrettyPrinting().create()
    const val RELATIVE_PATH = "stevesrotom/party_export.json"

    /** @return the written file, or null if there was nothing/no player. */
    fun export(): File? {
        val storage = runCatching { CobblemonClient.storage }.getOrNull() ?: return null

        val party = storage.party.slots.filterNotNull().map { pokemonData(it) }
        val pc = storage.pcStores.values.flatMap { pcStore ->
            pcStore.boxes.flatMapIndexed { boxIndex, box ->
                box.slots.filterNotNull().map { pokemonData(it) + ("box" to (boxIndex + 1)) }
            }
        }
        if (party.isEmpty() && pc.isEmpty()) return null

        val payload = linkedMapOf(
            "exportedAt" to System.currentTimeMillis(),
            "partyCount" to party.size,
            "pcCount" to pc.size,
            "party" to party,
            "pc" to pc
        )

        val file = File(RELATIVE_PATH).absoluteFile
        return try {
            file.parentFile?.mkdirs()
            file.writeText(GSON.toJson(payload))
            StevesRotom.LOGGER.info("Exported {} party + {} PC Pokemon to {}", party.size, pc.size, file.path)
            file
        } catch (e: Exception) {
            StevesRotom.LOGGER.error("Failed to export party/PC", e)
            null
        }
    }

    private fun pokemonData(p: Pokemon): Map<String, Any?> = linkedMapOf(
        "species" to safe { p.species.name },
        "form" to safe { p.form.name }?.takeIf { it.lowercase() != "normal" },
        "level" to safe { p.level },
        "gender" to safe { p.gender.name.lowercase() },
        "shiny" to safe { p.shiny },
        "nature" to safe { p.nature.displayName.substringAfterLast('.') },
        "ability" to safe { p.ability.name },
        "teraType" to safe { p.teraType.id.path },
        "types" to safe { p.types.map { it.name } },
        "heldItem" to safe {
            p.heldItem().takeIf { !it.isEmpty }?.let { BuiltInRegistries.ITEM.getKey(it.item).toString() }
        },
        "ivs" to safe { p.ivs.associate { it.key.showdownId to it.value } },
        "evs" to safe { p.evs.associate { it.key.showdownId to it.value } },
        "moves" to safe { p.moveSet.getMoves().map { it.name } },
        "learnedMoves" to safe { p.allAccessibleMoves.map { it.name } }
    )

    private fun <T> safe(block: () -> T): T? = runCatching(block).getOrNull()
}
