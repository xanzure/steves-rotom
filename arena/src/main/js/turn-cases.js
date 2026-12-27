'use strict';
/*
 * Plays random battles in the real engine and prints every decision point: the state
 * before, both choices, and the state after. The Kotlin simulator is checked against it.
 * Usage: node turn-cases.js <showdown dir> <first seed> <battles>. One JSON object per line.
 *
 * Luck is made comparable by answering every random draw of a case with the same number.
 * Anything that happens with chance p then happens exactly when that number is below p,
 * in both programs, no matter in which order they ask.
 */
const path = require('path');
const root = path.resolve(process.argv[2]);
const {Battle} = require(path.join(root, 'sim/battle'));
const {State} = require(path.join(root, 'sim/state'));
const {Dex} = require(path.join(root, 'sim/dex'));
const {Teams} = require(path.join(root, 'sim/teams'));
const {PRNG} = require(path.join(root, 'sim/prng'));
const {dump, legal} = require('./dump');

const FORMAT = {mod: 'cobblemon', gameType: 'singles', gen: 9, effectType: 'Format', ruleset: ['Obtainable', '+Past', '+Unobtainable']};
const FORMAT_ID = 'arenaturns';

function makeTeam(seed, prefix) {
	const team = Teams.getGenerator('gen9randombattle', seed).getTeam();
	team.forEach((set, i) => {
		set.uuid = prefix + i;
		set.movesInfo = set.moves.map(id => {
			const move = Dex.moves.get(id);
			const pp = move.noPPBoosts ? move.pp : Math.floor(move.pp * 8 / 5);
			return {pp, maxPp: pp};
		});
	});
	return team;
}

/** Makes every draw come out as the same fraction of its range. */
function fix(battle, u) {
	battle.prng.next = (from, to) => from === undefined ? u : to === undefined ? Math.floor(u * from) : Math.floor(u * (to - from)) + from;
	battle.prng.randomChance = (n, d) => Math.floor(u * d) < n;
	battle.prng.sample = items => items[Math.floor(u * items.length)];
	battle.prng.shuffle = () => {};
}

function play(seed) {
	const rng = new PRNG([seed & 0xffff, (seed >>> 16) + 1, 11, 3]);
	const battle = new Battle({
		format: FORMAT, seed: [seed & 0xffff, 3, 0, 0],
		p1: {name: 'p1', team: makeTeam([seed & 0xffff, 1, 0, 0], 'a')}, p2: {name: 'p2', team: makeTeam([seed & 0xffff, 2, 0, 0], 'b')},
	});
	battle.format = Object.assign(battle.format, {});
	if (!Dex.formats.rulesetCache.has(FORMAT_ID)) Dex.formats.rulesetCache.set(FORMAT_ID, battle.format);
	for (const side of battle.sides) if (side.activeRequest && side.activeRequest.teamPreview) side.autoChoose();
	if (battle.allChoicesDone()) battle.commitDecisions();
	for (let step = 0; step < 150 && !battle.ended; step++) {
		const picks = battle.sides.map(s => {
			const options = legal(s);
			if (!options.length) return null;
			// Attack more often than switch, so that battles look like battles.
			const moves = options.filter(o => o[0].startsWith('move'));
			return rng.sample(moves.length && rng.randomChance(5, 6) ? moves : options);
		});
		// Mostly ordinary luck, but often enough that every rare effect fires, or none does.
		const u = rng.randomChance(1, 4) ? rng.next(40) / 1000 + 0.0005 : (rng.next(10000) + 0.5) / 10000;
		const apply = b => b.sides.forEach((s, i) => { if (picks[i] && !s.isChoiceDone() && !s.choose(picks[i][0])) throw new Error('rejected ' + picks[i][1] + ': ' + s.choice.error); });
		let line;
		try {
			const before = dump(battle);
			const copy = State.deserializeBattle(JSON.parse(JSON.stringify({...State.serializeBattle(battle), log: [], inputLog: [], formatid: FORMAT_ID})));
			copy.getRequests(copy.requestState).forEach((request, i) => { copy.sides[i].activeRequest = request; });
			fix(copy, u);
			apply(copy);
			copy.commitDecisions();
			line = {seed, step, u, picks: picks.map(p => p && p[1]), before, after: dump(copy), log: copy.log.filter(l => l && !l.startsWith('|t:') && l !== '|').slice(0, 60)};
		} catch (e) { line = {seed, step, error: String(e && e.stack).slice(0, 400)}; }
		process.stdout.write(JSON.stringify(line) + '\n');
		try { apply(battle); } catch (e) { battle.sides.forEach(s => { if (!s.isChoiceDone()) { s.clearChoice(); s.autoChoose(); } }); }
		battle.commitDecisions();
	}
}

const first = Number(process.argv[3]), count = Number(process.argv[4]);
for (let seed = first; seed < first + count; seed++) play(seed);
