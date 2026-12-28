'use strict';
/*
 * Packs the teams from stats.js into the one small file the brain ships with.
 * Usage: node export-teams.js <showdown dir> <stats.json> <output file>
 *
 * Gzipped text. "set" lines hold one set each, and "team" lines list sets by number, from 0.
 * Species the statistics don't cover get hand-written guesses, which belong to no team.
 */
const fs = require('fs');
const path = require('path');
const zlib = require('zlib');
const {Dex} = require(path.join(path.resolve(process.argv[2]), 'sim/dex'));
const guesser = require('./guess')(Dex);

const STATS = ['hp', 'atk', 'def', 'spa', 'spd', 'spe'];
const GUESSES = 4;

const sets = [];
function add(set) {
	const {plus = '', minus = ''} = Dex.natures.get(set.nature);
	const spread = values => STATS.map(s => values[s]).join(',');
	const ivs = spread(set.ivs);
	const line = ['set', set.species, set.ability, set.item, [...new Set(set.moves)].join(','), plus, minus, spread(set.evs), ivs === '31,31,31,31,31,31' ? '' : ivs, set.gender].join('\t');
	return sets.push(line) - 1;
}

const pool = JSON.parse(fs.readFileSync(process.argv[3], 'utf8'));
const teams = pool.map(t => 'team\t' + t.sets.map(add).join(','));

let state = 1;
const random = () => (state = state * 48271 % 2147483647) / 2147483647;
const covered = new Set(pool.flatMap(t => t.sets.map(s => s.species)));
for (const s of Dex.species.all()) {
	if (!s.exists || s.num <= 0 || s.battleOnly || s.isMega || s.isNonstandard === 'CAP' || covered.has(s.id)) continue;
	for (let i = 0; i < GUESSES; i++) {
		const set = guesser.guessSet({species: s.id, level: 100, moves: []}, random);
		if (set.moves.length) add(set);
	}
}
fs.writeFileSync(process.argv[4], zlib.gzipSync([...sets, ...teams].join('\n') + '\n', {level: 9}));
console.log(`${sets.length} sets, ${teams.length} teams, ${fs.statSync(process.argv[4]).size} bytes`);
