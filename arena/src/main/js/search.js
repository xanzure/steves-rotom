'use strict';
/*
 * Looks several turns ahead with Monte Carlo tree search, on copies of the battle
 * played by Cobblemon's own engine.
 *
 * Both players choose at once, so each node keeps separate statistics for each side
 * and both pick by UCB1 ("decoupled UCT"). Luck is handled by replaying: a node stands
 * for the choices that led to it, and every visit rolls new dice. The opponent's team
 * is guessed afresh on every visit, so a move has to do well against many possible teams.
 *
 * Mode 'cheat' skips the guessing and uses the opponent's real team. It only exists to
 * measure how much the missing information costs. So do the 'peek-' modes, one kind at a time.
 */
const path = require('path');
const {dump} = require('./dump');

/** Balance between trying the best-looking choice and trying others. Values are 0 to 1. */
const EXPLORE = 0.5;
/** A side ahead by this many points is judged about 73% likely to win. A healthy Pokemon is 130. */
const SCALE = 130;

// Position values from poke-engine; the same ones, with credit, are in brain's Weights.kt.
const STATUS = {frz: -40, slp: -25, par: -25, tox: -30, psn: -10, brn: -25};
const VOLATILES = {leechseed: -30, substitute: 40, confusion: -20};
const BOOSTS = {atk: 30, spa: 30, spe: 30, def: 15, spd: 15};
const HAZARDS = {stealthrock: -10, spikes: -7, toxicspikes: -7, stickyweb: -25};
const SCREENS = {reflect: 20, lightscreen: 20, auroraveil: 40, tailwind: 7};

function points(side) {
	let total = 0;
	let reserves = 0;
	for (const mon of side.pokemon) {
		if (mon.fainted || !mon.hp) continue;
		total += 30 + 100 * mon.hp / mon.maxhp + (STATUS[mon.status] || 0);
		if (!mon.isActive) { reserves++; continue; }
		for (const id in VOLATILES) if (mon.volatiles[id]) total += VOLATILES[id];
		for (const id in BOOSTS) total += BOOSTS[id] * mon.boosts[id];
	}
	for (const id in side.sideConditions) {
		total += (HAZARDS[id] || 0) * (side.sideConditions[id].layers || 1) * reserves + (SCREENS[id] || 0);
	}
	return total;
}

/** How likely `side` is to win from here, 0 to 1. */
function evaluate(side) {
	if (side.battle.ended) return side.battle.winner === side.name ? 1 : side.battle.winner ? 0 : 0.5;
	return 1 / (1 + Math.exp((points(side.foe) - points(side)) / SCALE));
}

/** Every choice open to a side: a stable name -> what to tell the engine. Null when it has none to make. */
function choices(side) {
	const request = side.activeRequest;
	if (!request || request.wait || side.isChoiceDone()) return null;
	const found = new Map();
	const reviving = request.forceSwitch && side.pokemon.some(p => p.isActive && side.slotConditions[p.position].revivalblessing);
	if (!request.forceSwitch) {
		request.active[0].moves.forEach((m, i) => {
			if (!m.disabled && m.pp !== 0) found.set(m.id, `move ${i + 1}`);
		});
	}
	if (request.forceSwitch || !request.active[0].trapped) {
		side.pokemon.forEach((p, i) => {
			if (!p.isActive && (reviving ? p.fainted : !p.fainted)) found.set('>' + p.uuid, `switch ${i + 1}`);
		});
	}
	if (!found.size) found.set('default', 'default');
	return found;
}

function apply(side, choice) {
	if (choice === 'default' || !side.choose(choice)) {
		// Something the player could not see, such as Arena Trap.
		side.clearChoice();
		side.autoChoose();
	}
}

