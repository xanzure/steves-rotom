package com.xanzure.stevesrotom.brain

import com.xanzure.stevesrotom.brain.SimAction.Kind

/**
 * Plays turns of a battle, following the order of events in Showdown's `battle.js` and
 * `battle-actions.js`. It changes [state], so copy that first to keep the original.
 *
 * This file holds the order of a turn and of a move. What single moves do is in
 * [MoveRules], and abilities, items and statuses are in [SimEffects].
 * The arena's `turns` command compares whole turns with the real engine.
 */
class Simulator(val state: SimState, val dice: Dice) {

    internal val fx = SimEffects(this)
    private val rules = MoveRules(this)
    internal var queue = ArrayDeque(state.queue)
    /** Pokémon to be dragged out once the current action ends. */
    internal val dragged = BooleanArray(2)
    /** Why a side has to switch once the current action ends. */
    internal val leaving = arrayOfNulls<String>(2)

    /** Both sides' speeds, as they count now. */
    fun speeds(): Pair<Int, Int> = fx.speed(0) to fx.speed(1)

    // ---- Choices ------------------------------------------------------------

    /**
     * Everything a side can do now: a move id, or ">" and the id of a Pokémon to switch to.
     * Empty when it has nothing to decide.
     */
    fun choices(side: Int): List<String> {
        val s = state.sides[side]
        if (state.winner != null || s.request == Request.WAIT) return emptyList()
        val found = ArrayList<String>(9)
        val mon = s.active
        if (s.request == Request.MOVE) {
            if (mon.has("mustrecharge")) return listOf("recharge")
            if (mon.lockedMove.isNotEmpty()) return listOf(mon.lockedMove)
            mon.moves.forEachIndexed { i, move -> if (mon.pp[i] > 0 && fx.canSelect(mon, side, move)) found += move.id }
            if (found.isEmpty()) found += "struggle"
        }
        if (s.request == Request.SWITCH || !fx.trapped(side)) {
            val reviving = s.switchReason == "revivalblessing"
            for (i in 1 until s.mons.size) if (s.mons[i].fainted == reviving) found += ">" + s.mons[i].id
        }
        return found
    }

    /** Plays on until the next decision. Null for a side that had nothing to decide. */
    fun play(first: String?, second: String?) {
        val picks = listOf(first, second)
        val wasTurn = state.sides.any { it.request == Request.MOVE }
        if (wasTurn) queue.clear()
        val switches = ArrayList<SimAction>(2)
        for (side in 0..1) {
            val pick = picks[side] ?: continue
            val s = state.sides[side]
            if (pick[0] == '>') switches += SimAction(Kind.SWITCH, side, pick.substring(1))
            else {
                val mon = s.active
                val move = if (pick == "recharge") RECHARGE else mon.moves.firstOrNull { it.id == pick } ?: Mechanics.info(pick)
                queue += SimAction(Kind.MOVE, side, mon.id, move, early = fx.actsEarly(side, move))
            }
        }
        // Whoever is faster leaves first; replacements come in together and then act.
        if (switches.size == 2 && fx.speed(1) > fx.speed(0)) switches.reverse()
        if (wasTurn) {
            for (a in queue) if (a.move?.id == "beakblast") state.sides[a.side].active.let { it.volatiles = it.volatiles + ("beakblast" to 1) }
            sortMoves()
            queue.addLast(SimAction(Kind.RESIDUAL, 0))
            for (a in switches.asReversed()) queue.addFirst(a)
        } else {
            for (a in switches.asReversed()) queue.addFirst(a)
        }
        state.sides.forEach { it.request = Request.WAIT }
        run(together = !wasTurn)
    }

