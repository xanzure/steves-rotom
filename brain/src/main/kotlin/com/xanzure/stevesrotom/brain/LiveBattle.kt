package com.xanzure.stevesrotom.brain

import java.util.SplittableRandom

/**
 * One battle as a player sees it, turned into positions the [Search] can play on from.
 *
 * It only ever takes in what is on screen or has been announced. Everything else about the
 * opponent comes from the [Guesser], so the search can't cheat by accident.
 * Create a new one for every battle.
 */
class LiveBattle(private val dice: SplittableRandom) {
    private val random: () -> Double = dice::nextDouble
    val tracker = BattleTracker()
    private val clues = Clues()
    private val guesser = Guesser(random)
    /** The opponent's Pokémon that have been out, as last seen. */
    private val met = LinkedHashMap<String, FoeMon>()
    private var foeOut: String? = null
    private var bells = 0
    /** What each opponent was when it first came out, which Transform changes. */
    private val origin = HashMap<String, FoeMon>()
    /** PP on our move buttons when last seen, and the uses counted by then. */
    private val buttons = HashMap<String, Pair<Map<String, Int>, Map<String, Int>>>()

    /** Our last move, and how many we have used since the last attack. Switching changes neither. */
    private var lastUsed: MoveInfo? = null
    private var idle = 0

    /** Hand over everything that happens, in order. */
    fun observe(event: BattleEvent) {
        if (event is BattleEvent.Used && event.ours) { lastUsed = event.move; idle = if (event.move.status) idle + 1 else 0 }
        clues.observe(event)
        if (event is BattleEvent.Hp && !event.ours) met.computeIfPresent(event.target) { _, foe -> foe.copy(hpPercent = event.left) }
    }

    /** Call whenever the opponent's Pokémon on the field may have changed. */
    fun sight(foe: FoeMon) {
        tracker.cameIn(foe.id, false)
        foeOut = foe.id
        origin.putIfAbsent(foe.id, foe)
        met[foe.id] = foe
    }

    /**
     * Possible versions of the battle right now, each with a different guess at what is hidden.
     * We are always side 0.
     * @param foe null when the opponent's last Pokémon has just fainted
     * @param forced a Pokémon must be sent in and no move can be chosen
     */
    fun positions(active: OwnMon, moves: List<MoveSlot>, bench: List<OwnMon>, foe: FoeMon?, foeTeamSize: Int, forced: Boolean, count: Int): List<SimState> {
        tracker.cameIn(active.id, true)
        // Fainted Pokémon are replaced once the turn is over and its timers have counted down.
        clock = tracker.turn + if (forced && active.hp <= 0) 1 else 0
        if (moves.size > 1 && !tracker.notes(active.id).transformed) buttons[active.id] = moves.associate { it.move.id to it.pp } to tracker.notes(active.id).used.toMap()
        if (tracker.theirs.bells > bells) { bells = tracker.theirs.bells; met.replaceAll { _, it -> it.copy(status = null) } }
        foe?.let(::sight)
        clues.onDecision(foe?.let { BattleView(active, moves, bench, it, foeTeamSize, tracker.field, tracker.ours.conditions.toMap(), tracker.theirs.conditions.toMap(), tracker.ours.fainted, tracker.theirs.fainted) })
        val known = met.values.associate { it.id to known(it) }
        return List(count) { position(active, moves, bench, foe, foeTeamSize, forced, known) }
    }

    /** A move id or ">" and a Pokémon's id, how often the search came back to it, and how likely we are to win with it. */
    class Option(val name: String, val visits: Int, val winChance: Double)

    /** Thinks ahead from [states] and returns the best choice out of [allowed]. */
    fun think(states: List<SimState>, allowed: Set<String>, lines: Int, deadline: Long = Long.MAX_VALUE): Option? {
        val options = Search(3, dice).run(0, states, lines, inventions(states[0]), deadline)
            .filterKeys { it in allowed }.map { (name, stat) -> Option(name, stat.visits, stat.mean) }.sortedByDescending { it.visits }
        return options.firstOrNull { !stuck(it.name) } ?: options.firstOrNull()
    }

    /**
     * Whether a move would keep us going round in circles. When every choice looks about as good, the
     * search can put off a knockout for ever. So: no protecting twice in a row, and after three
     * moves without an attack, only attacks and switches.
     */
    internal fun stuck(name: String): Boolean {
        if (name.startsWith(">") || !Mechanics.info(name).status) return false
        return idle >= 3 || lastUsed?.data?.has("stalls") == true && Mechanics.move(name).has("stalls")
    }