module.exports = root => {
	const {State} = require(path.join(root, 'sim/state'));
	const {Pokemon} = require(path.join(root, 'sim/pokemon'));
	const {PRNG} = require(path.join(root, 'sim/prng'));
	const {Dex} = require(path.join(root, 'sim/dex'));
	let guesser = null;

	/** Reveals one kind of secret, only to measure which guess costs the most. */
	function peek(facts, mon, mode) {
		if (['peek-moves', 'peek-all', 'peek-seen'].includes(mode)) facts.moves = mon.baseMoveSlots.map(slot => slot.id);
		if (['peek-items', 'peek-all', 'peek-seen'].includes(mode)) Object.assign(facts, {item: mon.item, ability: mon.ability});
		return facts;
	}

	/** Fills in everything about the opponent that `side` has not been shown. */
	function hideAndGuess(battle, side, known, random, mode, teams) {
		guesser = guesser || require('./guess')(Dex);
		const foe = side.foe;
		const shown = mon => (known[(mon.illusion || mon).uuid] || {}).seen || mon.isActive;
		const speciesOf = mon => (mon.transformed && !mon.illusion ? mon.baseSpecies : (mon.illusion || mon).species).id;
		// With real teams to learn from, imagine one that fits everything seen so far.
		const imagined = teams && guesser.imagine(teams.pool, teams.style, foe.pokemon.filter(shown).map(mon =>
			({species: speciesOf(mon), ...known[(mon.illusion || mon).uuid]})), random, teams.plain);
		foe.pokemon.forEach((mon, i) => {
			const disguise = mon.illusion;
			const uuid = (disguise || mon).uuid;
			const facts = peek({...known[uuid]}, disguise || mon, mode);
			const seen = facts.seen || mon.isActive;
			const base = disguise || mon;
			const set = guesser.guessSet({
				species: seen ? (mon.transformed && !disguise ? mon.baseSpecies : base.species).id : mode === 'peek-species' || mode === 'peek-all' ? mon.baseSpecies.id : guesser.randomSpecies(random),
				level: seen || mode === 'peek-species' || mode === 'peek-all' ? base.level : side.active[0].level,
				gender: seen ? base.gender || 'N' : undefined,
				moves: seen || mode === 'peek-all' ? facts.moves || [] : [], ...(seen || mode !== 'peek-seen' ? {ability: facts.ability, item: facts.item} : {}), clues: facts.clues,
			}, random, imagined, !seen);
			// Cheats that show what clues about a Pokemon already seen could be worth at the very most.
			if (seen && mode.startsWith('real-peek')) {
				const {item, ability, nature, evs, ivs, moves, movesInfo} = base.set;
				Object.assign(set, {item, ability, nature, evs: {...evs}, ivs: {...ivs}}, mode === 'real-peek-set' ? {moves: [...moves], movesInfo: structuredClone(movesInfo)} : {});
			}
			set.uuid = mon.uuid;
			const guess = new Pokemon(set, foe);
			foe.team[foe.team.indexOf(mon.set)] = set;
			if (!seen) {
				guess.position = mon.position;
				foe.pokemon[i] = guess;
				return;
			}
			// Keep everything on screen, and swap out what is not.
			const percent = Math.ceil(mon.hp / mon.maxhp * 100) / 100; // players only see whole percents
			mon.set = set;
			mon.baseMoveSlots = guess.baseMoveSlots.map(slot => (facts.moves || []).includes(slot.id) && mon.baseMoveSlots.find(old => old.id === slot.id) || slot);
			mon.baseStoredStats = guess.baseStoredStats;
			mon.maxhp = guess.maxhp;
			mon.baseMaxhp = guess.baseMaxhp;
			mon.hp = mon.fainted ? 0 : Math.max(1, Math.floor(mon.maxhp * percent));
			if (disguise) {
				Object.assign(mon, {illusion: null, species: guess.species, baseSpecies: guess.baseSpecies, types: guess.types, baseTypes: guess.baseTypes});
			}
			if (!mon.transformed) {
				mon.moveSlots = mon.baseMoveSlots.slice();
				mon.storedStats = {...guess.storedStats};
				if (facts.ability === undefined) {
					mon.ability = guess.ability;
					mon.abilityState = {id: mon.ability, target: mon};
				}
			}
			if (facts.ability === undefined) mon.baseAbility = guess.baseAbility;
			if (facts.item === undefined) {
				mon.item = guess.item;
				mon.itemState = {id: mon.item, target: mon};
				delete mon.volatiles.choicelock;
			}
		});
		// Pivoting first leaves their chosen move waiting in the queue, unseen by us.
		for (const action of battle.queue.list) {
			if (action.choice !== 'move' || action.pokemon.side !== foe) continue;
			const slots = action.pokemon.moveSlots;
			action.move = battle.dex.getActiveMove(slots[Math.floor(random() * slots.length)].id);
		}
	}

	/** Nobody is told how long sleep and confusion will last. */
	function rerollTimers(battle, random) {
		for (const side of battle.sides) {
			for (const mon of side.pokemon) {
				if (mon.status === 'slp' && mon.statusState.startTime) {
					const asleep = mon.statusState.startTime - mon.statusState.time;
					mon.statusState.startTime = Math.max(asleep + 1, 2 + Math.floor(random() * 3));
					mon.statusState.time = mon.statusState.startTime - asleep;
				}
				if (mon.volatiles.confusion) mon.volatiles.confusion.time = 1 + Math.floor(random() * 4);
			}
		}
	}

	/** A playable copy, with `side` still to choose and nothing given away about the other player's choice. */
	function copy(state, sideId, known, mode, random, teams) {
		const battle = State.deserializeBattle(state);
		battle.log = [];
		battle.inputLog = [];
		battle.prng = new PRNG([0, 0, 0, 0].map(() => Math.floor(random() * 0x10000)));
		const side = battle.sides.find(s => s.id === sideId);
		for (const s of battle.sides) s.clearChoice();
		if (mode !== 'cheat') hideAndGuess(battle, side, known, random, mode, teams);
		rerollTimers(battle, random);
		battle.getRequests(battle.requestState).forEach((request, i) => { battle.sides[i].activeRequest = request; });
		return side;
	}

	const newNode = () => ({visits: 0, stats: [new Map(), new Map()], children: new Map()});

	/** UCB1 over the choices available this time. Anything untried comes first, in random order. */
	function select(node, who, options, random) {
		const stats = node.stats[who];
		const untried = [...options.keys()].filter(name => !stats.has(name));
		if (untried.length) return untried[Math.floor(random() * untried.length)];
		let best = null;
		let bestScore = -Infinity;
		for (const name of options.keys()) {
			const {visits, total} = stats.get(name);
			const score = total / visits + EXPLORE * Math.sqrt(Math.log(node.visits) / visits);
			if (score > bestScore) [best, bestScore] = [name, score];
		}
		return best;
	}

	/** Plays one line through the tree and returns how good it was for us. */
	function explore(node, side, depth, random) {
		const battle = side.battle;
		if (battle.ended || !depth) return evaluate(side);
		const sides = [side, side.foe];
		const picks = sides.map((s, who) => {
			const options = choices(s);
			if (!options) return null;
			const name = select(node, who, options, random);
			return {name, choice: options.get(name)};
		});
		const turn = battle.turn;
		picks.forEach((pick, who) => { if (pick) apply(sides[who], pick.choice); });
		battle.commitDecisions();

		const key = picks.map(pick => pick ? pick.name : '').join('|');
		let child = node.children.get(key);
		// Replacing a fainted Pokemon is part of the same turn.
		const left = battle.turn > turn ? depth - 1 : depth;
		let value;
		if (child) {
			value = explore(child, side, left, random);
		} else {
			node.children.set(key, child = newNode());
			value = evaluate(side);
		}
		node.visits++;
		picks.forEach((pick, who) => {
			if (!pick) return;
			const stat = node.stats[who].get(pick.name) || {visits: 0, total: 0};
			stat.visits++;
			stat.total += who ? 1 - value : value;
			node.stats[who].set(pick.name, stat);
		});
		return value;
	}

	/** Seeded dice, and the battle as text to make copies from. */
	function prepare(battle, seed) {
		let state = seed >>> 0;
		const random = () => { // mulberry32
			state = state + 0x6D2B79F5 >>> 0;
			let t = Math.imul(state ^ state >>> 15, 1 | state);
			t = t + Math.imul(t ^ t >>> 7, 61 | t) ^ t;
			return ((t ^ t >>> 14) >>> 0) / 4294967296;
		};
		// Copies look their rules up by name. Without this they would silently use plain Gen 9 rules.
		const snapshot = JSON.parse(JSON.stringify({...State.serializeBattle(battle), log: [], inputLog: [], formatid: FORMAT_ID}));
		if (!Dex.formats.rulesetCache.has(FORMAT_ID)) Dex.formats.rulesetCache.set(FORMAT_ID, battle.format);
		return {random, snapshot};
	}

	/** Returns the choice for `sideId` to make now, in Showdown's notation. */
	function search(battle, sideId, known, {iterations, depth, mode, seed}) {
		const legal = choices(battle.sides.find(s => s.id === sideId));
		if (legal.size === 1) return [...legal.values()][0];
		const {random, snapshot} = prepare(battle, seed);

		const tree = newNode();
		for (let i = 0; i < iterations; i++) explore(tree, copy(snapshot, sideId, known, mode, random), depth, random);

		const tried = [...tree.stats[0]].filter(([name]) => legal.has(name));
		if (!tried.length) return 'default';
		return legal.get(tried.reduce((a, b) => b[1].visits > a[1].visits ? b : a)[0]);
	}

	const setsFor = (pool, id) => (guesser = guesser || require('./guess')(Dex)).setsFor(pool, id);

	/** What is known, plus what clues say. `odds` holds one number per set in setsFor. The other modes never see the clues. */
	function withClues(known, pool, odds) {
		return Object.fromEntries(Object.entries(known).map(([id, facts]) => {
			const {item = facts.likely, likely, not, ...rest} = facts;
			return [id, {...rest, item, clues: {not: not || [], odds: odds[id] ? new Map(setsFor(pool, odds[id].species).map((set, i) => [set, odds[id].odds[i]])) : null}}];
		}));
	}

	/** Several versions of the battle as `sideId` might imagine it, for the Kotlin search. */
	function guesses(battle, sideId, known, {count, mode, seed, pool, style, plain, odds = {}}) {
		if (mode === 'real-clues') known = withClues(known, pool, odds);
		const {random, snapshot} = prepare(battle, seed);
		return Array.from({length: count}, () => dump(copy(snapshot, sideId, known, mode, random, pool && {pool, style, plain}).battle));
	}

	return {search, guesses, copy, evaluate, setsFor};
};

const FORMAT_ID = 'arenasearch';
