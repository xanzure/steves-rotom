'use strict';
/*
 * Makes up believable teams from Smogon's usage statistics, for the bot to learn from.
 * Usage: node stats.js <showdown dir> <output file>
 *
 * Unlike the sample teams, the statistics are in the public domain. They only say how
 * often each thing is used on its own, so a set is put together so that its parts agree:
 * no status moves with a Choice item, and training that suits the attacks.
 * They come from https://github.com/pkmn/smogon.
 */
const fs = require('fs');
const path = require('path');

const SOURCE = 'https://pkmn.github.io/smogon/data/stats/';
const FORMATS = [5, 6, 7, 8, 9].flatMap(gen => ['ou', 'uu', 'ru', 'nu', 'pu', 'zu', 'monotype', 'nationaldex', 'nationaldexuu', 'nationaldexru'].map(tier => `gen${gen}${tier}`));
const TEAMS_PER_FORMAT = 110;
/** Rarer Pokemon get teams of their own until they have this many sets. */
const SETS_PER_SPECIES = 8;
const STATS = ['hp', 'atk', 'def', 'spa', 'spd', 'spe'];

module.exports = (Dex, random) => {
	const {clean, style, pace} = require('./teams')(Dex);

	/** Draws a key from {name: weight}. */
	function draw(weights, adjust = () => 1) {
		const all = Object.entries(weights).map(([name, w]) => [name, w * adjust(name)]).filter(([, w]) => w > 0);
		let left = random() * all.reduce((sum, [, w]) => sum + w, 0);
		const found = all.find(([, w]) => (left -= w) < 0) || all[all.length - 1];
		return found && found[0];
	}

	function makeSet(name, stats) {
		const item = draw(stats.items) || '';
		const choice = item.startsWith('Choice');
		const wanted = {'Choice Band': 'Physical', 'Choice Specs': 'Special'}[item];
		const moves = [];
		while (moves.length < 4) {
			const move = draw(stats.moves, id => {
				const move = Dex.moves.get(id);
				if (!move.exists || moves.includes(id)) return 0;
				const share = Math.min(stats.moves[id], 0.99);
				// A move nearly every set has must come up nearly every time, not just four times as often as the rest.
				let odds = 1 / (1.02 - share);
				if (move.category === 'Status') odds *= item === 'Assault Vest' ? 0 : choice && !['trick', 'switcheroo'].includes(move.id) ? 0.03 : 1;
				else if (wanted && move.category !== wanted) odds *= 0.1;
				return odds;
			});
			if (!move || moves.includes(move)) break;
			moves.push(move);
		}
		const used = moves.map(m => Dex.moves.get(m)).filter(m => m.category !== 'Status' && !m.damage && !m.overrideOffensiveStat && !m.overrideOffensivePokemon);
		const physical = used.filter(m => m.category === 'Physical').length;
		const special = used.length - physical;
		const spread = draw(stats.spreads, text => {
			const [nature, evs] = parse(text);
			let odds = 1;
			if (evs.atk >= 100 && physical < special || evs.atk >= 100 && !physical) odds *= 0.03;
			if (evs.spa >= 100 && special < physical || evs.spa >= 100 && !special) odds *= 0.03;
			if (nature.minus === 'atk' && physical > special) odds *= 0.03;
			if (nature.minus === 'spa' && special > physical) odds *= 0.03;
			if (wanted && evs[wanted === 'Physical' ? 'atk' : 'spa'] < 100) odds *= 0.1;
			return odds;
		});
		if (!spread || !moves.length) return null;
		const [nature, evs] = parse(spread);
		return clean({species: name, item: item === 'Nothing' ? '' : item, ability: draw(stats.abilities) || '', moves, nature: nature.name, evs});
	}

	function parse(text) {
		const [nature, evs] = text.split(':');
		return [Dex.natures.get(nature), Object.fromEntries(evs.split('/').map((ev, i) => [STATS[i], +ev]))];
	}

	/** Six Pokemon that are often seen together, starting from one of them. */
	function makeTeam(pokemon, first) {
		const team = [first];
		while (team.length < 6) {
			const near = {};
			for (const member of team) for (const [name, share] of Object.entries(pokemon[member].teammates || {})) if (pokemon[name]) near[name] = (near[name] || 0) + share;
			const next = draw(near, name => team.some(t => Dex.species.get(t).baseSpecies === Dex.species.get(name).baseSpecies) ? 0 : 1);
			if (!next || team.includes(next)) break;
			team.push(next);
		}
		return team.map(name => makeSet(name, pokemon[name])).filter(Boolean);
	}

	/** Teams for one format's statistics, and enough extra ones for the Pokemon not in `counts` often enough. */
	function teams(pokemon, counts) {
		pokemon = Object.fromEntries(Object.entries(pokemon).filter(([name, stats]) => {
			const species = Dex.species.get(name);
			return species.exists && !species.isMega && Object.keys(stats.moves).length && Object.keys(stats.spreads).length;
		}));
		const usage = Object.fromEntries(Object.entries(pokemon).map(([name, stats]) => [name, stats.usage.weighted]));
		const made = [];
		const add = first => {
			const sets = makeTeam(pokemon, first);
			for (const set of sets) counts[set.species] = (counts[set.species] || 0) + 1;
			made.push({style: style(sets), pace: pace(sets), sets});
		};
		for (let i = 0; i < TEAMS_PER_FORMAT; i++) add(draw(usage));
		for (const name of Object.keys(pokemon)) for (let i = 0; i < 3 && (counts[Dex.species.get(name).id] || 0) < SETS_PER_SPECIES; i++) add(name);
		return made;
	}

	return {teams, makeSet};
};

async function main(root, target) {
	const Dex = require(path.join(root, 'sim/dex')).Dex.mod('cobblemon');
	const {PRNG} = require(path.join(root, 'sim/prng'));
	const prng = new PRNG([1, 2, 3, 4]);
	const {teams} = module.exports(Dex, () => prng.next());
	const counts = {};
	const all = [];
	for (const format of FORMATS) {
		const reply = await fetch(SOURCE + format + '.json');
		if (reply.ok) all.push(...teams((await reply.json()).pokemon, counts));
	}
	fs.mkdirSync(path.dirname(target), {recursive: true});
	fs.writeFileSync(target, JSON.stringify(all));
	console.log(`${all.length} teams, ${Object.keys(counts).length} species`);
}

if (require.main === module) main(path.resolve(process.argv[2]), path.resolve(process.argv[3]));
