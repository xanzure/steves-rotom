'use strict';
/*
 * Downloads Smogon's community sample teams and sorts them by style, for the arena.
 * Usage: node teams.js <showdown dir> <output file>
 *
 * The teams are copyrighted by Smogon and its contributors, so they are kept on this
 * computer and never committed. They come from https://github.com/pkmn/smogon.
 *
 * A team has two traits. Its condition is the weather it is built around, if any. Its pace
 * runs from all-out offense (-6) to full stall (12). Community labels in team names agree
 * with it: the median is -4 for hyper offense, 1 for bulky offense, 3 for balance, 11 for stall.
 */
const fs = require('fs');
const path = require('path');

const SOURCE = 'https://data.pkmn.cc/teams/';
/** Singles tiers whose teams can play each other. Ubers would crush the rest. */
const TIERS = /^gen[5-9](ou|uu|ru|nu|pu|zu|nationaldex|nationaldexuu|nationaldexru)$/;
/** Only used for rain and sun, which are rare elsewhere. */
const ONE_TYPE = /^gen[5-9](nationaldex)?monotype$/;

const SETTERS = {drizzle: 'rain', drought: 'sun', sandstream: 'sand', snowwarning: 'snow'};
/** A Tyranitar alone does not make a sand team. Rain and sun setters are only ever used for the weather. */
const NEEDS_PAYOFF = {sand: ['sandrush', 'sandforce', 'sandveil'], snow: ['slushrush', 'snowcloak', 'icebody']};
const RECOVERY = new Set(['recover', 'roost', 'slackoff', 'softboiled', 'milkdrink', 'moonlight', 'morningsun', 'synthesis', 'shoreup',
	'strengthsap', 'wish', 'rest', 'painsplit', 'leechseed', 'healorder', 'junglehealing', 'lunarblessing']);

module.exports = Dex => {
	const abilities = team => team.map(set => Dex.abilities.get(set.ability).id);

	function condition(team) {
		const all = abilities(team);
		const weather = all.map(a => SETTERS[a]).find(Boolean);
		return !weather || NEEDS_PAYOFF[weather] && !all.some(a => NEEDS_PAYOFF[weather].includes(a)) ? null : weather;
	}

	/** One point per Pokemon that heals and per one trained for HP, minus one per trained attacker. */
	function pace(team) {
		let total = 0;
		for (const {evs = {}, moves} of team) {
			if (moves.some(m => RECOVERY.has(Dex.moves.get(m).id))) total++;
			if ((evs.hp || 0) >= 200) total++;
			if (Math.max(evs.atk || 0, evs.spa || 0) >= 200) total--;
		}
		return total;
	}

	/** The group a team is reported under. */
	function style(team) {
		const p = pace(team);
		return condition(team) || (p <= -3 ? 'hyperoffense' : p <= 1 ? 'bulkyoffense' : p <= 6 ? 'balance' : 'stall');
	}

	/** A set the arena can use. Mega Stones and Z-Crystals do nothing here, so they are swapped for a normal item. */
	function clean({species, name, item, ability, moves, nature, evs, ivs, gender}) {
		const held = Dex.items.get(item || '');
		const useless = held.megaStone || held.zMove;
		return {
			species: Dex.species.get(species || name).id, ability: Dex.abilities.get(ability).id,
			item: useless ? (evs && evs.hp >= 200 ? 'leftovers' : 'lifeorb') : held.id,
			moves: moves.map(m => Dex.moves.get(m).id), nature: nature || 'Serious',
			evs: {hp: 0, atk: 0, def: 0, spa: 0, spd: 0, spe: 0, ...evs}, ivs: {hp: 31, atk: 31, def: 31, spa: 31, spd: 31, spe: 31, ...ivs},
			gender: gender || Dex.species.get(species || name).gender || 'M', level: 100,
		};
	}

	const usable = team => team.length === 6 && team.every(set =>
		Dex.species.get(set.species || set.name).exists && Dex.abilities.get(set.ability || '').exists && set.moves.every(m => Dex.moves.get(m).exists));
	const hasMega = team => team.some(set => Dex.items.get(set.item || '').megaStone);

	return {condition, pace, style, clean, usable, hasMega};
};

/**
 * Gives every team a split: 3 in 5 "pool" (what a bot may learn from), 1 in 5 "dev" (to try
 * ideas on) and 1 in 5 "final". Teams sharing four species always land in the same one.
 */
function split(teams) {
	const root = teams.map((_, i) => i);
	const find = i => root[i] === i ? i : root[i] = find(root[i]);
	const species = teams.map(t => new Set(t.sets.map(s => s.species)));
	for (let i = 0; i < teams.length; i++) {
		for (let j = 0; j < i; j++) if ([...species[i]].filter(s => species[j].has(s)).length >= 4) root[find(i)] = find(j);
	}
	const clusters = new Map();
	teams.forEach((t, i) => clusters.set(find(i), [...clusters.get(find(i)) || [], t]));
	// Dealt out style by style, so that every split gets some of each.
	const dealt = {};
	for (const cluster of clusters.values()) {
		const n = dealt[cluster[0].style] = (dealt[cluster[0].style] || 0) + 1;
		for (const t of cluster) t.split = ['pool', 'dev', 'pool', 'final', 'pool'][n % 5];
	}
}

async function download(root, target) {
	const Dex = require(path.join(root, 'sim/dex')).Dex.mod('cobblemon');
	const {condition, pace, style, clean, usable, hasMega} = module.exports(Dex);
	const get = async name => (await fetch(SOURCE + name + '.json')).json();
	const teams = [];
	const seen = new Set();
	for (const format of Object.keys(await get('index')).filter(f => TIERS.test(f) || ONE_TYPE.test(f)).sort()) {
		for (const {data} of await get(format)) {
			if (!usable(data)) continue;
			const sets = data.map(clean);
			const team = {format, style: style(sets), pace: pace(sets), sets};
			// Teams built around a Mega Evolution lose their point without it, but weather teams still have the weather.
			if (hasMega(data) && !condition(sets)) continue;
			if (ONE_TYPE.test(format) && !['rain', 'sun'].includes(team.style)) continue;
			const key = JSON.stringify(sets.map(s => s.species + s.moves).sort());
			if (!seen.has(key)) teams.push(team);
			seen.add(key);
		}
	}
	split(teams);
	fs.mkdirSync(path.dirname(target), {recursive: true});
	fs.writeFileSync(target, JSON.stringify(teams));
	const counts = {};
	for (const t of teams) (counts[t.style] = counts[t.style] || {pool: 0, dev: 0, final: 0})[t.split]++;
	console.table(counts);
}

if (require.main === module) download(path.resolve(process.argv[2]), path.resolve(process.argv[3]));