    private fun run(together: Boolean) {
        var pending = if (together) queue.count { it.kind == Kind.SWITCH } else 0
        val entered = ArrayList<SimAction>(2)
        while (queue.isNotEmpty()) {
            val action = queue.removeFirst()
            when (action.kind) {
                Kind.SWITCH -> {
                    if (state.sides[action.side].switchReason == "revivalblessing") revive(action)
                    else if (!pursued(action) && switchIn(action.side, action.monId, state.sides[action.side].switchReason)) {
                        val enter = SimAction(Kind.ENTER, action.side, action.monId)
                        if (pending > 1) entered += enter else queue.addFirst(enter)
                    }
                    if (pending > 0 && --pending == 0 && entered.isNotEmpty()) {
                        val all = (entered + listOfNotNull(queue.firstOrNull()?.takeIf { it.kind == Kind.ENTER }?.also { queue.removeFirst() }))
                            .sortedByDescending { fx.speed(it.side) * if (trickRoom) -1 else 1 }
                        for (a in all.asReversed()) queue.addFirst(a)
                        entered.clear()
                    } else if (pending == 1) { state.sides[action.side].switchReason = ""; continue }
                    state.sides[action.side].switchReason = ""
                }
                Kind.ENTER -> enter(action.side)
                Kind.MOVE -> {
                    val mon = state.sides[action.side].active
                    if (mon.id == action.monId && !mon.fainted) runMove(action.side, action.move!!)
                }
                Kind.RESIDUAL -> SimResidual(this).run()
            }
            for (side in 0..1) if (dragged[side]) {
                dragged[side] = false
                if (state.sides[side].active.alive) dragIn(side)
            }
            if (faint()) return
            fx.update()
            if (faint()) return
            for (side in 0..1) state.sides[side].let { s ->
                if (s.active.ejecting && s.active.alive && fx.item(s.active) == "ejectpack" && s.canSwitch()) { fx.useItem(s.active); leaving[side] = "ejectpack" }
                s.active.ejecting = false
            }
            // Once nothing is left to do this turn, whoever fainted is replaced.
            if (queue.isEmpty()) for (side in 0..1) if (state.sides[side].active.fainted) leaving[side] = ""
            var asked = false
            for (side in 0..1) {
                val s = state.sides[side]
                val reason = leaving[side] ?: continue
                leaving[side] = null
                if (reason == "revivalblessing") { if (s.mons.none { it.fainted }) continue }
                else if (!s.canSwitch() || (reason.isNotEmpty() && s.active.fainted)) continue
                s.request = Request.SWITCH
                s.switchReason = reason
                asked = true
            }
            if (asked) { state.queue = queue.toList(); return }
            sortMoves()
        }
        nextTurn()
    }

    private fun nextTurn() {
        state.queue = emptyList()
        state.turn++
        for (s in state.sides) {
            s.request = Request.MOVE
            for (mon in s.mons) if (mon.hurtThisTurn) mon.hurtThisTurn = false
            s.active.physicalHit = 0; s.active.specialHit = 0
            val mon = s.active
            mon.activeTurns++
            mon.newlySwitched = false
            mon.raisedThisTurn = false
            mon.loweredThisTurn = false
        }
    }

    internal val trickRoom get() = "trickroom" in state.field.rooms

    /** Speeds change during a turn, so the engine sorts what is left after every action. */
    private fun sortMoves() {
        if (queue.count { it.kind == Kind.MOVE } < 2) return
        val moves = queue.filter { it.kind == Kind.MOVE }
        val (a, b) = moves
        val pa = fx.priority(a); val pb = fx.priority(b)
        val swap = if (pa != pb) pb > pa else {
            val sa = fx.speed(a.side); val sb = fx.speed(b.side)
            if (sa == sb) dice.next(2) == 1 else if (trickRoom) sb < sa else sb > sa
        }
        if (swap) { val i = queue.indexOf(a); val j = queue.indexOf(b); queue[i] = b; queue[j] = a }
    }

    /** The move a side has still to make this turn, or null. */
    internal fun willMove(side: Int): MoveInfo? =
        queue.firstOrNull { it.kind == Kind.MOVE && it.side == side && it.monId == state.sides[side].active.id }?.move

