package com.xanzure.stevesrotom.brain


/**
 * Ranks the actions available this turn — the four moves, and switching.
 *
 * Three principles, each of which exists because the naive version got it wrong:
 *
 *  - **Knockouts are judged against the opponent's current HP, not their maximum.**
 *    Comparing damage to 100% meant a damaged opponent never looked finishable, so
 *    the advisor would set up in front of Pokémon it could have killed outright.
 *  - **Survival is gated on a genuinely pessimistic estimate** ([BattleMath.Stance.WORST]),
 *    because every unknown about the opponent — training, item, ability, crits —
 *    errs towards "you survive", and they stack.
 *  - **Switching is a real option**, scored alongside the moves rather than
 *    mentioned only when everything else is bad.
 *
 * Everything it knows about the opponent comes from [BattleMemory] and resets each
 * battle, so early turns are deliberately more hedged than later ones.
 */
class BattleAdvisor(private val dex: MoveDex, private val memory: BattleMemory) {

    private companion object {
        const val SCORE_KO_FIRST = 1000.0
        const val SCORE_KO = 900.0
        const val SCORE_MAYBE_KO = 500.0
        const val SCORE_POINTLESS = 2.0

        /**
         * Utility is now valued from [Weights], which converts Foul Play's tuned state
         * constants onto our percent-of-HP scale, rather than from numbers picked by
         * hand. The old bands sat at 230/150/45, which put almost any utility move
         * above almost any attack — a status move outranking a 60% hit is not a
         * defensible trade, and the reference constants say so plainly.
         *
         * Contextual multipliers below still apply on top, so status climbs when it
         * genuinely earns it: paralysis that flips move order, burn onto a physical
         * attacker, Toxic into something that will take a while to remove.
         */
        const val CONTEXT_STRONG = 2.2
        const val CONTEXT_GOOD = 1.4

        /** How much better a switch must look before it is worth losing a turn. */
        const val SWITCH_MARGIN = 60.0

        /** Below this, an opponent is close enough to dead that setting up is a waste. */
        const val NEARLY_DEAD_PERCENT = 35.0
    }

    enum class Kind { DAMAGE, SETUP, RECOVERY, PIVOT, STATUS, HAZARD, PHAZE, PROTECT, UTILITY }

    data class Assessment(
        val slot: MoveSlot,
        val kind: Kind,
        val effectiveness: Double,
        val estimate: BattleMath.Estimate?,
        val score: Double,
        val note: String? = null,
        val movesFirst: Boolean = false,
        /** Whether this finishes the opponent from where they actually are. */
        val killsNow: Boolean = false
    ) {
        val move: MoveInfo get() = slot.move
    }

    data class SwitchOption(
        val pokemon: OwnMon,
        val name: String,
        val incomingPercent: Double,
        val outgoingPercent: Double,
        val survives: Boolean,
        val score: Double
    )

    data class Advice(
        val assessments: List<Assessment>,
        val switchOptions: List<SwitchOption>,
        val recommendedSwitch: SwitchOption?,
        val bestMoveId: String?,
        val reason: String,
        val likelyIncomingPercent: Double?,
        val worstIncomingPercent: Double?,
        val critKills: Boolean,
        val survives: Boolean?,
        val weFaster: Boolean?,
        val ourName: String,
        val ourHpPercent: Double,
        val ourSpeed: Double,
        val ourBoosts: Map<String, Int>,
        val opponentName: String?,
        val opponentHpPercent: Double,
        val theirSpeed: Double,
        val theirBoosts: Map<String, Int>,
        val revealedMoveCount: Int,
        val revealedMoveNames: List<String>,
        /** Measured attack stat range, once we have watched them hit us. */
        val measuredPhysical: String?,
        val measuredSpecial: String?,
        val speedBound: String?,
        val opponentTypes: List<String>,
        val ourStatus: String?,
        val theirStatus: String?,
        val residualPercent: Double
    )

    private val proxyCache = mutableMapOf<String, MoveInfo?>()

