'use strict';
/*
 * Fills in the parts of a Pokemon a player has not seen with a plausible guess,
 * from what anyone could look up about its species. It deliberately uses nothing
 * from the random battle generator: the arena's opponents come from there.
 *
 * Given real teams to learn from, it draws on those first: a team that resembles what has
 * been seen supplies the Pokemon still hidden and the likeliest sets.
 */

/** Attacks nobody would guess: they only work under a condition, or land late. */
const SITUATIONAL = new Set([
	'belch', 'burnup', 'doomdesire', 'doubleshock', 'dreameater', 'fakeout', 'firstimpression', 'focuspunch', 'futuresight',
	'hiddenpower', 'lastresort', 'shelltrap', 'skydrop', 'snore', 'spitup', 'steelroller', 'synchronoise', 'upperhand',
]);

/** Recovery, setup, hazards and status. */
const COMMON_STATUS = new Set([
	'recover', 'roost', 'slackoff', 'softboiled', 'milkdrink', 'moonlight', 'morningsun', 'synthesis', 'shoreup', 'strengthsap', 'wish',
	'swordsdance', 'nastyplot', 'dragondance', 'calmmind', 'bulkup', 'irondefense', 'quiverdance', 'shellsmash', 'agility',
	'stealthrock', 'spikes', 'toxicspikes', 'stickyweb',
	'toxic', 'willowisp', 'thunderwave', 'spore', 'sleeppowder', 'yawn', 'leechseed',
]);

const toID = text => ('' + text).toLowerCase().replace(/[^a-z0-9]+/g, '');
const stats = value => ({hp: value, atk: value, def: value, spa: value, spd: value, spe: value});
const pick = (list, random) => list[Math.floor(random() * list.length)];
const strength = move => move.basePower * (move.accuracy === true ? 100 : move.accuracy);

/** More sets than this for one species only cost time. */
const MOST_SETS = 100;