    // ---- Switching ----------------------------------------------------------

    /** Pursuit strikes first, at double power, when its target chooses to leave. True if that knocks it out. */
    private fun pursued(action: SimAction): Boolean {
        val s = state.sides[action.side]
        if (s.switchReason.isNotEmpty() || !s.active.alive) return false
        val chase = queue.firstOrNull { it.kind == Kind.MOVE && it.side != action.side && it.move?.id == "pursuit" } ?: return false
        queue.remove(chase)
        runMove(chase.side, chase.move!!.copy(power = 2 * chase.move.power, accuracy = -1.0))
        return s.active.hp <= 0
    }

    internal fun switchIn(side: Int, id: String, reason: String): Boolean {
        val s = state.sides[side]
        val index = s.mons.indexOfFirst { it.id == id }
        if (index <= 0 || s.mons[index].fainted) return false
        val old = s.active
        val new = s.mons[index]
        var keepBoosts: Map<String, Int> = emptyMap()
        var substitute = 0
        if (!old.fainted) {
            if (reason == "batonpass") keepBoosts = old.boosts
            if (reason == "batonpass" || reason == "shedtail") substitute = old.volatiles["substitute"] ?: 0
            when (fx.ability(old)) {
                "naturalcure" -> old.status = null
                "regenerator" -> old.hp = (old.hp + old.maxHp / 3).coerceAtMost(old.maxHp)
            }
            if (old.baseAbility == "zerotohero" && old.baseSpecies == "palafin") { old.baseSpecies = "palafinhero"; fx.reshape(old) }
            queue.removeAll { it.kind == Kind.MOVE && it.side == side }
            leave(old, side)
        }
        s.mons[0] = new
        s.mons[index] = old
        new.activeTurns = 0
        new.moveActions = 0
        new.newlySwitched = true
        if (new.status == BattleMath.TOXIC) new.statusCount = 0
        if (keepBoosts.isNotEmpty()) new.boosts = keepBoosts
        if (substitute > 0) new.volatiles = new.volatiles + ("substitute" to substitute)
        return true
    }

    /** Everything temporary ends when a Pokémon leaves the field or faints. */
    private fun leave(mon: SimMon, side: Int) {
        mon.boosts = emptyMap()
        mon.volatiles = emptyMap()
        mon.choiceMove = ""; mon.lockedMove = ""; mon.encoreMove = ""; mon.disabledMove = ""; mon.lastMove = ""
        mon.lastMoveFailed = false
        mon.raisedThisTurn = false; mon.loweredThisTurn = false
        mon.ability = mon.baseAbility
        mon.species = mon.baseSpecies
        mon.types = mon.baseTypes
        mon.stats = mon.sheet.stats
        if (mon.transformed) { mon.moves = mon.sheet.moves; mon.pp = mon.basePp; mon.transformed = false }
        // Trapping moves only hold while their user stays.
        val foe = state.sides[1 - side].active
        for (v in LINKED) if (foe.has(v)) foe.volatiles = foe.volatiles - v
    }

    private fun revive(action: SimAction) {
        val s = state.sides[action.side]
        val mon = s.mons.firstOrNull { it.id == action.monId && it.fainted } ?: return
        mon.fainted = false
        mon.status = null
        mon.hp = (mon.maxHp / 2).coerceAtLeast(1)
        s.request = Request.WAIT
    }

    internal fun dragIn(side: Int) {
        val s = state.sides[side]
        val open = (1 until s.mons.size).filter { !s.mons[it].fainted }
        if (open.isEmpty()) return
        val pick = s.mons[open[dice.next(open.size)]].id
        if (switchIn(side, pick, "")) enter(side)
    }

