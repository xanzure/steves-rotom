'use strict';
// Run: SHOWDOWN=$PWD/arena/build/showdown COBBLEMON_LANG=<en_us.json> node --test arena/src/test/js/cobblemon-messages.test.js
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');

const root = path.resolve(process.env.SHOWDOWN);
const {Battle} = require(path.join(root, 'sim/battle'));
const {Dex} = require(path.join(root, 'sim/dex'));
const {PRNG} = require(path.join(root, 'sim/prng'));
const {legal} = require('../../main/js/dump');
const {makeTeam} = require('../../main/js/make-team')(root);
const translator = require('../../main/js/cobblemon-messages')(Dex);

/** Keys that Cobblemon builds but its language file lacks, so the game shows them raw. */
const MISSING = new Set([
	// Ability and item activations with no wording of their own.
	...[
		'aftermath', 'battlebond', 'cudchew', 'dancer', 'emergencyexit', 'hadronengine', 'hydration', 'ironbarbs', 'orichalcumpulse',
		'protectivepads', 'quarkdrive', 'quickdraw', 'roughskin', 'stickyhold', 'supremeoverlord', 'terashell', 'terashift', 'zerotohero',
	].map(id => 'battle.activate.' + id),
	// The engine adds the boosted stat to the name.
	...['atk', 'def', 'spa', 'spd', 'spe'].flatMap(stat => ['battle.start.protosynthesis' + stat, 'battle.start.quarkdrive' + stat]),
	// The file has ".temporary.ended" while the code asks for ".temporary.end".
	'battle.formechange.default.temporary.end',
	// Simply never written.
	'battle.end.magmastorm', 'battle.end.quarkdrive', 'battle.end.slowstart', 'battle.start.slowstart', 'battle.enditem.throatspray',
	'battle.damage.gulpmissile', 'battle.damage.supercellslam', 'battle.heal.icebody',
]);

const mon = (id, ours) => ({id, mon: id, ours});
const word = id => ({id, mon: null, ours: null});
const trainer = ours => ({id: '', mon: null, ours});
const m = (key, ...args) => ({key, args});

test('hand-checked lines', () => {
	const {translate} = translator;
	const check = (line, expected, viewer = 'p1') => assert.deepStrictEqual(translate(line, viewer), expected, line);

	check('|-weather|RainDance|[from] ability: Drizzle|[of] p1a: a0',
		[m('battle.ability.generic', mon('a0', true), word('drizzle')), m('battle.weather.raindance.start')]);
	check('|-weather|RainDance|[upkeep]', [m('battle.weather.raindance.upkeep')]);
	check('|-weather|none', [m('battle.weather.raindance.end')]);
	check('|-sidestart|p2: p2|move: Stealth Rock', [m('battle.sidestart.opponent.stealthrock')]);
	check('|-sidestart|p2: p2|move: Stealth Rock', [m('battle.sidestart.ally.stealthrock')], 'p2');
	check('|-fieldstart|move: Electric Terrain', [m('battle.fieldstart.electricterrain', word('unknown'))]);
	check('|-heal|p2a: b0|90/100|[from] item: Leftovers', [m('battle.heal.leftovers', mon('b0', false), word('leftovers'))]);
	check('|-enditem|p2a: b0|Air Balloon', [m('battle.enditem.airballoon', mon('b0', false))]);
	check('|-enditem|p2a: b0|Sitrus Berry|[eat]', [m('battle.item.eat', mon('b0', false), word('sitrusberry'))]);
	check('|-ability|p1a: a0|Pressure', [m('battle.ability.generic', mon('a0', true), word('pressure'))]);
	check('|-status|p1a: a0|tox', [m('status.poisonbadly.apply', mon('a0', true))]);
	check('|-damage|p1a: a0|80/100 tox|[from] psn', [m('status.poison.hurt', mon('a0', true))]);
	check('|-start|p1a: a0|Substitute', [m('battle.start.substitute', mon('a0', true), word('unkown'))]);
	check('|-end|p1a: a0|Substitute', [m('battle.end.substitute', mon('a0', true))]);

	check('|switch|p1a: a0|Garchomp, L77|100/100', [m('battle.switch.self', mon('a0', true))]);
	check('|switch|p1a: a0|Garchomp, L77|100/100', [m('battle.switch.other', trainer(false), mon('a0', false))], 'p2');
	check('|switch|p1a: a1|Pikachu, L90|100/100',
		[m('battle.withdraw.self', mon('a0', true)), m('battle.switch.self', mon('a1', true))]);
	check('|switch|p1a: a1|Pikachu, L90|100/100', [
		m('battle.withdraw.other', trainer(false), mon('a0', false)), m('battle.switch.other', trainer(false), mon('a1', false)),
	], 'p2');

	check('|move|p1a: a1|Thunderbolt|p2a: b0', [m('battle.used_move_on', mon('a1', true), word('thunderbolt'), mon('b0', false))]);
	check('|move|p1a: a1|Protect|p1a: a1', [m('battle.used_move', mon('a1', true), word('protect'))]);
	check('|cant|p2a: b0|par', [m('status.paralysis.is', mon('b0', false))]);
	check('|cant|p2a: b0|flinch', [m('battle.cant.flinch', mon('b0', false), word('unrecognizednull'))]);
	check('|-crit|p2a: b0', [m('battle.crit')]);
	check('|faint|p2a: b0', [m('battle.fainted', mon('b0', false))]);
	check('|move|p1a: a1|Thunderbolt|p2a: b0', [m('battle.used_move', mon('a1', true), word('thunderbolt'))]);
});