    fun analyse(view: BattleView): Advice {
        val ours = view.active
        val opponent = view.foe
        val ourHp = ours.hpPercent
        val opponentHp = opponent.hpPercent

        // Measure the opponent from the damage they just dealt, before anything
        // downstream asks for their stats.
        memory.inference.onDecision(ours, opponent)

        // Two incoming numbers: what to expect, and what to plan around.
        val likelyIncoming = incoming(opponent, ours, BattleMath.Stance.LIKELY)
        val worstIncoming = incoming(opponent, ours, BattleMath.Stance.WORST)
        val critIncoming = incoming(opponent, ours, BattleMath.Stance.WORST, crit = true)
        val residual = BattleMath.residualPercent(ours.status)
        val survives = worstIncoming?.let { ourHp > it + residual }
        // Survives the normal case but not a critical hit: worth saying out loud
        // before committing to a setup turn.
        val critKills = critIncoming?.let { survives == true && ourHp <= it + residual } ?: false

        val ourSpeed = BattleMath.effectiveSpeed(
            ours.stat(StatId.SPE).toDouble(), ours.status, ours.stage(StatId.SPE)
        )
        val theirSpeed = BattleMath.effectiveSpeed(
            BattleMath.estimateStat(opponent, StatId.SPE).toDouble(), opponent.status,
            opponent.stage(StatId.SPE)
        ).let { estimated ->
            // Move order we have actually observed beats any estimate. If they
            // went first at equal priority, they are faster than we were, whatever
            // the base stats imply.
            val bound = memory.inference.speedBound(opponent)
            when {
                bound?.atLeast != null -> maxOf(estimated, bound.atLeast + 1.0)
                bound?.atMost != null -> minOf(estimated, bound.atMost - 1.0)
                else -> estimated
            }
        }
        val revealed = memory.revealedMoves(opponent)
        val theirPriority = revealed.maxOfOrNull { it.priority } ?: 0

        // Can we simply finish this right now? Everything else is judged against that.
        val canKoNow = view.moves.any { m ->
            m.usable && BattleMath.damageDealt(m.move, ours, opponent)?.koAgainst(opponentHp)?.possible == true
        }

        val ctx = Context(
            ours, opponent, view.foeTeamSize, survives, ourHp, opponentHp, residual, ourSpeed, theirSpeed, theirPriority, canKoNow
        )

        val bestDamage = view.moves.mapNotNull { BattleMath.damageDealt(it.move, ours, opponent) }.maxOfOrNull { it.expectedPercent } ?: 0.0

        val assessments = view.moves.map { assess(it, ctx, bestDamage) }
        val usable = assessments.filter { it.slot.usable }
        val best = usable.maxByOrNull { it.score }

        val switches = rankSwitches(view.bench, opponent)
        val bestSwitch = switches.maxByOrNull { it.score }
        // Only advise switching when it is clearly better and we are not winning.
        val recommendSwitch = bestSwitch
            ?.takeIf { !canKoNow && it.score > (best?.score ?: 0.0) + SWITCH_MARGIN }

        return Advice(
            assessments = assessments,
            switchOptions = switches,
            recommendedSwitch = recommendSwitch,
            bestMoveId = best?.move?.id,
            reason = when {
                recommendSwitch != null -> "switch to ${recommendSwitch.name} — this matchup is losing"
                best != null -> reasonFor(best, ctx)
                else -> "No usable move"
            },
            likelyIncomingPercent = likelyIncoming,
            worstIncomingPercent = worstIncoming,
            critKills = critKills,
            survives = survives,
            weFaster = ourSpeed > theirSpeed,
            ourName = ours.name,
            ourHpPercent = ourHp,
            ourSpeed = ourSpeed,
            ourBoosts = ours.boosts.filterValues { it != 0 },
            opponentName = opponent.name,
            opponentHpPercent = opponentHp,
            theirSpeed = theirSpeed,
            theirBoosts = opponent.boosts.filterValues { it != 0 },
            revealedMoveCount = revealed.size,
            revealedMoveNames = revealed.map { it.id },
            measuredPhysical = memory.inference.measuredFor(opponent).first
                ?.let { "${it.low}-${it.high} (${it.samples})" },
            measuredSpecial = memory.inference.measuredFor(opponent).second
                ?.let { "${it.low}-${it.high} (${it.samples})" },
            speedBound = memory.inference.speedBound(opponent)?.let { b ->
                when {
                    b.atLeast != null -> "faster than ${b.atLeast.toInt()}"
                    b.atMost != null -> "slower than ${b.atMost.toInt()}"
                    else -> null
                }
            },
            opponentTypes = opponent.types,
            ourStatus = ours.status,
            theirStatus = opponent.status,
            residualPercent = residual
        )
    }