    /** Healing Wish, hazards, then the new Pokémon's own ability. */
    private fun enter(side: Int) {
        val s = state.sides[side]
        val mon = s.active
        if (mon.fainted) return
        if (s.healingWish.isNotEmpty() && (mon.hp < mon.maxHp || mon.status != null || (s.healingWish == "lunardance" && mon.pp.indices.any { mon.pp[it] < fx.maxPp(mon.moves[it]) }))) {
            mon.hp = mon.maxHp
            mon.status = null
            if (s.healingWish == "lunardance") mon.pp = IntArray(mon.pp.size) { fx.maxPp(mon.moves[it]) }.also { mon.basePp = it }
            s.healingWish = ""
        }
        fx.entryHazards(side)
        if (mon.hp > 0) fx.start(side)
    }

    /** Settles who has fainted. True when that ends the battle. */
    internal fun faint(): Boolean {
        for (side in 0..1) {
            val s = state.sides[side]
            val mon = s.active
            if (mon.hp > 0 || mon.fainted) continue
            mon.fainted = true
            mon.status = null
            s.fainted++
            leave(mon, side)
            queue.removeAll { it.kind == Kind.MOVE && it.side == side }
            fx.afterFaint(side)
        }
        if (state.winner != null) return true
        val left = state.sides.map { it.left }
        state.winner = when {
            left[0] == 0 && left[1] == 0 -> lastToFaint ?: SimState.TIE
            left[1] == 0 -> 0
            left[0] == 0 -> 1
            else -> return false
        }
        state.queue = emptyList()
        state.sides.forEach { it.request = Request.WAIT }
        return true
    }
    /** When both teams run out at once, the side whose Pokémon fainted last wins. */
    internal var lastToFaint: Int? = null

    // ---- Moves --------------------------------------------------------------

    private fun runMove(side: Int, picked: MoveInfo) {
        val user = state.sides[side].active
        user.moveActions++
        if (picked === RECHARGE) { user.volatiles = user.volatiles - "mustrecharge" - "truant"; return }
        user.volatiles.let { if ("beakblast" in it) user.volatiles = it - "beakblast" }
        var move = picked
        if (user.encoreMove.isNotEmpty() && move.id != user.encoreMove && move.id != "struggle" && user.has("encore")) move = Mechanics.info(user.encoreMove)
        if (!fx.beforeMove(side, move)) {
            if (user.has("charging")) { user.volatiles = user.volatiles - "charging" - "semiinvulnerable"; user.lockedMove = "" }
            if (move.type == "electric" && user.has("charge")) user.volatiles = user.volatiles - "charge"
            user.lastMoveFailed = true
            return
        }
        val locked = user.lockedMove == move.id
        if (move.id == "focuspunch" && user.physicalHit + user.specialHit > 0) { user.lastMoveFailed = true; return }
        if (!locked && move.id != "struggle") {
            val slot = user.moves.indexOfFirst { it.id == move.id }
            if (slot >= 0) {
                spendPp(user, slot, 1 + pressure(side, move))
            }
        }
        user.lastMove = move.id
        if (user.choiceMove.isEmpty() && move.id != "struggle" && (fx.item(user) in CHOICE || user.ability == "gorillatactics")) user.choiceMove = move.id
        val charged = user.has("charge")
        user.lastMoveFailed = !useMove(side, move)
        if (charged && move.type == "electric" && user.has("charge")) user.volatiles = user.volatiles - "charge"
        rules.finish(side)
        // Dancer copies the move straight after it.
        val other = state.sides[1 - side].active
        if (!user.lastMoveFailed && "dance" in move.data.set("flags") && other.hp > 0 && fx.ability(other) == "dancer" && state.sides[side].active.hp > 0) {
            copying = true
            if (fx.beforeMove(1 - side, move)) useMove(1 - side, move)
            copying = false
        }
    }
    /** Dancer is repeating someone else's move. */
    internal var copying = false

