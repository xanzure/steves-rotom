'use strict';
/*
 * Made-up situations and what guess.js answers, for the Kotlin guesser to be checked against.
 * Usage: node guess-cases.js <showdown dir> <cases> <seed>. One JSON object per line.
 * "rolls" are the random numbers used, so that both draw the same.
 */
const path = require('path');
const root = path.resolve(process.argv[2]);
const {Dex} = require(path.join(root, 'sim/dex'));
const {pool, makeTeam} = require('./make-team')(root);
const guesser = require('./guess')(Dex);

let state = +process.argv[4];
const roll = () => (state = state * 48271 % 2147483647) / 2147483647;
const ODDS = [1, 0.7, 0.3, 0.05];
for (let n = 0; n < +process.argv[3]; n++) {
	const count = 1 + Math.floor(roll() * 6);
	const seen = makeTeam([n, +process.argv[4] & 0xffff, 0, 0], 'a').slice(0, count).map(set => {
		const species = Dex.species.get(set.species).id;
		const sets = guesser.setsFor(pool('stats'), species);
		const moves = set.moves.filter(() => roll() < 0.5).map(m => m.startsWith('hiddenpower') ? 'hiddenpower' : m);
		const odds = roll() < 0.6 && sets.length ? sets.map(() => ODDS[Math.floor(roll() * 4)]) : null;
		return {
			species, moves, ability: roll() < 0.3 ? Dex.toID(set.ability) : undefined, item: roll() < 0.2 ? Dex.toID(set.item) : roll() < 0.1 ? '' : undefined,
			not: roll() < 0.5 ? ['leftovers', 'choicescarf'] : [], odds, sets,
		};
	}).filter(s => s.sets.length);
	const rolls = [];
	const random = () => { const r = roll(); rolls.push(r); return r; };
	const mons = seen.map(({sets, odds, not, ...rest}) => ({...rest, clues: {not, odds: odds && new Map(sets.map((s, i) => [s, odds[i]]))}}));
	const imagined = guesser.imagine(pool('stats'), null, mons, random, 0.5);
	const sets = mons.map(m => guesser.guessSet({...m, level: 77, gender: 'N'}, random, imagined, false));
	const hidden = imagined.spare.length ? guesser.guessSet({level: 77, moves: []}, random, imagined, true) : null;
	const out = set => set && {species: Dex.species.get(set.species).id, ability: set.ability, item: set.item, moves: set.moves, stats: spread(set)};
	process.stdout.write(JSON.stringify({seen: seen.map(({sets, ...rest}) => rest), rolls, sets: sets.map(out), hidden: out(hidden)}) + '\n');
}

function spread(set) {
	const {Battle} = spread.sim = spread.sim || require(path.join(root, 'sim/battle'));
	const battle = spread.battle = spread.battle || new Battle({format: {mod: 'cobblemon', gameType: 'singles', gen: 9, effectType: 'Format', ruleset: []}});
	const species = Dex.species.get(set.species);
	const stats = battle.spreadModify(species.baseStats, set);
	return species.maxHP ? {...stats, hp: species.maxHP} : stats;
}
