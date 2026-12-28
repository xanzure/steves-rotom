package com.xanzure.stevesrotom.client

import com.google.gson.GsonBuilder
import com.xanzure.stevesrotom.StevesRotom
import net.minecraft.client.Minecraft
import net.minecraft.world.level.storage.LevelResource
import java.io.File

/** What the player has chosen. Kept on their own computer, since a server's player data isn't ours to write. */
class RotomSettings {
    var advisor = true
    var hidden = false
    /** Added to the menu's pixel size: -1 small, 0 normal, 1 large. */
    var size = 0
    var wild = true
    var trainers = true
    /** Playing for someone against another player can get them banned, so it needs its own yes. */
    var players = false
    /** Leave shiny and uncaught wild Pokémon to the player. */
    var stopToCatch = true
    /** The panel with every number behind the advice. */
    var numbers = false
    /** Where Rotom sits in each world or server, as fractions of the screen. */
    var places = HashMap<String, Place>()
    /** Where he was last put, for worlds that have no place of their own yet. */
    var lastPlace = Place()

    class Place(val x: Double = 0.81, val y: Double = 0.39)

    val place get() = places[world()] ?: lastPlace
    fun put(place: Place) { places[world()] = place; lastPlace = place; save() }

    fun save() = try {
        FILE.parentFile.mkdirs(); FILE.writeText(GSON.toJson(this))
    } catch (e: Exception) { StevesRotom.LOGGER.warn("Could not save Rotom's settings", e) }

    companion object {
        private val GSON = GsonBuilder().setPrettyPrinting().create()
        private val FILE get() = File(Minecraft.getInstance().gameDirectory, "stevesrotom/rotom.json")

        val current: RotomSettings by lazy {
            try { FILE.takeIf { it.exists() }?.let { GSON.fromJson(it.readText(), RotomSettings::class.java) } }
            catch (e: Exception) { StevesRotom.LOGGER.warn("Could not read Rotom's settings", e); null } ?: RotomSettings()
        }

        private fun world(): String {
            val client = Minecraft.getInstance()
            client.singleplayerServer?.let { return "world:" + it.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().fileName }
            return "server:" + (client.currentServer?.ip ?: "unknown")
        }
    }
}