/** A whole battle of random choices, as its protocol log. */
function play(seed) {
	const rng = new PRNG([seed, 1, 11, 3]);
	const battle = new Battle({
		format: {mod: 'cobblemon', gameType: 'singles', gen: 9, effectType: 'Format', ruleset: ['Obtainable', '+Past', '+Unobtainable']},
		seed: [seed, 3, 0, 0],
		p1: {name: 'p1', team: makeTeam([seed, 1, 0, 0], 'a')}, p2: {name: 'p2', team: makeTeam([seed, 2, 0, 0], 'b')},
	});
	for (let step = 0; step < 300 && !battle.ended; step++) {
		if (battle.allChoicesDone()) battle.commitDecisions();
		for (const side of battle.sides) {
			if (side.isChoiceDone()) continue;
			const options = legal(side);
			// Attack more often than switch, so that battles look like battles.
			const moves = options.filter(o => o[0].startsWith('move'));
			const pick = options.length && rng.sample(moves.length && rng.randomChance(5, 6) ? moves : options);
			if (!pick || !side.choose(pick[0])) {
				side.clearChoice();
				side.autoChoose();
			}
		}
		if (battle.allChoicesDone()) battle.commitDecisions();
	}
	return battle.log;
}

const file = process.env.COBBLEMON_LANG;
test('every key of random battles is in the language file', {skip: !file && 'COBBLEMON_LANG is unset'}, () => {
	const lang = JSON.parse(fs.readFileSync(file, 'utf8'));
	const unknown = new Map();
	let count = 0;
	for (let seed = 1; seed <= 60; seed++) {
		const log = play(seed);
		for (const viewer of ['p1', 'p2']) {
			const {translate} = require('../../main/js/cobblemon-messages')(Dex);
			for (let i = 0; i < log.length; i++) {
				let line = log[i];
				if (line.startsWith('|split|')) {
					// The exact version for its owner comes first, then the one for everyone else.
					line = log[i + (line === '|split|' + viewer ? 1 : 2)];
					i += 2;
				}
				for (const {key, args} of translate(line, viewer)) {
					count++;
					assert.ok(args.every(a => a && typeof a.id === 'string'), line);
					if (!('cobblemon.' + key in lang) && !MISSING.has(key)) unknown.set(key, line);
				}
			}
		}
	}
	assert.ok(count > 5000, `only ${count} messages`);
	assert.deepStrictEqual(Object.fromEntries(unknown), {});
});
