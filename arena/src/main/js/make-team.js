'use strict';
/* Teams to battle with: random ones from Showdown's generator, or community ones that teams.js downloaded. */
const fs = require('fs');
const path = require('path');

const FILE = path.join(__dirname, '../../../teams/teams.json');

module.exports = root => {
	const {Dex} = require(path.join(root, 'sim/dex'));
	const {Teams} = require(path.join(root, 'sim/teams'));
	const {PRNG} = require(path.join(root, 'sim/prng'));
	const splits = {};

	/** Every community team in a split: pool, dev or final. */
	function community(split) {
		if (!fs.existsSync(FILE)) throw new Error('No community teams yet. Run: node arena/src/main/js/teams.js arena/build/showdown arena/teams/teams.json');
		return splits[split] = splits[split] || JSON.parse(fs.readFileSync(FILE, 'utf8')).filter(t => t.split === split);
	}

	/** Picks a style first and then a team, so that common styles don't crowd out the rest. */
	function pick(seed, split) {
		const prng = new PRNG(seed);
		const style = prng.sample([...new Set(community(split).map(t => t.style))].sort());
		const {sets} = prng.sample(community(split).filter(t => t.style === style));
		return {style, sets: structuredClone(sets).map(s => ({...s, name: Dex.species.get(s.species).name}))};
	}

	/** A random team, or one from a split of the community teams. Its `style` is blank if random. */
	function makeTeam(seed, prefix, split) {
		const {style, sets} = split ? pick(seed, split) : {style: '', sets: Teams.getGenerator('gen9randombattle', seed).getTeam()};
		sets.forEach((set, i) => {
			set.uuid = prefix + i;
			// Cobblemon tracks PP per Pokemon, so its engine needs it spelled out.
			set.movesInfo = set.moves.map(id => {
				const move = Dex.moves.get(id);
				const pp = move.noPPBoosts ? move.pp : Math.floor(move.pp * 8 / 5);
				return {pp, maxPp: pp};
			});
		});
		return Object.assign(sets, {style});
	}

	const sources = {};
	/** Teams a bot may learn from: the sample teams' pool, ones made from usage statistics (see stats.js), or both. */
	function pool(source = 'samples') {
		const stats = () => {
			const file = path.join(path.dirname(FILE), 'stats.json');
			if (!fs.existsSync(file)) throw new Error('No usage statistics yet. Run: node arena/src/main/js/stats.js arena/build/showdown arena/teams/stats.json');
			return JSON.parse(fs.readFileSync(file, 'utf8'));
		};
		return sources[source] = sources[source] || {samples: () => community('pool'), stats, both: () => [...community('pool'), ...stats()]}[source]();
	}

	return {makeTeam, community, pool};
};