    private class Context(
        val ours: OwnMon,
        val opponent: FoeMon,
        val theirTeamSize: Int?,
        val survives: Boolean?,
        val ourHp: Double,
        val opponentHp: Double,
        val residual: Double,
        val ourSpeed: Double,
        val theirSpeed: Double,
        val theirPriority: Int,
        val canKoNow: Boolean
    ) {
        fun movesFirst(priority: Int): Boolean =
            if (priority != theirPriority) priority > theirPriority else ourSpeed > theirSpeed

        val theyArePhysical: Boolean
            get() {
                val atk = opponent.baseStats[StatId.ATK] ?: 0
                val spa = opponent.baseStats[StatId.SPA] ?: 0
                return atk >= spa
            }

        val theirPositiveStages: Int get() = opponent.boosts.values.filter { it > 0 }.sum()
        val ourPositiveStages: Int get() = ours.boosts.values.filter { it > 0 }.sum()
    }

    private fun assess(slot: MoveSlot, ctx: Context, bestDamage: Double): Assessment {
        val move = slot.move
        val estimate = BattleMath.damageDealt(move, ctx.ours, ctx.opponent)
        val ko = estimate?.koAgainst(ctx.opponentHp)
        val effectiveness = TypeChart.against(move.type, ctx.opponent.types)
        val effect = MoveEffects.of(move.id)
        val tags = effect.tags
        val first = ctx.movesFirst(move.priority)

        val kind = classify(move, effect)
        val damageBase = damageScore(estimate, ko, first)

        var note: String? = null
        var score = when (kind) {
            Kind.DAMAGE -> damageBase
            Kind.SETUP -> setupScore(move, effect.setupStages, ctx).also { note = setupNote(ctx) }
            Kind.RECOVERY -> recoveryScore(ctx).also { note = "heal" }
            Kind.PIVOT -> pivotScore(damageBase, bestDamage, ctx).also { note = "pivot" }
            Kind.STATUS -> statusScore(move, tags, ctx, bestDamage).also { note = statusNote(tags, ctx) }
            Kind.HAZARD -> hazardScore(move.id, ctx).also { note = "hazard" }
            Kind.PHAZE -> phazeScore(damageBase, ctx).also { note = phazeNote(ctx) }
            Kind.PROTECT -> protectScore(ctx).also { note = "stall" }
            Kind.UTILITY -> damageBase.also { note = utilityNote(tags, ctx) }
        }

        score += utilityBonus(tags, ctx)

        if (MoveEffects.Tag.RECHARGE in tags && ko?.guaranteed != true) score *= 0.55
        if (MoveEffects.Tag.DRAIN in tags) score += (100.0 - ctx.ourHp) * 0.25
        if (MoveEffects.Tag.SELF_KO in tags) {
            score = if (ko?.guaranteed == true && ctx.ourHp < 35.0) Weights.fp(Weights.POKEMON_FULL) * 0.6 else 0.0
        }

        if (move.accuracy in 1.0..99.9) score *= (move.accuracy / 100.0)
        if (!slot.usable) score = -1.0

        return Assessment(
            slot, kind, effectiveness, estimate, score, note, first,
            killsNow = ko?.possible == true
        )
    }

