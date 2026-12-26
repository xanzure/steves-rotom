'use strict';
/*
 * Runs battles on Cobblemon's own Showdown build and asks the arena for every
 * decision. Usage: node worker.js <showdown dir>. One JSON object per line, both ways.
 *
 *   arena  -> {"start": {"seed": 7, "swap": false}}
 *   worker -> {"decide": "p1", "view": {...}}
 *   arena  -> {"choose": "move 2"}
 *   worker -> {"end": "p1" | "p2" | "", "turns": 31, "rejected": 0}
 *
 * A view holds only what a player in that seat could know. Our own side comes
 * from the request Showdown sends that player; the opponent is limited to what is
 * on screen. Hidden details (item, ability, stats, unseen moves, team) never
 * leave this file.
 */
const path = require('path');
const readline = require('readline');
const root = path.resolve(process.argv[2]);
const {Battle} = require(path.join(root, 'sim/battle'));
const {Dex} = require(path.join(root, 'sim/dex'));
const {Teams} = require(path.join(root, 'sim/teams'));

const MAX_TURNS = 300;

// The same rules Cobblemon uses for BattleFormat.GEN_9_SINGLES.
const FORMAT = {
	mod: 'cobblemon', gameType: 'singles', gen: 9, effectType: 'Format',
	ruleset: ['Obtainable', '+Past', '+Unobtainable'],
};

const send = message => process.stdout.write(JSON.stringify(message) + '\n');
const types = list => list.map(t => t.toLowerCase());

function makeTeam(seed, prefix) {
	const team = Teams.getGenerator('gen9randombattle', seed).getTeam();
	team.forEach((set, i) => {
		set.uuid = prefix + i;
		// Cobblemon tracks PP per Pokemon, so its engine needs it spelled out.
		set.movesInfo = set.moves.map(id => {
			const move = Dex.moves.get(id);
			const pp = move.noPPBoosts ? move.pp : Math.floor(move.pp * 8 / 5);
			return {pp, maxPp: pp};
		});
	});
	return team;
}

function ownView(mon) {
	return {
		id: mon.uuid, name: mon.species.name, types: types(mon.species.types), level: mon.level,
		hp: mon.hp, maxHp: mon.maxhp, stats: {...mon.baseStoredStats, hp: mon.maxhp},
		status: mon.status || null, boosts: mon.isActive ? {...mon.boosts} : {},
		moves: mon.baseMoveSlots.map(slot => slot.id),
	};
}

function foeView(mon) {
	const shown = mon.illusion || mon;
	return {
		id: shown.uuid, name: shown.species.name, types: types(shown.species.types), level: shown.level,
		baseStats: {...shown.species.baseStats},
		hpPercent: Math.ceil(mon.hp / mon.maxhp * 100), // players only see whole percents
		status: mon.status || null, boosts: {...mon.boosts},
	};
}

class Game {
	constructor({seed, swap}) {
		// Swapping hands each player the other's team, so a pair of games cancels out team luck.
		const teams = [makeTeam([seed, 1, 0, 0], 'a'), makeTeam([seed, 2, 0, 0], 'b')];
		if (swap) teams.reverse();
		this.battle = new Battle({
			format: FORMAT, seed: [seed, 3, 0, 0],
			p1: {name: 'p1', team: teams[0]}, p2: {name: 'p2', team: teams[1]},
		});
		this.logRead = {p1: 0, p2: 0};
		this.rejected = 0;
		this.asked = null;
	}

	/** Moves used since this player last decided, in order. */
	events(side) {
		const lines = this.battle.log.slice(this.logRead[side.id]);
		this.logRead[side.id] = this.battle.log.length;
		const events = [];
		for (const line of lines) {
			const used = /^\|move\|(p[12])[a-z]: ([^|]+)\|([^|]+)/.exec(line);
			if (used) events.push({ours: used[1] === side.id, user: used[2], move: Dex.moves.get(used[3]).id});
		}
		return events;
	}

	view(side) {
		const request = side.activeRequest;
		const active = side.active[0];
		const foe = side.foe.active[0];
		const forced = !!request.forceSwitch;
		const reviving = forced && request.side.pokemon.some(p => p.reviving);
		const slots = forced ? [] : request.active[0].moves;
		const canSwitch = forced || !request.active[0].trapped;
		return {
			events: this.events(side),
			forced,
			active: ownView(active),
			moves: slots.map(m => ({id: m.id, pp: m.pp === undefined ? 1 : m.pp, disabled: !!m.disabled})),
			bench: side.pokemon.filter(p => !p.isActive && !p.fainted).map(ownView),
			foe: foe && !foe.fainted ? foeView(foe) : null,
			foeTeamSize: side.foe.pokemon.length,
			switches: canSwitch ?
				side.pokemon.map((p, i) => ({id: p.uuid, slot: i + 1, ok: !p.isActive && (reviving ? p.fainted : !p.fainted)}))
					.filter(s => s.ok).map(({id, slot}) => ({id, slot})) : [],
		};
	}

	/** Asks for the next decision, or reports the result. */
	next() {
		const battle = this.battle;
		for (;;) {
			if (battle.ended || battle.turn > MAX_TURNS) {
				send({end: battle.ended ? battle.winner || '' : '', turns: battle.turn, rejected: this.rejected});
				return false;
			}
			if (battle.allChoicesDone()) {
				battle.commitDecisions();
				continue;
			}
			const side = battle.sides.find(s => !s.isChoiceDone());
			if (side.activeRequest.teamPreview) {
				side.autoChoose();
				continue;
			}
			this.asked = side;
			send({decide: side.id, view: this.view(side)});
			return true;
		}
	}

	choose(choice) {
		if (this.asked.choose(choice)) return;
		// Usually a switch blocked by something the player could not see, such as Arena Trap.
		this.rejected++;
		this.asked.clearChoice();
		this.asked.autoChoose();
	}
}

const BASE = {type: 'Normal', category: 'Status', basePower: 0, accuracy: true, priority: 0};
send({
	moves: Dex.moves.all().filter(m => m.exists && !m.isZ && !m.isMax).map(m => ({...BASE, ...m})).map(m => ({
		id: m.id, name: m.name, type: m.type.toLowerCase(), physical: m.category === 'Physical',
		power: m.basePower, accuracy: m.accuracy === true ? -1 : m.accuracy, priority: m.priority,
	})),
	typeChart: Dex.types.all().filter(t => t.id !== 'stellar').map(t => ({id: t.id, damageTaken: t.damageTaken})),
});

let game = null;
readline.createInterface({input: process.stdin}).on('line', line => {
	const message = JSON.parse(line);
	if (message.start) game = new Game(message.start);
	else game.choose(message.choose);
	game.next();
});