module.exports = Dex => {
	const cache = new Map();
	let fullyEvolved = null;

	/** Everything the species, its pre-evolutions and, for a form, its base species can learn. */
	function learnable(species) {
		const moves = new Set();
		const seen = new Set();
		const visit = s => {
			if (!s.exists || seen.has(s.id)) return;
			seen.add(s.id);
			const {learnset} = Dex.species.getLearnsetData(s.id);
			for (const id in learnset) moves.add(id);
			if (s.prevo) visit(Dex.species.get(s.prevo));
			// Forms like Rotom-Wash list only the moves their base species lacks.
			if (!learnset || s.changesFrom) visit(Dex.species.get(s.changesFrom || s.baseSpecies));
		};
		visit(species);
		return [...moves];
	}

	function facts(id) {
		let found = cache.get(id);
		if (found) return found;
		const species = Dex.species.get(id);
		const pool = learnable(species);
		const better = species.baseStats.atk >= species.baseStats.spa ? 'Physical' : 'Special';
		// The strongest attack of each type, preferring the better attacking stat.
		const best = new Map();
		const rank = move => (move.category === better ? 1e6 : 0) + strength(move);
		for (const move of pool.map(m => Dex.moves.get(m))) {
			if (move.category === 'Status' || !move.basePower || move.ohko || move.selfdestruct || move.isZ || move.isMax) continue;
			if (move.flags.charge || move.flags.recharge || SITUATIONAL.has(move.id)) continue;
			if (!best.has(move.type) || rank(move) > rank(best.get(move.type))) best.set(move.type, move);
		}
		found = {
			species, pool,
			abilities: [...new Set(Object.values(species.abilities).map(toID))],
			stab: species.types.filter(t => best.has(t)).map(t => best.get(t)),
			coverage: [...best.values()]
				.filter(m => !species.types.includes(m.type) && m.category === better && strength(m) >= 6000),
			status: pool.filter(m => COMMON_STATUS.has(m)),
		};
		cache.set(id, found);
		return found;
	}

	function guessMoves({pool, stab, coverage, status}, revealed, random) {
		const moves = [...revealed];
		const covered = new Set(moves.map(m => Dex.moves.get(m)).filter(m => m.category !== 'Status').map(m => m.type));
		const add = move => {
			moves.push(move.id);
			covered.add(move.type);
		};
		for (const move of stab) {
			if (moves.length < 4 && !covered.has(move.type)) add(move);
		}
		while (moves.length < 4) {
			const attacks = coverage.filter(m => !covered.has(m.type));
			const others = status.filter(m => !moves.includes(m));
			if (others.length && (random() < 0.35 || !attacks.length)) moves.push(pick(others, random));
			else if (attacks.length) add(pick(attacks, random));
			else break;
		}
		// Ditto, Unown and the like have nothing that counts as a normal move.
		if (!moves.length && pool.length) moves.push(pick(pool, random));
		return moves;
	}

	/** Draws from a list in proportion to a weight. */
	function draw(list, weight, random) {
		const weights = list.map(weight);
		let left = random() * weights.reduce((a, b) => a + b, 0);
		return list.find((_, i) => (left -= weights[i]) < 0) || list[list.length - 1];
	}

	/** Hidden Power is announced without its type. */
	const shownAs = move => move.startsWith('hiddenpower') ? 'hiddenpower' : move;

	/** How well a real set explains what is known: each thing it gets wrong makes it far less likely. */
	const fit = (set, {moves = [], ability, item, clues}) => (clues && clues.odds && clues.odds.has(set) ? clues.odds.get(set) : 1) *
		(clues && !item && clues.not.includes(set.item) ? 0.05 : 1) * 0.05 ** (moves.filter(m => !set.moves.map(shownAs).includes(m)).length +
		(ability !== undefined && set.ability !== ability) + (item ? set.item !== item : 0));

	/**
	 * Picks a real team the opponent might be using. Every Pokemon in common makes a team likelier.
	 * With `style` only teams of that style count, which no player could be sure of.
	 */
	function imagine(pool, style, seen, random, plain = 0) {
		const teams = style ? pool.filter(t => t.style === style) : pool;
		const weights = new Map();
		for (const mon of seen) {
			for (const [t, set] of lookUp(pool).teams.get(mon.species) || []) weights.set(t, (weights.get(t) || 1) * (1 + 20 * fit(set, mon)));
		}
		const team = draw(teams, t => weights.get(t) || 1, random);
		const met = new Set(seen.map(mon => mon.species));
		const raw = random() < chanceUntrained(pool, seen, plain);
		return {pool, team, raw, spare: team.sets.filter(s => !met.has(s.species)).map(s => raw ? untrained(s) : s)};
	}

	/**
	 * How likely it is that this opponent doesn't train its Pokemon, starting from `prior`. Whoever leaves
	 * one untrained probably leaves them all, so what is learned from one counts for the whole team.
	 */
	function chanceUntrained(pool, seen, prior) {
		let odds = prior / (1 - prior);
		for (const mon of seen) {
			const sets = mon.clues && mon.clues.odds ? setsFor(pool, mon.species) : [];
			const total = raw => sets.filter(s => !!s.untrained === raw).reduce((sum, s) => sum + fit(s, mon), 0);
			if (sets.length) odds *= total(true) / total(false);
		}
		return odds === Infinity ? 1 : odds / (1 + odds);
	}

	const index = new WeakMap();
	/** For each species, its sets and the teams with it. Worked out once per pool. */
	function lookUp(pool) {
		if (!index.has(pool)) {
			const pairs = pool.flatMap(t => t.sets.map(set => [t, set]));
			const teams = Map.groupBy(pairs, ([, set]) => set.species);
			index.set(pool, {teams, sets: new Map([...teams].map(([id, list]) => {
				const sets = list.map(([, set]) => set).slice(0, MOST_SETS);
				return [id, [...sets, ...sets.map(untrained)]];
			}))});
		}
		return index.get(pool);
	}
	/** The same set on a Pokemon that nobody trained for the job: effort spread evenly and a neutral nature. */
	const even = new Map();
	function untrained(set) {
		if (!even.has(set)) even.set(set, {...set, nature: 'Serious', evs: stats(84), untrained: true});
		return even.get(set);
	}

	/** Every real set for a species, up to a limit, and then the untrained version of each. */
	const setsFor = (pool, id) => lookUp(pool).sets.get(id) || [];

	/** A real set for this species that fits what is known, preferably from the imagined team. */
	function recall({pool, team, raw}, id, known, random) {
		const own = team.sets.find(s => s.species === id);
		const sets = setsFor(pool, id).filter(s => !!s.untrained === raw);
		return sets.length ? draw(sets, s => (s === own || own && s === untrained(own) ? sets.length : 1) * fit(s, known), random) : null;
	}

	function guessSet({species: id, level, gender, moves: revealed, ability, item, clues}, random, imagined, unseen) {
		const real = imagined && (unseen ? imagined.spare.splice(Math.floor(random() * imagined.spare.length), 1)[0] :
			recall(imagined, id, {moves: revealed, ability, item, clues}, random));
		if (real) {
			const shown = real.moves.filter(m => revealed.includes(shownAs(m)));
			const others = revealed.filter(m => !real.moves.map(shownAs).includes(m));
			const moves = [...new Set([...shown, ...others, ...real.moves])].slice(0, Math.max(4, revealed.length));
			return withPp({
				...real, evs: {...real.evs}, ivs: {...real.ivs}, name: Dex.species.get(real.species).name, level, moves,
				gender: gender !== undefined ? gender : real.gender, ability: ability !== undefined ? ability : real.ability, item: item !== undefined ? item : real.item,
			});
		}
		const known = facts(id);
		const {species} = known;
		const set = {
			name: species.name, species: id, level,
			gender: gender !== undefined ? gender : species.gender || pick(['M', 'F'], random),
			ability: ability !== undefined ? ability : pick(known.abilities, random),
			item: item !== undefined ? item : toID(species.requiredItem || pick(['leftovers', 'lifeorb'], random)),
			nature: 'Serious', evs: stats(84), ivs: stats(31),
		};
		set.moves = guessMoves(known, revealed, random);
		return withPp(set);
	}

	function withPp(set) {
		set.movesInfo = set.moves.map(m => {
			const move = Dex.moves.get(m);
			const pp = move.noPPBoosts ? move.pp : Math.floor(move.pp * 8 / 5);
			return {pp, maxPp: pp};
		});
		return set;
	}

	/** A real, fully evolved species in a form it can be sent out in. */
	const plausible = s => s.exists && s.num > 0 && (!s.isNonstandard || s.isNonstandard === 'Past') &&
		!s.evos.length && !s.battleOnly && !s.isMega && !s.isPrimal && !/Mega|Gmax|Totem|Eternamax/.test(s.forme) &&
		learnable(s).length > 0;

	function randomSpecies(random) {
		fullyEvolved = fullyEvolved || Dex.species.all().filter(plausible).map(s => s.id);
		return pick(fullyEvolved, random);
	}

	return {guessSet, randomSpecies, imagine, setsFor};
};
