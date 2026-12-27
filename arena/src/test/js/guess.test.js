'use strict';
// Run: SHOWDOWN=$PWD/arena/build/showdown node --test arena/src/test/js/guess.test.js
const test = require('node:test');
const assert = require('node:assert');
const path = require('path');
const root = path.resolve(process.env.SHOWDOWN);
const {Battle} = require(path.join(root, 'sim/battle'));
const {Dex} = require(path.join(root, 'sim/dex'));
const {guessSet, randomSpecies} = require('../../main/js/guess')(Dex);

const FORMAT = {
	mod: 'cobblemon', gameType: 'singles', gen: 9, effectType: 'Format',
	ruleset: ['Obtainable', '+Past', '+Unobtainable'],
};

/** A small seeded generator, so failures repeat. */
function seeded(seed) {
	return () => (seed = (seed * 48271) % 2147483647) / 2147483647;
}

const unknown = species => ({species, level: 80, moves: []});

test('keeps what has been revealed', () => {
	const set = guessSet({...unknown('garchomp'), gender: 'F', moves: ['stealthrock', 'firefang'], ability: 'roughskin', item: ''}, seeded(1));
	assert.deepStrictEqual(set.moves.slice(0, 2), ['stealthrock', 'firefang']);
	assert.strictEqual(set.ability, 'roughskin');
	assert.strictEqual(set.item, '');
	assert.strictEqual(set.gender, 'F');
	assert.strictEqual(set.moves.length, 4);
	assert.strictEqual(set.movesInfo.length, 4);
});

test('garchomp has an attack of each of its types', () => {
	for (let seed = 1; seed <= 20; seed++) {
		const types = guessSet(unknown('garchomp'), seeded(seed)).moves.map(id => Dex.moves.get(id))
			.filter(m => m.category !== 'Status').map(m => m.type);
		assert.ok(types.includes('Dragon') && types.includes('Ground'), types.join());
	}
});

test('the same random numbers give the same set', () => {
	assert.deepStrictEqual(guessSet(unknown('rotomwash'), seeded(5)), guessSet(unknown('rotomwash'), seeded(5)));
});

test('random species give sets a battle can start with', () => {
	const random = seeded(7);
	const guess = uuid => ({...guessSet(unknown(randomSpecies(random)), random), uuid});
	for (let i = 0; i < 150; i++) {
		const sets = [guess('a'), guess('b')];
		for (const set of sets) {
			assert.ok(set.moves.length >= 1 && set.moves.length <= 4, set.species);
			assert.strictEqual(new Set(set.moves).size, set.moves.length, set.species);
		}
		const battle = new Battle({
			format: FORMAT, seed: [i, 3, 0, 0],
			p1: {name: 'p1', team: [sets[0]]}, p2: {name: 'p2', team: [sets[1]]},
		});
		for (const side of battle.sides) assert.ok(side.pokemon[0].moveSlots.length >= 1);
	}
});
