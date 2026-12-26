package com.xanzure.stevesrotom.fabric

import com.xanzure.stevesrotom.client.RotomKeyMappings
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper

class StevesRotomFabric : ClientModInitializer {
    override fun onInitializeClient() {
        RotomKeyMappings.all.forEach { KeyBindingHelper.registerKeyBinding(it) }
        ClientTickEvents.END_CLIENT_TICK.register { RotomKeyMappings.onClientTick(it) }
    }
}
