'use strict';
/*
 * Writes a battle of the real engine as plain JSON, for the Kotlin simulator to load
 * (EngineState.kt). It holds everything, hidden details included, so a bot may only
 * ever be given the dump of a copy whose hidden parts were guessed.
 */
const toID = text => ('' + text).toLowerCase().replace(/[^a-z0-9]+/g, '');

/** The plain numbers and move names of an effect's state, without its links to other objects. */
function plain(state) {
	const out = {};
	for (const k of ['duration', 'time', 'counter', 'hp', 'layers', 'trueDuration', 'boundDivisor', 'bestStat', 'fromBooster', 'startingTurn', 'multiplier']) {
		if (state[k] !== undefined) out[k] = state[k];
	}
	if (state.source && state.move) out.source = state.source.uuid;
	if (state.move) out.move = typeof state.move === 'string' ? state.move : state.move.id;
	return out;
}
const effects = map => Object.fromEntries(Object.entries(map).map(([id, state]) => [id, plain(state)]));

function mon(p) {
	return {
		id: p.uuid, species: p.species.id, baseSpecies: p.baseSpecies.id, types: p.getTypes().map(toID), baseTypes: p.baseSpecies.types.map(toID), level: p.level,
		hp: p.hp, maxHp: p.maxhp, stats: {...p.storedStats}, baseStats: {...p.baseStoredStats}, status: p.fainted ? '' : p.status,
		time: p.statusState.time || 0, stage: p.statusState.stage || 0, ability: p.ability, baseAbility: p.baseAbility,
		item: p.item, lastItem: p.lastItem, boosts: Object.fromEntries(Object.entries(p.boosts).filter(([, v]) => v)),
		moves: p.moveSlots.map(s => [s.id, s.pp]), baseMoves: p.baseMoveSlots.map(s => [s.id, s.pp]), volatiles: effects(p.volatiles), weightKg: p.weighthg / 10, gender: p.gender,
		hiddenPower: toID(p.hpType || 'dark'), friendship: p.happiness, lastMove: p.lastMove ? p.lastMove.id : '', moveActions: p.activeMoveActions, activeTurns: p.activeTurns,
		newlySwitched: p.newlySwitched, fainted: p.fainted, hurt: !!p.hurtThisTurn, timesAttacked: p.timesAttacked,
		illusion: !!p.illusion, transformed: p.transformed, used: !!p.swordBoost || !!p.shieldBoost || !!p.abilityState.battleBondTriggered,
		lastFailed: p.moveLastTurnResult === false, typeChanged: !!p.abilityState.protean || !!p.abilityState.libero,
	};
}

function dump(battle) {
	return {
		turn: battle.turn, ended: battle.ended, winner: battle.winner || '',
		field: {
			weather: battle.field.weather, weatherTurns: battle.field.weatherState.duration || 0,
			terrain: battle.field.terrain, terrainTurns: battle.field.terrainState.duration || 0, rooms: effects(battle.field.pseudoWeather),
		},
		sides: battle.sides.map(s => ({
			mons: s.pokemon.map(mon), conditions: effects(s.sideConditions), slot: effects(s.slotConditions[0]), fainted: s.totalFainted,
			request: battle.ended || !s.activeRequest || s.activeRequest.wait ? 'wait' : s.activeRequest.forceSwitch ? 'switch' : 'move',
			reason: s.active[0] && typeof s.active[0].switchFlag === 'string' ? s.active[0].switchFlag : '',
			legal: battle.ended ? [] : legal(s),
		})),
		queue: battle.queue.list.filter(a => a.choice === 'move').map(a => ({id: a.pokemon.uuid, move: a.move.id})),
		residualLeft: battle.queue.list.some(a => a.choice === 'residual'),
	};
}

/** Every choice as [engine notation, stable name]. */
function legal(side) {
	const request = side.activeRequest;
	if (!request || request.wait) return [];
	const found = [];
	const reviving = request.forceSwitch && side.slotConditions[0].revivalblessing;
	if (!request.forceSwitch) request.active[0].moves.forEach((m, i) => { if (!m.disabled && m.pp !== 0) found.push([`move ${i + 1}`, m.id]); });
	if (request.forceSwitch || !side.active[0].trapped) {
		side.pokemon.forEach((p, i) => { if (!p.isActive && i && (reviving ? p.fainted : !p.fainted)) found.push([`switch ${i + 1}`, '>' + p.uuid]); });
	}
	return found;
}

module.exports = {dump, legal};
