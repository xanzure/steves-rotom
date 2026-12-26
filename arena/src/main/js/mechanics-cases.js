'use strict';
/*
 * Sets up random situations in the real engine and prints what it does, so the
 * brain's own calculations can be compared with it.
 * Usage: node mechanics-cases.js <showdown dir> <first seed> <count>. One JSON object per line.
 *
 * The move is really used, through the same code path as in a battle. Damage is
 * captured inside that path once per roll, so every ability, item, weather and
 * immunity check has had its say.
 */
const path = require('path');
const root = path.resolve(process.argv[2]);
const {Battle} = require(path.join(root, 'sim/battle'));
const Dex = require(path.join(root, 'sim/dex')).Dex.mod('cobblemon');
const {PRNG} = require(path.join(root, 'sim/prng'));

const FORMAT = {mod: 'cobblemon', gameType: 'singles', gen: 9, effectType: 'Format', ruleset: ['Obtainable', '+Past', '+Unobtainable']};
const toID = text => ('' + text).toLowerCase().replace(/[^a-z0-9]+/g, '');
const real = x => x.exists && x.isNonstandard !== 'CAP' && x.isNonstandard !== 'Custom';
const SPECIES = Dex.species.all().filter(s => real(s) && !s.isMega && !s.isPrimal && !/Gmax|Tera$|Terastal|Stellar/.test(s.name) && s.baseStats.hp > 1);
const MOVES = Dex.moves.all().filter(m => real(m) && !m.isZ && !m.isMax && m.category !== 'Status' && !['beatup', 'skydrop'].includes(m.id));
const HEALS = Dex.moves.all().filter(m => real(m) && m.category === 'Status' && (m.heal && m.target === 'self' || ['moonlight', 'morningsun', 'synthesis', 'shoreup', 'rest', 'strengthsap', 'junglehealing', 'lunarblessing'].includes(m.id)));
const MOVE_RULES = MOVES.filter(m => m.basePowerCallback || m.damageCallback || m.onBasePower || m.onModifyType || m.onModifyMove || m.onEffectiveness || !m.basePower);
const ABILITIES = Dex.abilities.all().filter(a => real(a) && a.id !== 'noability');
const HOOK = /BasePower|Modify(Atk|Def|SpA|SpD|Spe|Damage|STAB|Type|Move|Weight|Crit|Boost|Priority)|Effectiveness|TryHit|CriticalHit|Weather|Residual|Immunity|TryMove/;
const matters = x => Object.keys(x).concat(Object.keys(x.condition || {})).some(k => HOOK.test(k)) ||
	['levitate', 'klutz', 'neutralizinggas', 'cloudnine', 'airlock', 'shellarmor', 'battlearmor', 'airballoon', 'ironball', 'ringtarget', 'utilityumbrella', 'abilityshield', 'leftovers', 'blacksludge'].includes(x.id);
const ABILITY_RULES = ABILITIES.filter(matters);
const OLD = ['berry', 'goldberry', 'pinkbow', 'polkadotbow', 'berryjuice']; // second generation only, and never in Cobblemon
const ITEMS = Dex.items.all().filter(i => real(i) && !OLD.includes(i.id) && !i.megaStone && !i.zMove);
const ITEM_RULES = ITEMS.filter(i => matters(i) || i.isGem);
const AILMENTS = ['thunderwave', 'stunspore', 'glare', 'willowisp', 'poisonpowder', 'poisongas', 'toxic', 'spore', 'sleeppowder', 'hypnosis', 'sing', 'yawn', 'confuseray', 'supersonic', 'sweetkiss', 'darkvoid'];
const STATS = ['hp', 'atk', 'def', 'spa', 'spd', 'spe'];
const VOLATILES = ['flashfire', 'charge', 'smackdown', 'magnetrise', 'glaiverush', 'minimize', 'focusenergy', 'leechseed', 'aquaring', 'ingrain', 'saltcure', 'curse', 'gastroacid', 'embargo', 'tarshot'];