    private fun classify(move: MoveInfo, effect: MoveEffects.Effect): Kind {
        val tags = effect.tags
        return when {
            MoveEffects.Tag.PIVOT in tags -> Kind.PIVOT
            MoveEffects.Tag.PHAZE in tags -> Kind.PHAZE
            MoveEffects.Tag.HAZARD in tags -> Kind.HAZARD
            MoveEffects.Tag.PROTECT in tags -> Kind.PROTECT
            MoveEffects.Tag.RECOVERY in tags -> Kind.RECOVERY
            tags.any { it in MoveEffects.STATUS_TAGS } -> Kind.STATUS
            effect.setupStages > 0 -> Kind.SETUP
            move.power > 0.0 -> Kind.DAMAGE
            else -> Kind.UTILITY
        }
    }

    private fun damageScore(
        estimate: BattleMath.Estimate?,
        ko: BattleMath.Ko?,
        first: Boolean
    ): Double {
        if (estimate == null || estimate.effectiveness == 0.0) return 0.0
        return when {
            ko?.guaranteed == true && first -> SCORE_KO_FIRST
            ko?.guaranteed == true -> SCORE_KO
            ko?.possible == true -> SCORE_MAYBE_KO + estimate.expectedPercent
            else -> estimate.expectedPercent
        }
    }

    /**
     * Setup is only worth a turn when we survive it, cannot simply win instead,
     * and are not already boosted.
     *
     * The last two conditions were the fix for the advisor buffing in front of a
     * nearly-dead opponent, and for buffing twice in a row.
     */
    /**
     * Setup is only worth a turn when we survive it, cannot simply win instead,
     * and are not already boosted.
     *
     * Offensive and defensive boosts are now valued separately — Foul Play rates
     * Attack, Special Attack and Speed at twice the defences, and treating Swords
     * Dance and Iron Defense as the same move was plainly wrong.
     */
    private fun setupScore(move: MoveInfo, stages: Int, ctx: Context): Double {
        if (ctx.survives != true) return 0.0
        // Killing it is strictly better than getting stronger first.
        if (ctx.canKoNow) return SCORE_POINTLESS
        // Nearly dead: just hit it. Boosting wastes the turn we would have won on.
        if (ctx.opponentHp <= NEARLY_DEAD_PERCENT) return SCORE_POINTLESS
        // One boost is a plan; two in a row is usually a stall that gets punished.
        if (ctx.ourPositiveStages >= 2) return SCORE_POINTLESS
        return if (MoveEffects.isDefensiveSetup(move.id)) Weights.defensiveBoost(stages)
        else Weights.offensiveBoost(stages)
    }

    private fun setupNote(ctx: Context) = when {
        ctx.canKoNow -> "just kill it"
        ctx.opponentHp <= NEARLY_DEAD_PERCENT -> "they're nearly dead"
        ctx.ourPositiveStages >= 2 -> "already boosted"
        ctx.survives == true -> "safe to boost"
        else -> "unsafe to boost"
    }

    private fun recoveryScore(ctx: Context): Double {
        if (ctx.ourHp > 80.0) return SCORE_POINTLESS
        if (ctx.canKoNow) return SCORE_POINTLESS
        if (ctx.survives == false && ctx.ourHp < 40.0) return Weights.fp(Weights.POKEMON_ALIVE) * 0.5
        // Healing is worth what it restores, capped by how much a Pokemon is worth.
        return (100.0 - ctx.ourHp).coerceAtMost(Weights.fp(Weights.POKEMON_HP))
    }

    private fun pivotScore(damageBase: Double, bestDamage: Double, ctx: Context): Double {
        if (ctx.canKoNow) return damageBase
        val badMatchup = bestDamage < 33.0 || ctx.survives == false
        return damageBase + if (badMatchup) Weights.fp(Weights.POKEMON_ALIVE) else 5.0
    }

