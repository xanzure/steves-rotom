'use strict';
/*
 * Fills in the parts of a Pokemon a player has not seen with a plausible guess,
 * from what anyone could look up about its species. It deliberately uses nothing
 * from the random battle generator: the arena's opponents come from there.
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

	function guessSet({species: id, level, gender, moves: revealed, ability, item}, random) {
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

	return {guessSet, randomSpecies};
};
