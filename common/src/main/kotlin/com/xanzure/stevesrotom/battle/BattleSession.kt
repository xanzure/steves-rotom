package com.xanzure.stevesrotom.battle

import com.cobblemon.mod.common.api.battles.model.actor.ActorType
import com.cobblemon.mod.common.api.moves.MoveTemplate
import com.cobblemon.mod.common.api.moves.Moves
import com.cobblemon.mod.common.api.pokemon.stats.Stat
import com.cobblemon.mod.common.api.pokemon.stats.Stats
import com.cobblemon.mod.common.api.types.ElementalType
import com.cobblemon.mod.common.client.CobblemonClient
import com.cobblemon.mod.common.client.battle.ClientBattlePokemon
import com.cobblemon.mod.common.client.battle.SingleActionRequest
import com.cobblemon.mod.common.pokemon.Gender
import com.cobblemon.mod.common.pokemon.Pokemon
import com.xanzure.stevesrotom.brain.BattleAdvisor
import com.xanzure.stevesrotom.brain.BattleMath
import com.xanzure.stevesrotom.brain.BattleMemory
import com.xanzure.stevesrotom.brain.BattleTracker
import com.xanzure.stevesrotom.brain.BattleView
import com.xanzure.stevesrotom.brain.FoeMon
import com.xanzure.stevesrotom.brain.Mechanics
import com.xanzure.stevesrotom.brain.MoveDex
import com.xanzure.stevesrotom.brain.MoveInfo
import com.xanzure.stevesrotom.brain.MoveSlot
import com.xanzure.stevesrotom.brain.OwnMon
import com.xanzure.stevesrotom.brain.StatId
import net.minecraft.core.registries.BuiltInRegistries
import java.util.UUID
import java.util.WeakHashMap

/**
 * Connects the brain to the live client: turns Cobblemon's battle state into a
 * [BattleView], and keeps one [BattleMemory] per battle.
 */
object BattleSession {

    private var battleId: UUID? = null
    private var memory = BattleMemory()
    private var advisor: BattleAdvisor? = null
    private var dex = MoveDex(emptyList())
    /** Field, items and abilities, as far as this battle's messages have told. */
    var tracker = BattleTracker()
        private set
    private var lastView: BattleView? = null
    private var lastRevealed = -1
    private var lastAdvice: BattleAdvisor.Advice? = null

    /** The memory for the current battle; everything is dropped when the battle changes. */
    fun memory(): BattleMemory {
        val current = CobblemonClient.battle?.battleId
        if (current != battleId || advisor == null) {
            battleId = current
            memory = BattleMemory()
            tracker = BattleTracker()
            announcedHp.clear()
            RotomBrain.newBattle()
            dex = MoveDex(Moves.all().map(::moveInfo))
            advisor = BattleAdvisor(dex, memory)
            lastView = null
            lastAdvice = null
        }
        return memory
    }

    /** HP as last announced, 0 to 100 or in points. The health bar itself lags behind, because it is animated. */
    val announcedHp = WeakHashMap<ClientBattlePokemon, Double>()

    /** What there is to decide, or null when this isn't a battle of one against one. Forced switches have no moves. */
    fun decisionFor(request: SingleActionRequest): Decision? {
        val battle = CobblemonClient.battle ?: return null
        if (battle.sides.any { it.activeClientBattlePokemon.count() != 1 }) return null
        val actor = request.activePokemon.actor
        val active = request.activePokemon.battlePokemon ?: return null
        val pokemon = actor.pokemon.firstOrNull { it.uuid == active.uuid } ?: return null
        val foe = battle.sides.first { side -> side.actors.none { it.uuid == actor.uuid } }.activeClientBattlePokemon.firstNotNullOfOrNull { it.battlePokemon }
        val moves = if (request.forceSwitch) emptyList() else request.moveSet?.moves.orEmpty().map { MoveSlot(ownMove(moveInfo(Moves.getByNameOrDummy(it.id)), pokemon), it.pp, it.disabled) }
        val bench = actor.pokemon.filter { it.uuid != active.uuid }.map { ownMon(it, null, request) }.filter { it.hp > 0 }
        // Nobody says how many Pokémon an opponent has. A trainer is assumed to have as many as we do.
        val foeTeam = if (battle.isPvW) 1 else actor.pokemon.size
        return Decision(ownMon(pokemon, active, request), moves, bench, foe?.let(::foeMon), foeTeam, request.forceSwitch, request.moveSet?.trapped == true)
    }