    /** Opponents nobody has seen are inventions, so the search shouldn't plan around them coming in. */
    private fun inventions(state: SimState): Set<String> = state.sides[1].mons.map { it.id }.filter { it !in met }.map { ">$it" }.toSet()

    private fun known(foe: FoeMon): Known {
        val species = origin.getValue(foe.id).species
        val sets = RealTeams.setsFor(species)
        val odds = if (foe.id in clues.subjects && sets.isNotEmpty()) {
            clues.odds(foe.id, species, candidates.getOrPut(foe.id) { sets.map { Candidate(it.stats(origin.getValue(foe.id).baseStats, foe.level), it.ability, it.item) } })
        } else null
        // Its own moves only: while transformed it uses someone else's.
        return Known(species, tracker.notes(foe.id).used.keys.filter { it != "struggle" }, tracker.ability(foe.id) ?: foe.knownAbility, tracker.item(foe.id), odds = odds)
    }
    private val candidates = HashMap<String, List<Candidate>>()

    private fun position(active: OwnMon, moves: List<MoveSlot>, bench: List<OwnMon>, foe: FoeMon?, foeTeamSize: Int, forced: Boolean, known: Map<String, Known>): SimState {
        val ours = SimSide((listOf(own(active, moves)) + bench.map { own(it, null) }).toTypedArray())
        items += (bench + active).map { it.item }
        val opponent = guesser.Opponent(known.values.toList(), if (met.values.none { it.trained }) 1.0 else UNTRAINED)
        val out = foe?.id ?: foeOut
        val seen = met.values.sortedBy { it.id != out }.map { opponentMon(it, opponent, known.getValue(it.id), it.id == out, ours.active) }
        val level = foe?.level ?: active.level
        val unseen = List((foeTeamSize - seen.size).coerceAtLeast(0)) { i -> stranger("unseen$i", opponent.unseen(), level) }
        val theirs = SimSide((seen + unseen).toTypedArray())
        side(ours, tracker.ours)
        side(theirs, tracker.theirs)

        val state = SimState(arrayOf(ours, theirs))
        state.turn = tracker.turn.coerceAtLeast(1)
        state.field = tracker.field
        if (state.field.weather.isNotEmpty()) state.weatherTurns = left("weather", tracker.began, 5, ROCKS[state.field.weather] ?: "")
        if (state.field.terrain.isNotEmpty()) state.terrainTurns = left("terrain", tracker.began, 5, "terrainextender")
        state.roomTurns = state.field.rooms.associateWith { left(it, tracker.began, 5) }
        if (forced) {
            ours.request = Request.SWITCH
            theirs.request = if (theirs.active.alive || ours.active.alive) Request.WAIT else Request.SWITCH
            // After fainting the turn is over. After U-turn and the like it still has to finish.
            if (ours.active.alive) {
                ours.switchReason = tracker.notes(active.id).lastMove
                val foeMon = theirs.active
                val waiting = foeMon.alive && tracker.notes(foeMon.id).let { it.actedTurn < tracker.turn && it.cameInTurn < tracker.turn }
                state.queue = (if (waiting) listOf(SimAction(SimAction.Kind.MOVE, 1, foeMon.id, foeMon.moves[(random() * foeMon.moves.size).toInt()])) else emptyList()) +
                    SimAction(SimAction.Kind.RESIDUAL, 0)
            }
        }
        return state
    }

    /**
     * Turns left of something that lasts [turns], or 1 if it should have ended by now.
     * With [longer], an item, it lasts 8. We know when we hold it. Otherwise it shows once 5 turns have passed.
     */
    private fun left(what: String, began: Map<String, Int>, turns: Int, longer: String = ""): Int {
        val passed = clock - (began[what] ?: clock).coerceAtLeast(1)
        val total = if (longer.isNotEmpty() && (passed >= turns || longer in items)) 8 else turns
        return (total - passed).coerceIn(1, total)
    }
    /** The turn it is, for anything that counts down. */
    private var clock = 0
    /** Every item our team has held. */
    private val items = HashSet<String>()

