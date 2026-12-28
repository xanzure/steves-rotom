'use strict';
/*
 * Writes what the brain needs to know about moves, abilities and items, read from
 * Cobblemon's own Showdown build. Usage: node export-data.js <showdown dir> <out file>
 * One record per line: kind, id, then key=value pairs, all separated by tabs.
 */
const path = require('path');
const fs = require('fs');
const {Dex: Base} = require(path.join(path.resolve(process.argv[2]), 'sim/dex'));
const Dex = Base.mod('cobblemon');

const toID = text => ('' + text).toLowerCase().replace(/[^a-z0-9]+/g, '');
const lines = [];
function record(kind, id, fields) {
	const pairs = Object.entries(fields)
		.filter(([, v]) => v !== undefined && v !== null && v !== false && v !== '')
		.map(([k, v]) => k + '=' + (v === true ? 1 : v));
	lines.push([kind, id, ...pairs].join('\t'));
}
const stats = boosts => boosts && Object.entries(boosts).map(([k, v]) => k + ':' + v).join(',');
const byId = (a, b) => a.id < b.id ? -1 : 1;

/** Whichever secondary effects say what happens to the target, as chance:effect. */
function secondaries(move) {
	return (move.secondaries || []).map(s => [
		s.chance || 100,
		s.status || s.volatileStatus || (s.boosts && 'boost/' + stats(s.boosts).replace(/:/g, '/').replace(/,/g, '/')) ||
			(s.self && s.self.boosts && 'self/' + stats(s.self.boosts).replace(/:/g, '/').replace(/,/g, '/')) || 'other',
	].join(':')).join(',');
}

for (const m of Dex.moves.all().filter(m => m.exists && !m.isZ && !m.isMax && m.isNonstandard !== 'CAP').sort(byId)) {
	record('move', m.id, {
		type: toID(m.type) || 'none', cat: toID(m.category), bp: m.basePower, acc: m.accuracy === true ? -1 : m.accuracy, pri: m.priority, pp: m.noPPBoosts ? m.pp : Math.floor(m.pp * 8 / 5),
		target: m.target, flags: Object.keys(m.flags).join(','),
		hits: Array.isArray(m.multihit) ? m.multihit.join('-') : m.multihit, eachHitRolls: !!m.multiaccuracy,
		crit: (m.critRatio || 1) - 1, alwaysCrit: m.willCrit === true, neverCrit: m.willCrit === false,
		fixed: m.damage, ohko: m.ohko === true ? 'any' : m.ohko && toID(m.ohko),
		atkStat: m.overrideOffensiveStat, atkFrom: m.overrideOffensivePokemon, defStat: m.overrideDefensiveStat,
		ignoreDef: m.ignoreDefensive, ignoreAbility: m.ignoreAbility, infiltrates: m.infiltrates,
		ignoreImmunity: m.ignoreImmunity === true ? 'all' : m.ignoreImmunity && Object.keys(m.ignoreImmunity).map(toID).join(','),
		sheerForce: !!(m.secondaries && m.secondaries.length) || m.hasSheerForce, sec: secondaries(m),
		drain: m.drain && m.drain.join('/'), recoil: m.recoil && m.recoil.join('/'), heal: m.heal && m.heal.join('/'),
		crash: m.hasCrashDamage, halfHpCost: m.mindBlownRecoil || m.id === 'chloroblast', struggle: m.struggleRecoil,
		status: m.status, volatile: m.volatileStatus, boosts: stats(m.boosts),
		selfBoosts: stats(m.selfBoost && m.selfBoost.boosts || m.self && !m.self.chance && m.self.boosts),
		side: m.sideCondition && toID(m.sideCondition), weather: m.weather && toID(m.weather), terrain: m.terrain && toID(m.terrain),
		pseudo: m.pseudoWeather && toID(m.pseudoWeather), pivot: m.selfSwitch, phaze: m.forceSwitch,
		selfKo: m.selfdestruct, stalls: m.stallingMove, recharges: !!(m.self && m.self.volatileStatus === 'mustrecharge'),
	});
}
for (const a of Dex.abilities.all().filter(a => a.exists && a.isNonstandard !== 'CAP').sort(byId)) {
	record('ability', a.id, {breakable: !!a.flags.breakable, permanent: !!a.flags.cantsuppress});
}

const TYPES = Dex.types.all().map(t => t.name);
/** Asks an item's own code which attack types it strengthens for any holder. */
function boostedType(item) {
	if (!item.onBasePower) return undefined;
	const fake = {chainModify: x => x, debug() {}};
	const user = {baseSpecies: {num: 0, name: '', baseSpecies: ''}, hasType: () => false};
	const hit = TYPES.filter(type => {
		try { return item.onBasePower.call(fake, 100, user, {}, {type, flags: {}, category: 'None'}) !== undefined; } catch (e) { return false; }
	});
	return hit.length === 1 ? toID(hit[0]) : undefined;
}
for (const i of Dex.items.all().filter(i => i.exists && i.isNonstandard !== 'CAP').sort(byId)) {
	const weakens = /move\.type === "(\w+)"/.exec(String(i.onSourceModifyDamage || ''));
	record('item', i.id, {
		boosts: boostedType(i), weakens: weakens && toID(weakens[1]), gem: i.isGem && toID(i.id.slice(0, -3)),
		plate: i.onPlate && toID(i.onPlate), memory: i.onMemory && toID(i.onMemory), drive: i.onDrive && toID(i.onDrive),
		fling: i.fling && i.fling.basePower, gift: i.naturalGift && toID(i.naturalGift.type) + ':' + i.naturalGift.basePower,
		fixed: i.onTakeItem === false, fixedFor: i.onTakeItem && i.itemUser && i.itemUser.map(toID).join(','),
		ignoresKlutz: i.ignoreKlutz, berry: i.isBerry,
	});
}
for (const s of Dex.species.all().filter(s => s.exists && s.nfe && s.isNonstandard !== 'CAP').sort(byId)) record('unevolved', s.id, {});

/** For Pokémon that change form in the middle of a battle, and for guessing ones not seen yet. */
for (const s of Dex.species.all().filter(s => s.exists && s.isNonstandard !== 'CAP').sort(byId)) {
	record('species', s.id, {types: s.types.map(toID).join(','), stats: stats(s.baseStats), kg: s.weighthg / 10, gender: s.gender, abilities: [...new Set(Object.values(s.abilities).map(toID))].join(',')});
}

fs.writeFileSync(process.argv[3], lines.join('\n') + '\n');
