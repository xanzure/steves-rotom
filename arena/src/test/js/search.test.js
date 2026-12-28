'use strict';
const test = require('node:test');
const assert = require('node:assert');
const path = require('path');
const root = path.resolve(process.env.SHOWDOWN);
const {Battle} = require(path.join(root, 'sim/battle'));
const {Dex} = require(path.join(root, 'sim/dex'));
const {State} = require(path.join(root, 'sim/state'));
const {search, guesses, copy} = require('../../main/js/search')(root);

const FORMAT = {mod: 'cobblemon', gameType: 'singles', gen: 9, effectType: 'Format', ruleset: ['Obtainable', '+Past', '+Unobtainable']};
const OPTIONS = {iterations: 60, depth: 2, mode: 'guess', seed: 5};

const mon = (uuid, species, moves, extra = {}) => ({
	uuid, species, name: species, level: 80, gender: 'M', nature: 'Serious', ability: 'pressure', item: 'leftovers', moves,
	movesInfo: moves.map(id => ({pp: Dex.moves.get(id).pp, maxPp: Dex.moves.get(id).pp})), ...extra,
});
const OURS = [mon('a0', 'garchomp', ['earthquake', 'dragonclaw', 'swordsdance', 'uturn']), mon('a1', 'corviknight', ['bravebird', 'roost', 'bodypress'])];

function battle(theirs, ours = OURS) {
	return new Battle({format: FORMAT, seed: [1, 2, 3, 4], p1: {name: 'p1', team: structuredClone(ours)}, p2: {name: 'p2', team: structuredClone(theirs)}});
}

// Two opponents that look the same on turn 1: only the lead's species, level and gender are on screen.
const THEIRS = [mon('b0', 'gyarados', ['waterfall', 'icefang']), mon('b1', 'blissey', ['softboiled', 'seismictoss'])];
const HIDDEN = [
	mon('b0', 'gyarados', ['thunder', 'hydropump'], {item: 'choicescarf', ability: 'moldbreaker', nature: 'Timid', evs: {spa: 252, spe: 252}}),
	mon('b1', 'kyogre', ['surf', 'icebeam'], {level: 100, item: 'choicespecs'}),
];
const KNOWN = {b0: {seen: true}};

test('nothing the opponent hides changes the choice', () => {
	for (let seed = 1; seed <= 5; seed++) {
		const [a, b] = [THEIRS, HIDDEN].map(team => search(battle(team), 'p1', KNOWN, {...OPTIONS, seed}));
		assert.strictEqual(a, b);
	}
});

test('the guesses given to the Kotlin search hold nothing hidden', () => {
	const [a, b] = [THEIRS, HIDDEN].map(team => guesses(battle(team), 'p1', KNOWN, {count: 8, mode: 'guess', seed: 5}));
	assert.deepStrictEqual(a, b);
	const [c, d] = [THEIRS, HIDDEN].map(team => guesses(battle(team), 'p1', KNOWN, {count: 1, mode: 'cheat', seed: 5}));
	assert.notDeepStrictEqual(c, d);
});

test('guesses learned from real teams hold nothing hidden, and fit what was seen', () => {
	const set = (species, moves) => ({...mon('', species, moves), evs: {hp: 252}, ivs: {hp: 31}});
	const pool = [
		{style: 'rain', sets: [set('gyarados', ['waterfall', 'dragondance']), set('pelipper', ['hurricane', 'roost'])]},
		{style: 'stall', sets: [set('toxapex', ['recover', 'toxic']), set('blissey', ['softboiled'])]},
	];
	const real = team => guesses(battle(team), 'p1', KNOWN, {count: 30, mode: 'real', seed: 5, pool});
	assert.deepStrictEqual(real(THEIRS), real(HIDDEN));
	const hidden = real(THEIRS).map(state => state.sides[1].mons[1].species);
	assert.ok(hidden.filter(s => s === 'pelipper').length > 20, 'a team with the same Gyarados should be the usual guess: ' + hidden);
});