    private fun side(side: SimSide, seen: BattleTracker.Side) {
        side.conditions = seen.conditions.toMap()
        side.timers = seen.conditions.keys.filter { it in SIDE_TURNS }.associateWith { left(it, seen.began, SIDE_TURNS.getValue(it), if (it in SCREENS) "lightclay" else "") }
        side.fainted = seen.fainted
        if (clock - seen.wishTurn in 0..1) {
            side.wishTurns = 2 - (clock - seen.wishTurn)
            side.wishHp = (side.mons.firstOrNull { it.id == seen.wisher }?.maxHp ?: side.active.maxHp) / 2
        }
        val mon = side.active
        if (!mon.alive) return
        mon.volatiles = mon.volatiles + seen.volatiles.associateWith { id ->
            when (id) {
                // Nobody is told how long confusion will last.
                "confusion" -> 1 + (random() * 4).toInt()
                "substitute" -> mon.maxHp / 4
                "protosynthesis", "quarkdrive" -> if (tracker.notes(mon.id).boosted) 2 else 1
                else -> VOLATILE_TURNS[id]?.let { left(id, seen.began, it) } ?: 1
            }
        }
        if ("encore" in seen.volatiles) mon.encoreMove = mon.lastMove
        if ("disable" in seen.volatiles) mon.disabledMove = seen.disabled
    }

    private fun own(mon: OwnMon, moves: List<MoveSlot>?): SimMon {
        val sheet = Sheet(mon.id, mon.level, mon.maxHp, mon.stats - StatId.HP, mon.moves, mon.weightKg, mon.gender, mon.friendship)
        val sim = SimMon(sheet, mon.species, mon.originalTypes, mon.ability, mon.item, pp(mon.id, mon.moves))
        sim.types = mon.types
        sim.hp = mon.hp.toInt()
        sim.fainted = sim.hp <= 0
        condition(sim, mon.status, mon.toxicTurns, moves != null, mon.boosts)
        if (moves.isNullOrEmpty()) return sim
        // The move buttons know best: they are right after Transform, and show what is blocked.
        if (moves.none { it.move.id == "struggle" || it.move.id == "recharge" }) {
            if (moves.size > 1 || mon.moves.size == 1) { sim.moves = moves.map { it.move }; sim.pp = IntArray(moves.size) { moves[it].pp } }
            else hold(sim, moves[0].move)
        }
        return sim
    }

    private fun opponentMon(seen: FoeMon, opponent: Guesser.Opponent, known: Known, isOut: Boolean, copied: SimMon): SimMon {
        val base = origin.getValue(seen.id)
        // Transform wears off on the bench.
        val foe = if (!isOut && tracker.notes(seen.id).transformed) seen.copy(species = base.species, types = base.types, originalTypes = base.originalTypes) else seen
        val guess = opponent.set(known) ?: opponent.unseen().let { GuessedSet(it, (known.moves + it.moves).take(4), known.ability ?: it.ability, known.item ?: it.item) }
        val stats = guess.real.stats(base.baseStats, foe.level)
        val moves = guess.moves.map { move(it, guess.real) }
        val sim = SimMon(Sheet(foe.id, foe.level, stats.getValue(StatId.HP), stats - StatId.HP, moves, foe.weightKg, foe.gender),
            foe.species, foe.originalTypes, guess.ability, guess.item, pp(foe.id, moves))
        sim.types = if (isOut) foe.types else foe.originalTypes
        val fainted = tracker.notes(foe.id).fainted || foe.hpPercent <= 0
        sim.fainted = fainted
        sim.hp = if (fainted) 0 else (sim.maxHp * foe.hpPercent / 100).toInt().coerceAtLeast(1)
        // Regenerator heals it on the way out, and nobody is told.
        if (!isOut && !fainted && guess.ability == "regenerator") sim.hp = (sim.hp + sim.maxHp / 3).coerceAtMost(sim.maxHp)
        condition(sim, foe.status.takeUnless { fainted || !isOut && guess.ability == "naturalcure" }, tracker.theirs.toxicTurns, isOut, foe.boosts)
        if (isOut && sim.transformed) {
            // shortcut: it copied whoever was out at the time, which may have left since.
            sim.moves = copied.moves; sim.pp = IntArray(copied.moves.size) { 5 }
            sim.stats = copied.sheet.stats; sim.ability = copied.ability
        }
        if (isOut && !fainted && tracker.notes(foe.id).charging.isNotEmpty()) hold(sim, Mechanics.info(tracker.notes(foe.id).charging))
        val notes = tracker.notes(foe.id)
        // Outrage lasts two or three turns, and ends in confusion.
        if (isOut && !fainted && notes.lastMove in BattleTracker.RAMPAGES && notes.lastMoveTurn == clock - 1 && notes.streak < 3 && "confusion" !in tracker.theirs.volatiles) hold(sim, Mechanics.info(notes.lastMove))
        return sim
    }