    private fun statusScore(
        move: MoveInfo,
        tags: Set<MoveEffects.Tag>,
        ctx: Context,
        bestDamage: Double
    ): Double {
        val tag = tags.firstOrNull { it in MoveEffects.STATUS_TAGS } ?: return SCORE_POINTLESS
        if (!MoveEffects.statusCanApply(tag, ctx.opponent)) return 0.0
        if (TypeChart.against(move.type, ctx.opponent.types) == 0.0) return 0.0
        // No point crippling something that is about to faint.
        if (ctx.canKoNow || ctx.opponentHp <= NEARLY_DEAD_PERCENT) return SCORE_POINTLESS

        val turnsToWin = if (bestDamage <= 0.0) 99 else kotlin.math.ceil(ctx.opponentHp / bestDamage).toInt()

        // Base worth of the status itself, then a multiplier for how well it fits
        // this particular opponent.
        val base = when (tag) {
            MoveEffects.Tag.SLEEP -> Weights.status(BattleMath.SLEEP)
            MoveEffects.Tag.PARALYZE -> Weights.status(BattleMath.PARALYSIS)
            MoveEffects.Tag.TOXIC -> Weights.status(BattleMath.TOXIC)
            MoveEffects.Tag.BURN -> Weights.status(BattleMath.BURN)
            MoveEffects.Tag.POISON -> Weights.status(BattleMath.POISON)
            MoveEffects.Tag.CONFUSE -> Weights.fp(Weights.CONFUSION)
            else -> 0.0
        }
        // Winning the damage race outright beats crippling them on the way.
        if (turnsToWin <= 2) return base * 0.5

        val context = when (tag) {
            MoveEffects.Tag.SLEEP -> CONTEXT_STRONG
            MoveEffects.Tag.PARALYZE ->
                if (ctx.theirSpeed > ctx.ourSpeed) CONTEXT_STRONG else CONTEXT_GOOD
            MoveEffects.Tag.TOXIC -> if (turnsToWin >= 4) CONTEXT_STRONG else CONTEXT_GOOD
            MoveEffects.Tag.BURN -> if (ctx.theyArePhysical) CONTEXT_STRONG else CONTEXT_GOOD
            else -> CONTEXT_GOOD
        }
        return base * context
    }

    private fun statusNote(tags: Set<MoveEffects.Tag>, ctx: Context): String {
        val tag = tags.firstOrNull { it in MoveEffects.STATUS_TAGS } ?: return "status"
        if (ctx.opponent.status != null) return "already statused"
        if (!MoveEffects.statusCanApply(tag, ctx.opponent)) return "immune"
        if (ctx.canKoNow) return "just kill it"
        return tag.name.lowercase()
    }

    private fun hazardScore(moveId: String, ctx: Context): Double {
        if (memory.weHaveUsed(moveId)) return SCORE_POINTLESS
        if (ctx.canKoNow) return SCORE_POINTLESS
        if (ctx.theirTeamSize == 1) return SCORE_POINTLESS
        return hazardValue(moveId)
    }

    /**
     * Hazards are worth far less than our old band implied — Foul Play rates
     * Stealth Rock at a tenth of a Pokémon, where we had it near the top of the
     * utility scale. Sticky Web is the exception, being closer to a permanent
     * Speed drop on the whole team.
     */
    private fun hazardValue(moveId: String): Double = Weights.fp(
        when (moveId.lowercase()) {
            "stealthrock" -> Weights.STEALTH_ROCK
            "spikes" -> Weights.SPIKES
            "toxicspikes" -> Weights.TOXIC_SPIKES
            "stickyweb" -> Weights.STICKY_WEB
            else -> Weights.SPIKES
        }
    )

    private fun phazeScore(damageBase: Double, ctx: Context): Double {
        val stages = ctx.theirPositiveStages
        return if (stages > 0) damageBase + Weights.offensiveBoost(stages) else damageBase + 4.0
    }

    private fun phazeNote(ctx: Context) =
        if (ctx.theirPositiveStages > 0) "removes their +${ctx.theirPositiveStages}" else "forces switch"

    private fun protectScore(ctx: Context): Double {
        if (ctx.canKoNow) return SCORE_POINTLESS
        val theirResidual = BattleMath.residualPercent(ctx.opponent.status)
        return if (theirResidual > 0.0) theirResidual * 2.0 else Weights.fp(Weights.TAILWIND)
    }