    /** Extra PP that the target's Pressure takes. */
    private fun pressure(side: Int, move: MoveInfo): Int {
        val foe = state.sides[1 - side].active
        if (!foe.alive || fx.ability(foe) != "pressure") return 0
        val target = move.data["target"]
        val reaches = target == "all" || "mustpressure" in move.data.set("flags") ||
            (target !in SELF_TARGETS && !(move.id == "curse" && !state.sides[side].active.hasType("ghost")))
        return if (reaches) 1 else 0
    }

    /** Sleep Talk pays for what it calls when that runs into Pressure. */
    internal fun payForCalled(side: Int, caller: String, called: MoveInfo) {
        val user = state.sides[side].active
        val slot = user.moves.indexOfFirst { it.id == caller }
        val extra = pressure(side, called)
        if (slot >= 0 && extra > 0) spendPp(user, slot, extra)
    }

    private fun spendPp(mon: SimMon, slot: Int, by: Int) {
        val old = mon.pp
        mon.pp = old.copyOf().also { it[slot] = (it[slot] - by).coerceAtLeast(0) }
        if (!mon.transformed) mon.basePp = mon.pp
    }

    /** Uses a move, without paying for it. Returns whether it did anything. */
    internal fun useMove(side: Int, picked: MoveInfo, bounced: Boolean = false): Boolean {
        val user = state.sides[side].active
        val foeSide = 1 - side
        val target = state.sides[foeSide].active
        val data = picked.data
        val flags = data.set("flags")
        if (fx.ability(user) == "stancechange" && !user.transformed) {
            if (!picked.status) fx.reshape(user, "aegislashblade") else if (picked.id == "kingsshield") fx.reshape(user, "aegislash")
        }
        val move = rules.adjust(side, picked)
        val aimed = data["target"] !in SELF_TARGETS && !(move.id == "curse" && !user.hasType("ghost"))

        if ("charge" in flags && !rules.charge(side, move)) return true
        // Magic Bounce also turns hazards around, which are aimed at a side and not at a Pokémon.
        if (!bounced && data["target"] == "foeSide" && "reflectable" in flags && target.alive && fx.targetAbility(user, target, move) == "magicbounce") {
            useMove(foeSide, move, bounced = true)
            return false
        }
        if (move.status) {
            if (!rules.tryStatus(side, move)) return false
        }
        if ("futuremove" in flags) {
            val them = state.sides[foeSide]
            if (them.futureTurns > 0) return false
            them.futureTurns = 3; them.futureMove = move.id; them.futureSource = user.id
            return true
        }
        val answer = if (move.id in ANSWERS) rules.answer(user, move).also { if (it <= 0) return false } else 0
        val boom = data["selfKo"] == "always"
        if (aimed && !target.alive) { if (boom) user.hp = 0; return false }

        val hit = if (move.status) null else {
            val facts = TurnFacts(
                targetStillToMove = willMove(foeSide) != null, targetWillAttack = willMove(foeSide)?.status == false,
                firstTurnOut = user.moveActions <= 1, targetJustArrived = target.newlySwitched,
                pp = user.moves.indexOfFirst { it.id == move.id }.let { if (it < 0) 5 else user.pp[it] }
            )
            Strike(side, move, facts)
        }
        // A move that fails by its own conditions stops before anything else.
        if (hit != null && answer == 0 && hit.preview.blocked == Damage.FAILS) return false
        val type = hit?.preview?.type ?: move.type
        fx.shiftType(user, type, bounced)
        if (boom) { user.hp = 0; lastToFaint = side }

        if (aimed) {
            if (target.has("semiinvulnerable") && !fx.neverMisses(side) && !(move.id == "toxic" && user.hasType("poison"))) return crash(user, move)
            if (fx.protected(side, move, flags)) return crash(user, move)
            if (!bounced && move.status && "reflectable" in flags && fx.targetAbility(user, target, move) == "magicbounce") {
                useMove(foeSide, move, bounced = true)
                return false
            }
            if (fx.absorbs(side, move, type, flags, hit?.preview)) return crash(user, move)
            if (hit != null && answer == 0 && hit.preview.blocked != null) return crash(user, move)
            if (answer > 0 && TypeChart.against(move.type, target.types) == 0.0) return false
            if (move.status && !rules.statusReaches(side, move, flags)) return false
            if (!accurate(side, move, flags)) return crash(user, move)
        }
        if (move.status) {
            val worked = rules.status(side, move, bounced)
            if (worked && data.has("pivot") && user.hp > 0) leaving[side] = move.id
            if (worked && "sound" in flags && fx.item(user) == "throatspray") { fx.useItem(user); fx.boost(side, mapOf(StatId.SPA to 1), side) }
            return worked
        }
        return attack(side, move, flags, hit!!, answer)
    }