    /** A Pokémon that hasn't been seen, at full health. */
    private fun stranger(id: String, set: RealSet, level: Int): SimMon {
        val facts = Mechanics.species(set.species)
        val stats = set.stats(facts.stages("stats"), level)
        val moves = set.moves.map { move(it, set) }
        return SimMon(Sheet(id, level, stats.getValue(StatId.HP), stats - StatId.HP, moves, facts["kg"]?.toDouble() ?: 0.0, set.gender),
            set.species, facts["types"]!!.split(','), set.ability, set.item, pp(id, moves))
    }

    private fun move(id: String, set: RealSet): MoveInfo = Mechanics.info(id).let { if (id == "hiddenpower") it.copy(type = set.hiddenPower) else it }

    private fun pp(mon: String, moves: List<MoveInfo>): IntArray {
        val used = tracker.notes(mon).used
        val (shown, by) = buttons[mon] ?: (emptyMap<String, Int>() to emptyMap())
        return IntArray(moves.size) { i ->
            val id = moves[i].id
            ((shown[id] ?: moves[i].data.int("pp")) - (used[id] ?: 0) + (by[id] ?: 0)).coerceAtLeast(0)
        }
    }

    private fun condition(sim: SimMon, status: String?, toxicTurns: Int, isOut: Boolean, boosts: Map<String, Int>) {
        val notes = tracker.notes(sim.id)
        sim.status = status
        sim.statusCount = when (status) {
            BattleMath.TOXIC -> if (isOut) toxicTurns else 0
            // Sleep lasts one to three turns, and nobody is told how many.
            BattleMath.SLEEP -> maxOf(notes.asleep + 1, 2 + (random() * 3).toInt()) - notes.asleep
            else -> 0
        }
        sim.typesBeforeRoost = sim.baseTypes
        sim.newlySwitched = !isOut
        if (!isOut) return
        sim.boosts = boosts.filterValues { it != 0 }
        sim.lastMove = notes.lastMove
        sim.moveActions = notes.actions
        sim.activeTurns = (tracker.turn - notes.cameInTurn).coerceAtLeast(0)
        sim.transformed = notes.transformed
        if (notes.lostItem && sim.ability == "unburden") sim.volatiles = sim.volatiles + ("unburden" to 1)
        if (notes.lastMove.isEmpty()) return
        if (sim.item.startsWith("choice") && sim.ability != "klutz") sim.choiceMove = notes.lastMove
        if (Mechanics.move(notes.lastMove).has("recharges") && notes.lastMoveTurn == clock - 1) sim.volatiles = sim.volatiles + ("mustrecharge" to 1)
        // Protect gets less likely to work twice in a row. The number is counter * 10 + turns left.
        if (notes.protects > 0 && notes.protectTurn == clock - 1) {
            var counter = 1
            repeat(notes.protects.coerceAtMost(6)) { counter *= 3 }
            sim.volatiles = sim.volatiles + ("stall" to counter * 10 + 1)
        }
    }

    /** It has no choice but to go on with this move: it is charging, or in the middle of Outrage. */
    private fun hold(sim: SimMon, move: MoveInfo) {
        sim.lockedMove = move.id
        if ("charge" in move.data.set("flags")) {
            sim.volatiles = sim.volatiles + ("charging" to 1) + (if (move.id in AWAY) mapOf("semiinvulnerable" to 1) else emptyMap())
        } else sim.volatiles = sim.volatiles + ("lockedmove" to 12)
    }

    private companion object {
        /** How likely an opponent is not to train its Pokémon, before the clues have their say. */
        const val UNTRAINED = 0.5
        val ROCKS = mapOf("raindance" to "damprock", "sunnyday" to "heatrock", "sandstorm" to "smoothrock", "snowscape" to "icyrock", "snow" to "icyrock", "hail" to "icyrock")
        val SCREENS = setOf("reflect", "lightscreen", "auroraveil")
        val SIDE_TURNS = mapOf("reflect" to 5, "lightscreen" to 5, "auroraveil" to 5, "safeguard" to 5, "mist" to 5, "luckychant" to 5, "tailwind" to 4)
        val VOLATILE_TURNS = mapOf(
            "taunt" to 3, "encore" to 3, "disable" to 4, "throatchop" to 2, "healblock" to 5, "embargo" to 5, "magnetrise" to 5, "telekinesis" to 3,
            "yawn" to 2, "perishsong" to 4, "slowstart" to 5, "partiallytrapped" to 5, "syrupbomb" to 4
        )
        val AWAY = setOf("fly", "dig", "dive", "bounce", "phantomforce", "shadowforce")
    }
}
