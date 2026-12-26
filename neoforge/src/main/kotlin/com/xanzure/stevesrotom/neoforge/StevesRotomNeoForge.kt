package com.xanzure.stevesrotom.neoforge

import com.xanzure.stevesrotom.StevesRotom
import com.xanzure.stevesrotom.client.RotomKeyMappings
import net.minecraft.client.Minecraft
import net.neoforged.api.distmarker.Dist
import net.neoforged.fml.common.Mod
import net.neoforged.neoforge.client.event.ClientTickEvent
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent
import net.neoforged.neoforge.common.NeoForge
import thedarkcolour.kotlinforforge.neoforge.forge.MOD_BUS

@Mod(StevesRotom.ID, dist = [Dist.CLIENT])
class StevesRotomNeoForge {
    init {
        MOD_BUS.addListener(::onRegisterKeyMappings)
        NeoForge.EVENT_BUS.addListener(::onClientTick)
    }

    private fun onRegisterKeyMappings(event: RegisterKeyMappingsEvent) {
        RotomKeyMappings.all.forEach { event.register(it) }
    }

    private fun onClientTick(event: ClientTickEvent.Post) {
        RotomKeyMappings.onClientTick(Minecraft.getInstance())
    }
}