    /** High Jump Kick and the like hurt their user when they come to nothing. Always false: the move failed. */
    private fun crash(user: SimMon, move: MoveInfo): Boolean {
        if (move.data.has("crash") && fx.ability(user) != "magicguard") user.hp = (user.hp - user.maxHp / 2).coerceAtLeast(0)
        return false
    }

    /** The damage of one move, worked out again for each hit since things change in between. */
    internal inner class Strike(private val side: Int, private val move: MoveInfo, private val facts: TurnFacts) {
        private val us = state.sides[side]
        private val them = state.sides[1 - side]
        val team = if (move.id == "beatup") rules.beatUp(side) else emptyList()
        /** The first hit, which also says what the move is up against. */
        val preview = hit(1)

        /** One hit with its own luck. Only [Damage.Result.rolls]'s first entry is there. */
        fun hit(number: Int): Damage.Result =
            Damage.hit(if (team.isEmpty()) move else move.copy(power = team[number - 1]), us.active.fighter(us), them.active.fighter(them), state.field, if (number == 1) facts else facts.copy(hit = number), dice)
    }

    private fun accurate(side: Int, move: MoveInfo, flags: Set<String>): Boolean {
        val user = state.sides[side].active
        val target = state.sides[1 - side].active
        val percent = fx.accuracy(side, move, flags)
        return percent == null || dice.chance(percent, 100).also { hit ->
            if (!hit && fx.item(user) == "blunderpolicy" && !move.data.has("ohko")) { fx.useItem(user); fx.boost(side, mapOf(StatId.SPE to 2), side) }
        } || !target.alive
    }