    class Decision(val active: OwnMon, val moves: List<MoveSlot>, val bench: List<OwnMon>, val foe: FoeMon?, val foeTeamSize: Int, val forced: Boolean, val trapped: Boolean)

    /** The opponent's Pokémon on the field, or null. */
    fun foe(): FoeMon? {
        val battle = CobblemonClient.battle ?: return null
        val side = battle.sides.firstOrNull { side -> side.actors.none(BattleScout::isOurs) } ?: return null
        return side.activeClientBattlePokemon.firstNotNullOfOrNull { it.battlePokemon }?.let(::foeMon)
    }

    fun moveNamed(id: String): MoveInfo? = dex[id]

    /**
     * Called every frame from the render path. The brain runs only when something
     * changed, which matters for more than speed: each run counts as a decision
     * point when working out the opponent's stats.
     */
    fun analyse(request: SingleActionRequest): BattleAdvisor.Advice? {
        val view = viewOf(request) ?: return null
        val revealed = memory().revealedMoves(view.foe).size
        if (view == lastView && revealed == lastRevealed) return lastAdvice
        val advice = advisor?.analyse(view)
        lastView = view
        lastRevealed = revealed
        lastAdvice = advice
        if (advice != null) BattleRecorder.record(advice)
        return advice
    }

    fun viewOf(request: SingleActionRequest): BattleView? {
        val battle = CobblemonClient.battle ?: return null
        val actor = request.activePokemon.actor
        val active = request.activePokemon.battlePokemon ?: return null
        val pokemon = actor.pokemon.firstOrNull { it.uuid == active.uuid } ?: return null
        val moveSet = request.moveSet ?: return null

        val ourSide = battle.sides.firstOrNull { side -> side.actors.any { it.uuid == actor.uuid } } ?: return null
        val theirSide = battle.sides.firstOrNull { it !== ourSide } ?: return null
        val foe = theirSide.activeClientBattlePokemon.mapNotNull { it.battlePokemon }.firstOrNull() ?: return null

        return BattleView(
            active = ownMon(pokemon, active, request),
            moves = moveSet.moves.map { MoveSlot(ownMove(moveInfo(Moves.getByNameOrDummy(it.id)), pokemon), it.pp, it.disabled) },
            bench = actor.pokemon.filter { it.uuid != active.uuid && it.currentHealth > 0 }.map { ownMon(it, null, request) },
            foe = foeMon(foe),
            // Only our own team is sent to us, so an empty list means unknown.
            foeTeamSize = foe.actor.pokemon.size.takeIf { it > 0 },
            field = tracker.field,
            ourSide = tracker.ours.conditions.toMap(),
            theirSide = tracker.theirs.conditions.toMap(),
            ourFainted = actor.pokemon.count { it.currentHealth <= 0 },
            theirFainted = tracker.theirs.fainted
        )
    }

    fun moveInfo(template: MoveTemplate) = MoveInfo(
        id = template.name,
        name = template.displayName.string,
        type = typeId(template.elementalType),
        physical = template.damageCategory.name.equals("physical", true),
        power = template.power,
        accuracy = template.accuracy,
        priority = template.priority,
        status = template.damageCategory.name.equals("status", true)
    )

    /** Hidden Power's type is ours alone, so the move list cannot know it. */
    private fun ownMove(move: MoveInfo, pokemon: Pokemon): MoveInfo =
        if (move.id != "hiddenpower") move
        else move.copy(type = BattleMath.hiddenPowerType(STATS.mapValues { (_, stat) -> pokemon.ivs[stat] ?: 31 }))