    private fun utilityBonus(tags: Set<MoveEffects.Tag>, ctx: Context): Double {
        if (tags.isEmpty() || ctx.canKoNow) return 0.0
        var bonus = 0.0
        if (MoveEffects.Tag.LOWER_SPE in tags) {
            bonus += if (ctx.theirSpeed > ctx.ourSpeed) Weights.fp(Weights.STICKY_WEB) else 6.0
        }
        if (MoveEffects.Tag.LOWER_ATK in tags) bonus += if (ctx.theyArePhysical) Weights.offensiveBoost(1) * 0.5 else 4.0
        if (MoveEffects.Tag.LOWER_SPA in tags) bonus += if (!ctx.theyArePhysical) Weights.offensiveBoost(1) * 0.5 else 4.0
        if (MoveEffects.Tag.LOWER_DEF in tags || MoveEffects.Tag.LOWER_SPD in tags) bonus += Weights.defensiveBoost(1) * 0.5
        if (MoveEffects.Tag.LOWER_ACC in tags) bonus += Weights.fp(Weights.TAILWIND)
        if (MoveEffects.Tag.TAUNT in tags) bonus += Weights.fp(Weights.TAILWIND)
        if (MoveEffects.Tag.SCREEN in tags) bonus += Weights.fp(Weights.LIGHT_SCREEN)
        if (MoveEffects.Tag.SUBSTITUTE in tags) bonus += if (ctx.ourHp > 55.0) Weights.fp(Weights.SUBSTITUTE) else 3.0
        if (MoveEffects.Tag.LEECH in tags) {
            val grass = "grass" in ctx.opponent.types
            bonus += if (grass) 0.0 else Weights.fp(Weights.LEECH_SEED)
        }
        if (MoveEffects.Tag.TRAP in tags) bonus += Weights.fp(Weights.TAILWIND)
        if (MoveEffects.Tag.HAZARD_REMOVAL in tags) bonus += Weights.fp(Weights.STEALTH_ROCK)
        if (MoveEffects.Tag.WEATHER in tags || MoveEffects.Tag.TERRAIN in tags) bonus += Weights.fp(Weights.TAILWIND)
        return bonus
    }

    private fun utilityNote(tags: Set<MoveEffects.Tag>, ctx: Context): String? = when {
        MoveEffects.Tag.LOWER_SPE in tags && ctx.theirSpeed > ctx.ourSpeed -> "undo their speed"
        MoveEffects.Tag.LOWER_ATK in tags && ctx.theyArePhysical -> "blunt their attack"
        MoveEffects.Tag.SUBSTITUTE in tags -> "sub"
        MoveEffects.Tag.LEECH in tags -> "leech"
        MoveEffects.Tag.SCREEN in tags -> "screen"
        tags.isEmpty() -> null
        else -> tags.first().name.lowercase().replace('_', ' ')
    }

    // ---- Switching ---------------------------------------------------------

    /**
     * Scores every benched Pokémon as a switch-in.
     *
     * A switch-in eats one hit on the way in, so it is scored on what it takes
     * versus what it threatens back. Anything that does not survive the incoming
     * hit is discarded outright — bringing something in to die is worse than
     * staying.
     */
    fun rankSwitches(bench: List<OwnMon>, opponent: FoeMon): List<SwitchOption> {
        return bench.map { candidate ->
            val incoming = incoming(opponent, candidate, BattleMath.Stance.WORST) ?: 0.0
            val survives = candidate.hpPercent > incoming
            val outgoing = candidate.moves
                .mapNotNull { BattleMath.damageDealt(it, candidate, opponent)?.expectedPercent }
                .maxOrNull() ?: 0.0

            // Threat we bring, discounted by the hit we take getting in.
            val score = if (!survives) 0.0 else outgoing - (incoming * 0.8)

            SwitchOption(
                pokemon = candidate,
                name = candidate.name,
                incomingPercent = incoming,
                outgoingPercent = outgoing,
                survives = survives,
                score = score
            )
        }.sortedByDescending { it.score }
    }