function run(seed) {
	const rng = new PRNG([seed & 0xffff, (seed >>> 16) + 1, 77, 5]);
	const pick = list => rng.sample(list);
	const chance = (n, d) => rng.randomChance(n, d);
	const move = Dex.moves.get(chance(1, 2) ? pick(MOVE_RULES).id : pick(MOVES).id);

	const set = (prefix) => {
		const species = pick(SPECIES);
		const ability = chance(3, 4) ? pick(ABILITY_RULES) : pick(ABILITIES);
		const item = chance(1, 4) ? null : chance(3, 4) ? pick(ITEM_RULES) : pick(ITEMS);
		const ivs = {}, evs = {};
		for (const s of STATS) { ivs[s] = rng.next(32); evs[s] = 4 * rng.next(64); }
		const moves = [prefix === 'a' ? move.id : 'tackle', 'splash'];
		return {
			name: species.name, species: species.name, uuid: prefix, ability: ability.name, item: item ? item.name : '',
			level: 1 + rng.next(100), nature: pick(Dex.natures.all()).name, ivs, evs, moves, happiness: rng.next(256),
			movesInfo: moves.map(() => ({pp: 5, maxPp: 5})),
		};
	};
	const battle = new Battle({format: FORMAT, seed: [seed & 0xffff, 1, 2, 3], p1: {name: 'p1', team: [set('a'), set('c')]}, p2: {name: 'p2', team: [set('b'), set('d')]}});
	for (const side of battle.sides) if (side.activeRequest && side.activeRequest.teamPreview) side.autoChoose();
	if (battle.allChoicesDone()) battle.commitDecisions();
	const user = battle.sides[0].active[0], target = battle.sides[1].active[0];

	// Entry effects have run and may have changed things; now impose the situation.
	battle.field.clearWeather();
	battle.field.clearTerrain();
	battle.field.pseudoWeather = {};
	const quietly = (event, f) => { const old = battle.runEvent; battle.runEvent = (name, ...rest) => event.includes(name) ? (rest[3] === undefined ? true : rest[3]) : old.call(battle, name, ...rest); try { f(); } finally { battle.runEvent = old; } };
	quietly(['SetWeather', 'WeatherChange', 'TerrainChange', 'TryTerrain'], () => {
		if (chance(1, 2)) battle.field.setWeather(pick(['sunnyday', 'raindance', 'sandstorm', 'snow', 'hail', 'desolateland', 'primordialsea', 'deltastream']), user);
		if (chance(1, 3)) battle.field.setTerrain(pick(['electricterrain', 'grassyterrain', 'mistyterrain', 'psychicterrain']), user);
		for (const room of ['gravity', 'magicroom', 'wonderroom']) if (chance(1, 15)) battle.field.addPseudoWeather(room, user);
	});
	for (const p of [user, target]) {
		for (const v of Object.keys(p.volatiles)) delete p.volatiles[v];
		for (const s of ['atk', 'def', 'spa', 'spd', 'spe']) p.boosts[s] = chance(1, 3) ? rng.next(13) - 6 : 0;
		p.hp = chance(1, 2) ? p.maxhp : 1 + rng.next(p.maxhp);
		p.status = ''; p.statusState = {};
		// Leave out states that cannot last, like a poisoned Pokemon holding a Pecha Berry.
		const cures = p.getAbility().onUpdate || p.getAbility().onSetStatus || (p.getItem().isBerry && p.getItem().onUpdate);
		if (chance(1, 3) && !cures) {
			p.status = pick(['brn', 'par', 'psn', 'tox', 'slp']);
			p.statusState = {id: p.status, target: p, stage: p.status === 'tox' ? rng.next(16) : undefined, time: 3, startTime: 3};
		}
		for (const v of VOLATILES) {
			if (chance(1, 14)) p.volatiles[v] = {id: v, target: p, source: p.side.foe.active[0], sourceSlot: p.side.foe.active[0].getSlot(), name: v, duration: 5, layers: 1};
		}
		if (['protosynthesis', 'quarkdrive'].includes(p.ability) && chance(1, 2)) {
			p.volatiles[p.ability] = {id: p.ability, target: p, bestStat: p.getBestStat(false, true)};
		}
		for (const c of ['reflect', 'lightscreen', 'auroraveil', 'tailwind', 'luckychant']) {
			if (chance(1, 8)) p.side.sideConditions[c] = {id: c, target: p.side, duration: 5};
		}
		p.side.totalFainted = rng.next(6);
		if (p.ability === 'supremeoverlord') p.abilityState.fallen = Math.min(p.side.totalFainted, 5);
		if (p.ability === 'slowstart' && chance(1, 2)) p.volatiles.slowstart = {id: 'slowstart', target: p, duration: 5};
		p.statsLoweredThisTurn = false;
		p.newlySwitched = false; p.activeTurns = 1;
		p.speed = p.getActionSpeed();
	}
	const facts = {targetStillToMove: chance(1, 2), targetWillAttack: chance(4, 5), firstTurnOut: chance(1, 2), targetJustArrived: chance(1, 8)};
	user.activeMoveActions = facts.firstTurnOut ? 1 : 2;
	if (facts.targetJustArrived) { target.newlySwitched = true; target.activeTurns = 0; }

	const describe = p => {
		const plain = {};
		for (const s of ['atk', 'def', 'spa', 'spd', 'spe']) plain[s] = p.storedStats[s];
		return {
			species: p.species.id, types: p.getTypes().map(toID), level: p.level, hp: p.hp, maxHp: p.maxhp, stats: plain,
			boosts: {...p.boosts}, status: p.status || null, ability: p.ability, item: p.item,
			volatiles: Object.keys(p.volatiles), weightKg: p.weighthg / 10, gender: p.gender, friendship: p.happiness,
			side: Object.fromEntries(Object.keys(p.side.sideConditions).map(c => [c, 1])), faintedAllies: p.side.totalFainted,
			toxicTurns: p.status === 'tox' ? p.statusState.stage : 0,
		};
	};
	const wantCrit = chance(1, 4);
	const result = {
		seed, move: move.id, moveType: move.id === 'hiddenpower' ? toID(user.hpType || 'dark') : toID(move.type), crit: wantCrit, turn: facts, user: describe(user), target: describe(target),
		field: {weather: battle.field.weather, terrain: battle.field.terrain, rooms: Object.keys(battle.field.pseudoWeather)},
		speeds: [user.getStat('spe'), target.getStat('spe')], afterTurn: null, rolls: null,
	};

	// End of turn, on a copy, because it changes HP.
	{
		const {State} = require(path.join(root, 'sim/state'));
		let copy;
		try { copy = State.deserializeBattle(State.serializeBattle(battle)); } catch (e) { copy = null; }
		if (copy) {
			copy.runEvent = (old => (name, ...rest) => ['SetStatus', 'TrySetStatus'].includes(name) ? false : old.call(copy, name, ...rest))(copy.runEvent);
			copy.randomChance = () => false;
			copy.residualEvent('Residual');
			if (!copy.ended) copy.eachEvent('Update');
			result.afterTurn = copy.sides.map(s => s.active[0].hp);
		}
	}

	// Coming in on hazards, on another copy.
	{
		const {State} = require(path.join(root, 'sim/state'));
		const copy = State.deserializeBattle(State.serializeBattle(battle));
		const p = copy.sides[0].active[0];
		result.hazards = {};
		if (chance(2, 3)) result.hazards.stealthrock = 1;
		if (chance(2, 3)) result.hazards.spikes = 1 + rng.next(3);
		for (const [id, layers] of Object.entries(result.hazards)) {
			const state = p.side.sideConditions[id] = {id, target: p.side, layers};
			const condition = copy.dex.conditions.get(id);
			copy.effectState = state;
			if (p.hp) copy.singleEvent('EntryHazard', condition, state, p);
		}
		result.afterEntry = p.hp;
	}
	// One healing move, on a third copy.
	{
		const {State} = require(path.join(root, 'sim/state'));
		const copy = State.deserializeBattle(State.serializeBattle(battle));
		const [p, foe] = copy.sides.map(s => s.active[0]);
		const heal = pick(HEALS);
		const events = copy.runEvent;
		// Only the amount is under test, not whether the opponent would block the move.
		copy.runEvent = (name, ...rest) => ['TryHit', 'TryPrimaryHit', 'BeforeMove', 'TryMove'].includes(name) ? true : events.call(copy, name, ...rest);
		copy.randomChance = () => true;
		p.volatiles = Object.assign(p.volatiles, {});
		const active = Dex.getActiveMove(heal.id);
		copy.setActiveMove(active, p, heal.target === 'self' ? p : foe);
		const before = p.hp;
		copy.actions.moveHit(heal.target === 'self' || heal.target === 'allies' ? p : foe, p, active);
		result.heal = {move: heal.id, before, after: p.hp};
	}

	// One status move, on a fourth copy, always accurate and against a healthy target.
	{
		const {State} = require(path.join(root, 'sim/state'));
		const copy = State.deserializeBattle(State.serializeBattle(battle));
		const [p, foe] = copy.sides.map(s => s.active[0]);
		p.status = foe.status = '';
		const guard = chance(1, 6) ? 'safeguard' : null;
		if (guard) foe.side.sideConditions.safeguard = {id: 'safeguard', target: foe.side, duration: 5};
		const ailment = pick(AILMENTS);
		copy.randomChance = (n, d) => d === 100 || n === d;
		copy.queue.willMove = () => null;
		// A Lum Berry would hide what happened, and is a different question.
		foe.eatItem = () => false;
		copy.actions.useMove(Dex.getActiveMove(ailment), p, foe);
		result.ailment = {move: ailment, guard, landed: !!(foe.status || foe.volatiles.confusion || foe.volatiles.yawn)};
	}
	const build = p => ({base: p.baseSpecies.baseStats, ivs: p.set.ivs, evs: p.set.evs, plus: p.getNature().plus || '', minus: p.getNature().minus || '',
		stats: {...p.baseStoredStats, hp: p.baseMaxhp}, hiddenPower: toID(p.hpType)});
	result.build = build(user);

	battle.queue.willMove = p => p === target && facts.targetStillToMove ?
		{choice: 'move', pokemon: target, move: Dex.getActiveMove(facts.targetWillAttack ? 'tackle' : 'splash')} : null;
	battle.randomChance = (n, d) => n === 1 && [24, 8, 2].includes(d) ? wantCrit : d === 100 || n === d;
	// A resist berry counts for every roll, unless the user stops berries being eaten.
	target.eatItem = () => !user.hasAbility(['unnerve', 'asone', 'asoneglastrier', 'asonespectrier']);
	const hits = [];
	const original = battle.actions.getDamage;
	battle.actions.getDamage = function (source, victim, active, quiet) {
		if (source !== user || victim !== target) return original.call(this, source, victim, active, quiet);
		const rolls = [];
		// Some moves change their user while working out damage, so put it back each time.
		const {hp, fainted} = source;
		const kept = JSON.stringify(Object.keys(source.volatiles).map(v => [v, {...source.volatiles[v], target: undefined, source: undefined}]));
		for (let k = 15; k >= 0; k--) {
			source.hp = hp; source.fainted = fainted;
			for (const v of Object.keys(source.volatiles)) delete source.volatiles[v];
			for (const [v, state] of JSON.parse(kept)) source.volatiles[v] = {...state, target: source, source: victim};
			battle.randomizer = x => battle.trunc(battle.trunc(x * (100 - k)) / 100);
			rolls.push(original.call(this, source, victim, active, true));
		}
		hits.push(rolls);
		return rolls[0];
	};
	const active = Dex.getActiveMove(move.id);
	let priority = Dex.moves.get(move.id).priority;
	priority = battle.singleEvent('ModifyPriority', active, null, user, null, null, priority);
	priority = battle.runEvent('ModifyPriority', user, null, active, priority);
	active.priority = priority;
	if (move.flags.charge) user.volatiles[move.id] = {id: move.id, target: user}; // already charged
	user.lastMove = null;
	battle.setActiveMove(active, user, target);
	battle.actions.useMove(active, user, target);
	result.dealt = result.hpAfterMove = 0;
	if (active.totalDamage) { result.dealt = active.totalDamage; result.hpAfterMove = user.hp; }
	result.priority = priority;
	result.rolls = hits.length && hits[0].every(r => typeof r === 'number') ? hits[0] : null;
	return result;
}

const first = Number(process.argv[3]), count = Number(process.argv[4]);
for (let seed = first; seed < first + count; seed++) {
	try { process.stdout.write(JSON.stringify(run(seed)) + '\n'); } catch (e) { process.stdout.write(JSON.stringify({seed, error: String(e && e.stack).slice(0, 400)}) + '\n'); }
}