test('clues change the guesses, and still nothing hidden gets in', () => {
	const set = (item, moves) => ({...mon('', 'gyarados', moves), item, evs: {hp: 252}, ivs: {hp: 31}});
	const pool = [{style: 'rain', sets: [set('leftovers', ['waterfall'])]}, {style: 'rain', sets: [set('choiceband', ['waterfall'])]}, {style: 'sun', sets: [set('lifeorb', ['waterfall'])]}];
	const items = (team, facts, odds) => guesses(battle(team), 'p1', {b0: {seen: true, ...facts}}, {count: 40, mode: 'real-clues', seed: 5, pool, odds: {b0: {species: 'gyarados', odds}}})
		.map(state => state.sides[1].mons[0].item);
	assert.deepStrictEqual(items(THEIRS, {not: ['leftovers']}, [1, 1, 1]), items(HIDDEN, {not: ['leftovers']}, [1, 1, 1]));
	const count = (list, item) => list.filter(i => i === item).length;
	assert.ok(count(items(THEIRS, {not: ['leftovers']}, [1, 1, 1]), 'leftovers') < 5, 'no Leftovers healing was seen');
	assert.ok(count(items(THEIRS, {}, [0.001, 0.001, 1]), 'lifeorb') > 35, 'only the Life Orb set fits the damage');
});

test('one Pokemon that looks untrained makes the whole team look untrained', () => {
	const set = (species, extra = {}) => ({...mon('', species, ['protect']), evs: {hp: 252, atk: 252, def: 0, spa: 0, spd: 4, spe: 0}, ivs: {hp: 31, atk: 31, def: 31, spa: 31, spd: 31, spe: 31}, ...extra});
	const pool = [{style: '', sets: [set('gyarados'), set('blissey')]}];
	// One real set, so the odds are for that and then for its untrained version.
	const defence = odds => guesses(battle(THEIRS), 'p1', KNOWN, {count: 30, mode: 'real-clues', seed: 5, pool, plain: 0.5, odds: {b0: {species: 'gyarados', odds}}})
		.map(state => state.sides[1].mons.find(m => m.id === 'b1').baseStats.def);
	const [trained, untrained] = [defence([1, 0.001]), defence([0.001, 1])];
	assert.strictEqual(new Set(trained).size, 1);
	assert.strictEqual(new Set(untrained).size, 1);
	assert.ok(untrained[0] !== trained[0]);
});

test('a choice the opponent has already made does not leak', () => {
	const [b, c] = [battle(THEIRS), battle(THEIRS)];
	b.sides[1].choose('move 1');
	c.sides[1].choose('switch 2');
	assert.strictEqual(search(b, 'p1', KNOWN, OPTIONS), search(c, 'p1', KNOWN, OPTIONS));
	assert.strictEqual(copy(JSON.parse(JSON.stringify(State.serializeBattle(b))), 'p1', KNOWN, 'guess', () => 0.5).foe.choice.actions.length, 0);
});

test('searching leaves the real battle alone', () => {
	const b = battle(THEIRS);
	const before = JSON.stringify(State.serializeBattle(b));
	search(b, 'p1', KNOWN, OPTIONS);
	assert.strictEqual(JSON.stringify(State.serializeBattle(b)), before);
});

test("copies keep Cobblemon's rules", () => {
	const b = battle(THEIRS);
	search(b, 'p1', KNOWN, OPTIONS);
	const side = copy({...JSON.parse(JSON.stringify(State.serializeBattle(b))), formatid: 'arenasearch'}, 'p1', KNOWN, 'guess', () => 0.5);
	assert.strictEqual(side.battle.dex.currentMod, 'cobblemon');
	assert.strictEqual(side.foe.active[0].species.id, 'gyarados');
});

test('takes a knockout that wins the game', () => {
	const b = battle([mon('b0', 'magcargo', ['flamethrower'])], [mon('a0', 'garchomp', ['swordsdance', 'dragonclaw', 'earthquake'])]);
	assert.strictEqual(search(b, 'p1', KNOWN, OPTIONS), 'move 3');
});