    // ---- Incoming damage ---------------------------------------------------

    /**
     * The hardest number to get right, and the one the advisor was worst at.
     *
     * Revealed moves are used, but they do **not** replace the type-based proxies
     * until all four are known — seeing one move tells us nothing about the other
     * three, and the earlier version stopped guessing the moment it saw any move
     * at all. The proxies cover both same-type attacks and a super-effective
     * coverage move, because coverage is usually what actually kills you.
     */
    private fun incoming(
        opponent: FoeMon,
        defender: OwnMon,
        stance: BattleMath.Stance,
        crit: Boolean = false
    ): Double? {
        fun read(move: MoveInfo): Double? =
            BattleMath.damageTaken(move, opponent, defender, memory.inference, stance, crit)
                ?.let { e -> if (stance == BattleMath.Stance.WORST) e.maxPercent else e.expectedPercent }

        val revealed = memory.revealedMoves(opponent)
        val fromRevealed = revealed.mapNotNull { read(it) }

        // Once all four are known there is nothing left to guess at.
        if (revealed.size >= 4) return fromRevealed.maxOrNull()

        val proxies = mutableListOf<Double>()
        // Same-type attacks, at a realistic high base power rather than a mid one.
        opponent.types.forEach { type ->
            proxy(type)?.let { t -> read(t)?.let { proxies += it } }
        }
        // A coverage move of whatever type hurts us most. They very often have one,
        // and it is usually what actually does the killing.
        bestCoverageAgainst(defender)?.let { t -> read(t)?.let { proxies += it } }

        return (fromRevealed + proxies).maxOrNull()
    }

    /** The type that hits [defender] hardest, as a representative strong move. */
    private fun bestCoverageAgainst(defender: OwnMon): MoveInfo? {
        val worst = TypeChart.types().maxByOrNull { typeId ->
            TypeChart.against(typeId, defender.types)
        } ?: return null
        return proxy(worst)
    }

    /** A representative strong attacking move of the given type. */
    private fun proxy(typeId: String): MoveInfo? = proxyCache.getOrPut(typeId) {
        val ofType = dex.all.filter { it.type == typeId && it.power > 0.0 }
        ofType.firstOrNull { it.power in 95.0..110.0 && it.accuracy >= 90.0 }
            ?: ofType.filter { it.accuracy >= 85.0 }.maxByOrNull { it.power }
            ?: ofType.maxByOrNull { it.power }
    }

    private fun reasonFor(best: Assessment, ctx: Context): String {
        val speed = if (best.movesFirst) {
            if (best.move.priority > 0) "priority, you go first" else "you outspeed"
        } else "you move second"

        return when (best.kind) {
            Kind.SETUP -> "safe to set up — you survive their best hit" +
                (if (ctx.residual > 0) " plus chip" else "")
            Kind.RECOVERY -> "heal — you're low and can afford the turn"
            Kind.PIVOT -> "pivot out — this matchup is losing"
            Kind.HAZARD -> "set hazards while you have the turn"
            Kind.PHAZE ->
                if (ctx.theirPositiveStages > 0) "force them out and wipe their +${ctx.theirPositiveStages}"
                else "force a switch"
            Kind.PROTECT ->
                if (BattleMath.residualPercent(ctx.opponent.status) > 0) "stall — their status is ticking"
                else "scout their move"
            Kind.STATUS -> "status them — this is going long"
            Kind.UTILITY -> best.note ?: "best available"
            Kind.DAMAGE -> {
                val e = best.estimate
                when {
                    e == null -> "best available"
                    e.effectiveness == 0.0 -> "no effect"
                    best.killsNow && e.koAgainst(ctx.opponentHp).guaranteed -> "kills it, $speed"
                    best.killsNow -> "can finish it this turn, $speed"
                    ctx.survives == false -> "highest damage, but you may not survive"
                    else -> e.koAgainst(ctx.opponentHp).hits?.let { "best damage — ${it} more hits, $speed" }
                        ?: "best damage, $speed"
                }
            }
        }
    }
}