    private fun attack(side: Int, move: MoveInfo, flags: Set<String>, strike: Strike, answer: Int): Boolean {
        val user = state.sides[side].active
        val target = state.sides[1 - side].active
        val data = move.data
        val preview = strike.preview
        rules.beforeHit(side, move)
        if (Mechanics.item(fx.item(user))["gem"] == preview.type && "pledgecombo" !in flags) fx.useItem(user)
        if (move.id == "surf" && fx.ability(user) == "gulpmissile" && user.species == "cramorant" && !user.transformed) user.species = if (user.hp <= user.maxHp / 2) "cramorantgorging" else "cramorantgulping"
        var hits = when {
            answer > 0 -> 1
            strike.team.isNotEmpty() -> strike.team.size
            preview.minHits == preview.maxHits -> preview.maxHits
            data["hits"] == "2-5" && preview.minHits == 4 -> HIT_TABLE[dice.next(20)].let { if (it < 4) 5 - dice.next(2) else it }
            data["hits"] == "2-5" -> HIT_TABLE[dice.next(20)]
            data["hits"] == "10" && fx.item(user) == "loadeddice" -> 10 - dice.next(7)
            else -> preview.maxHits
        }
        var total = 0
        var done = 0
        var touched = false
        var hpAfter = 0
        val eachRolls = data.has("eachHitRolls") && fx.ability(user) != "skilllink" && fx.item(user) != "loadeddice"
        val startHp = target.hp
        while (done < hits && target.hp > 0) {
            if (done > 0 && (user.status == BattleMath.SLEEP && move.id != "snore" || user.hp <= 0)) break
            if (done > 0 && eachRolls && !accurate(side, move, flags)) break
            val result = if (answer > 0 || done == 0) preview else strike.hit(done + 1)
            if (result.blocked != null && answer == 0) break
            val perHit = if (answer > 0) answer else result.rolls[0]
            val scale = if (eachRolls || data.has("eachHitRolls")) 1.0 else preview.hitScale.getOrNull(done) ?: 1.0
            val amount = if (scale == 1.0) perHit else (perHit * scale).toInt()
            done++
            val sub = target.volatiles["substitute"]
            val piercesSub = "bypasssub" in flags || data.has("infiltrates") || fx.ability(user) == "infiltrator"
            if (sub != null && !piercesSub) {
                val dealt = amount.coerceAtMost(sub)
                if (sub - dealt <= 0) target.volatiles = target.volatiles - "substitute" else target.volatiles = target.volatiles + ("substitute" to sub - dealt)
                fx.drainAndRecoil(side, move, dealt)
                subDamage += dealt
                rules.selfEffects(side, move)
                rules.secondaries(side, move, onlySelf = true)
                rules.afterHit(side, move, true)
            } else {
                val dealt = fx.damageFromMove(side, move, amount, result, done == 1)
                total += dealt
                hpAfter = target.hp
                touched = true
                user.let { if (data.has("drain")) fx.drain(side, move, dealt) }
                rules.selfEffects(side, move)
                if (move.physical) target.physicalHit = dealt else target.specialHit = dealt
                rules.secondaries(side, move, onlySelf = false)
                if (data.has("phaze") && target.hp > 0 && user.hp > 0 && fx.canDrag(1 - side, move)) dragged[1 - side] = true
                fx.damagingHit(side, move, result.type, result, dealt, "contact" in flags && fx.makesContact(user, move))
                rules.afterHit(side, move, false)
            }
            if (data.has("halfHpCost") && done == 1) fx.halfHpCost(user, move)
            fx.update()
        }
        if (target.hp <= 0 && startHp > 0) lastToFaint = if (user.hp <= 0) lastToFaint else 1 - side
        if (total + subDamage > 0) fx.recoil(side, move, total + subDamage)
        if (data.has("struggle")) user.hp = (user.hp - Math.round(user.maxHp / 4.0).toInt().coerceAtLeast(1)).coerceAtLeast(0)
        subDamage = 0
        if (touched) { target.timesAttacked += done; target.hurtThisTurn = true }
        val worked = done > 0
        if (worked) {
            val sheer = fx.ability(user) == "sheerforce" && data.has("sheerForce")
            fx.update()
            if (!sheer && touched) fx.afterMoveTarget(side, move, preview.type, total, hpAfter)
            rules.afterMove(side, move)
            if (data.has("pivot") && user.hp > 0) leaving[side] = move.id
            if (!sheer) fx.afterMoveUser(side, move, total, target)
            if (user.hp <= 0 && data["selfKo"] != "always") lastToFaint = side
        }
        return worked
    }
    private var subDamage = 0

    internal companion object {
        val RECHARGE = MoveInfo("recharge", "recharge", "normal", false, 0.0, -1.0, 0)
        val CHOICE = setOf("choiceband", "choicespecs", "choicescarf")
        val SELF_TARGETS = setOf("self", "allySide", "allyTeam", "allies", "adjacentAllyOrSelf", "all", "foeSide", "scripted", "adjacentAlly")
        val HIT_TABLE = intArrayOf(2, 2, 2, 2, 2, 2, 2, 3, 3, 3, 3, 3, 3, 3, 4, 4, 4, 5, 5, 5)
        /** These send back damage taken this turn. */
        val ANSWERS = setOf("counter", "mirrorcoat", "metalburst", "comeuppance")
        val LINKED = setOf("partiallytrapped", "trapped", "attract")
    }
}