    /** @param active the same Pokémon's on-field state, or null when it is on the bench */
    private fun ownMon(pokemon: Pokemon, active: ClientBattlePokemon?, request: SingleActionRequest): OwnMon {
        val id = pokemon.uuid.toString()
        // The request carries what the engine has right now, after Skill Swap, Soak and so on.
        val live = request.side?.pokemon?.firstOrNull { runCatching { it.uuid }.getOrNull() == pokemon.uuid }
        val tera = tracker.tera(id)
        val natural = pokemon.types.map(::typeId)
        val types = live?.types?.map { it.lowercase() }?.takeIf { it.isNotEmpty() } ?: natural
        return OwnMon(
            id = id,
            name = active?.displayName?.string ?: pokemon.species.name,
            types = tera?.let(::listOf) ?: types,
            level = pokemon.level,
            hp = when {
                // "134/310 par", straight from the engine
                live != null -> live.condition.substringBefore(' ').substringBefore('/').toDoubleOrNull() ?: 0.0
                active == null -> pokemon.currentHealth.toDouble()
                active.isHpFlat -> active.hpValue.toDouble()
                else -> active.hpValue.toDouble() * pokemon.maxHealth
            },
            maxHp = pokemon.maxHealth,
            stats = STATS.entries.associate { (id, stat) -> id to pokemon.getStat(stat) },
            status = runCatching { pokemon.status?.status?.showdownName }.getOrNull() ?: statusOf(active),
            boosts = boostsOf(active),
            moves = pokemon.moveSet.getMoves().map { ownMove(moveInfo(it.template), pokemon) },
            species = pokemon.showdownId(),
            ability = live?.ability?.takeIf { it.isNotEmpty() } ?: pokemon.ability.name,
            item = tracker.item(id) ?: heldItem(pokemon),
            volatiles = if (active == null) emptySet() else tracker.ours.volatiles.toSet(),
            weightKg = pokemon.form.weight / 10.0,
            gender = genderOf(pokemon.gender),
            friendship = pokemon.friendship,
            tera = tera,
            originalTypes = if (tera != null) natural else types,
            toxicTurns = if (active == null) 0 else tracker.ours.toxicTurns,
            firstTurnOut = active == null || !tracker.ours.hasActed
        )
    }

    /** Held items use the engine's own names, minus the underscores. */
    private fun heldItem(pokemon: Pokemon): String {
        val stack = pokemon.heldItem()
        if (stack.isEmpty) return ""
        val id = BuiltInRegistries.ITEM.getKey(stack.item).path.replace("_", "")
        return Mechanics.item(id).id
    }

    private fun genderOf(gender: Gender) = when (gender) {
        Gender.MALE -> "M"
        Gender.FEMALE -> "F"
        else -> "N"
    }

    private fun foeMon(mon: ClientBattlePokemon): FoeMon {
        val id = mon.uuid.toString()
        // Regional and other forms differ in type, stats, weight and abilities.
        val form = mon.species.getForm(mon.state.currentAspects)
        val natural = form.types.map(::typeId)
        val tera = tracker.tera(id)
        val types = tracker.theirs.types ?: natural
        val possible = form.abilities.map { it.template.name }.distinct()
        return FoeMon(
            id = id,
            name = mon.displayName.string,
            types = tera?.let(::listOf) ?: types,
            level = mon.level,
            baseStats = STATS.entries.associate { (id, stat) -> id to (form.baseStats[stat] ?: 0) },
            // Opponents are sent as a 0-1 fraction; only our own side carries real HP.
            hpPercent = announcedHp[mon] ?: when {
                !mon.isHpFlat -> mon.hpValue * 100.0
                mon.maxHp <= 0f -> 0.0
                else -> mon.hpValue / mon.maxHp * 100.0
            },
            status = statusOf(mon),
            boosts = boostsOf(mon),
            species = if (form === mon.species.standardForm) mon.species.showdownId() else form.showdownId(),
            // Calyrex announces parts of As One as separate abilities, but only ever has the one.
            abilities = tracker.ability(id)?.takeIf { possible.size > 1 || !mon.species.showdownId().startsWith("calyrex") }?.let(::listOf) ?: possible,
            item = tracker.item(id),
            volatiles = tracker.theirs.volatiles.toSet(),
            weightKg = form.weight / 10.0,
            gender = genderOf(mon.gender),
            tera = tera,
            originalTypes = if (tera != null) natural else types,
            toxicTurns = tracker.theirs.toxicTurns,
            firstTurnOut = !tracker.theirs.hasActed,
            trained = mon.actor.type != ActorType.WILD
        )
    }

    private fun statusOf(mon: ClientBattlePokemon?): String? =
        runCatching { mon?.status?.showdownName }.getOrNull()

    private fun boostsOf(mon: ClientBattlePokemon?): Map<String, Int> =
        mon?.statChanges?.entries?.associate { it.key.showdownId to it.value }.orEmpty()

    private fun typeId(type: ElementalType) = type.showdownId.lowercase()

    private val STATS: Map<String, Stat> = mapOf(
        StatId.HP to Stats.HP, StatId.ATK to Stats.ATTACK, StatId.DEF to Stats.DEFENCE,
        StatId.SPA to Stats.SPECIAL_ATTACK, StatId.SPD to Stats.SPECIAL_DEFENCE, StatId.SPE to Stats.SPEED
    )
}
