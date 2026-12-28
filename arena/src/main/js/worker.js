'use strict';
/*
 * Runs battles on Cobblemon's own Showdown build and asks the arena for every
 * decision. Usage: node worker.js <showdown dir>. One JSON object per line, both ways.
 *
 *   arena  -> {"start": {"seed": 7, "swap": false}}, or with "teams": "dev" for real teams
 *   worker -> {"decide": "p1", "view": {...}}
 *   arena  -> {"choose": "move 2"}
 *   worker -> {"end": "p1" | "p2" | "", "turns": 31, "rejected": 0}
 *
 * Instead of a Showdown choice the arena may send "search <iterations> <depth> <mode>",
 * mode being "guess" or "cheat". search.js then picks the choice on copies of the
 * battle, which only this process has, and it is played like any other.
 *
 * It may also first send {"guess": 16, "mode": "guess"} to get that many versions of the
 * battle, {"states": [...]}, in which everything hidden from this player is made up.
 *
 * It can ask {"messages": true} for what Cobblemon would have told this player since it last asked.
 *
 * With mode "real-clues" the arena can first ask {"sets": "b3"} for the real sets of an opponent's
 * species, and send how well each fits as "odds": {"b3": [1, 0.05]} along with the guess.
 *
 * "plain" is how likely an opponent is not to train its Pokemon, before anything is known.
 *
 * A view holds only what a player in that seat could know. Our own side comes
 * from the request Showdown sends that player; the opponent is limited to what is
 * on screen. Its item and ability are passed on once a message has named them.
 * Hidden details (stats, unseen moves, team) are never sent to the arena.
 */
const path = require('path');
const readline = require('readline');
const root = path.resolve(process.argv[2]);
const {Battle} = require(path.join(root, 'sim/battle'));
const {Dex} = require(path.join(root, 'sim/dex'));
const {makeTeam, pool} = require('./make-team')(root);

const MAX_TURNS = 300;

// The same rules Cobblemon uses for BattleFormat.GEN_9_SINGLES.
const FORMAT = {
	mod: 'cobblemon', gameType: 'singles', gen: 9, effectType: 'Format',
	ruleset: ['Obtainable', '+Past', '+Unobtainable'],
};

/** Turns the engine's messages into Cobblemon's, for bots that read those. */
const messages = require('./cobblemon-messages');

/** search.js, loaded on the first search so that everything else works without it. */
let searcher = null;

const send = message => process.stdout.write(JSON.stringify(message) + '\n');
const types = list => list.map(t => t.toLowerCase());

const toID = text => ('' + text).toLowerCase().replace(/[^a-z0-9]+/g, '');

/** Conditions everyone in the battle is told about. Choice locks, for one, are not. */
const VISIBLE = new Set([
	'aquaring', 'attract', 'charge', 'confusion', 'curse', 'embargo', 'encore', 'flashfire', 'focusenergy', 'foresight', 'gastroacid',
	'glaiverush', 'healblock', 'ingrain', 'laserfocus', 'leechseed', 'magnetrise', 'minimize', 'miracleeye', 'nightmare', 'perishsong',
	'protosynthesis', 'quarkdrive', 'saltcure', 'slowstart', 'smackdown', 'stockpile', 'substitute', 'syrupbomb', 'tarshot', 'taunt',
	'telekinesis', 'throatchop', 'torment', 'yawn', 'electrify', 'unburden', 'disable',
]);

function shared(mon, species) {
	const volatiles = Object.keys(mon.volatiles).filter(v => VISIBLE.has(v));
	// Protean changes its user's type only once each time it comes in.
	if (['protean', 'libero'].includes(mon.ability) && mon.getTypes().join() !== species.types.join()) volatiles.push('typechanged');
	return {
		species: species.id, volatiles, weightKg: mon.weighthg / 10, gender: mon.gender,
		tera: mon.terastallized ? toID(mon.terastallized) : null, originalTypes: types(mon.illusion ? species.types : mon.getTypes(false, true)),
		toxicTurns: mon.status === 'tox' && mon.isActive ? mon.statusState.stage : 0, firstTurnOut: !mon.activeMoveActions,
	};
}

function ownView(mon) {
	return {
		id: mon.uuid, name: mon.species.name, types: types(mon.getTypes()), level: mon.level,
		hp: mon.hp, maxHp: mon.maxhp, stats: {...(mon.isActive ? mon.storedStats : mon.baseStoredStats), hp: mon.maxhp},
		status: mon.status || null, boosts: mon.isActive ? {...mon.boosts} : {},
		moves: mon.baseMoveSlots.map(slot => slot.id),
		ability: mon.ability, item: mon.item, friendship: mon.happiness, ...shared(mon, mon.species),
	};
}

function foeView(mon, known) {
	const shown = mon.illusion || mon;
	const possible = known.ability ? [known.ability] : [...new Set(Object.values(shown.species.abilities).map(toID))];
	return {
		id: shown.uuid, name: shown.species.name, types: types(mon.illusion ? shown.species.types : mon.getTypes()), level: shown.level,
		baseStats: {...shown.species.baseStats},
		hpPercent: Math.ceil(mon.hp / mon.maxhp * 100), // players only see whole percents
		status: mon.status || null, boosts: {...mon.boosts},
		abilities: possible, item: known.item === undefined ? null : known.item, ...shared(mon, shown.species),
	};
}

/** Everything a species might have as its ability. */
const abilitiesOf = species => Object.values(species.abilities).map(toID);

const layers = side => Object.fromEntries(Object.entries(side.sideConditions).map(([id, state]) => [id, state.layers || 1]));

/** Messages after which the last decision's view of the battle no longer holds. */
const CHANGES = new Set([
	'switch', 'drag', 'replace', 'detailschange', '-formechange', '-transform', '-terastallize', '-boost', '-unboost', '-setboost', '-swapboost',
	'-invertboost', '-clearboost', '-clearallboost', '-clearpositiveboost', '-clearnegativeboost', '-copyboost', '-status', '-curestatus',
	'-weather', '-fieldstart', '-fieldend', '-sidestart', '-sideend', '-swapsideconditions', '-item', '-enditem', '-ability', '-endability',
	'-start', '-end', '-activate', '-singlemove', '-singleturn',
]);

/** HP as a share, from "63/100 par" or "0 fnt". */
const hpOf = text => { const [hp, max] = text.split(' ')[0].split('/').map(Number); return max ? hp / max : 0; };

class Game {
	constructor({seed, swap, teams: split}) {
		// Swapping hands each player the other's team, so a pair of games cancels out team luck.
		const teams = [makeTeam([seed, 1, 0, 0], 'a', split), makeTeam([seed, 2, 0, 0], 'b', split)];
		if (swap) teams.reverse();
		this.styles = teams.map(t => t.style);
		this.battle = new Battle({
			format: FORMAT, seed: [seed, 3, 0, 0],
			p1: {name: 'p1', team: teams[0]}, p2: {name: 'p2', team: teams[1]},
		});
		this.logRead = {p1: 0, p2: 0};
		this.messagesRead = {p1: 0, p2: 0};
		this.translators = {p1: messages(Dex), p2: messages(Dex)};
		this.rejected = 0;
		this.asked = null;
		this.seed = seed;
		this.swap = swap;
		this.searches = 0;
		/** What messages have said about each Pokemon: {ability, item, seen, moves}. */
		this.known = {};
		this.knownRead = 0;
		/** Sides whose Pokemon on the field is transformed, so its moves are not its own. */
		this.transformed = new Set();
		this.misread = 0;
		/** For absences(): who is out on each side, what it has done, and what has been checked. */
		this.out = {};
		this.rocks = {};
	}

	/**
	 * Items a Pokemon can't be holding, or must be, because something didn't happen: no Leftovers healing,
	 * no Life Orb recoil, no Stealth Rock damage, two moves in one stay. Kept in `known` as `not` and `likely`.
	 */
	absences(line) {
		const [, kind, who = '', what = '', extra = ''] = line.split('|');
		const side = who.slice(0, 2);
		const mon = this.out[side];
		const rule = (m, field, value) => {
			const known = this.known[m.id] = this.known[m.id] || {};
			// Once an item has been seen or lost, what it holds now says nothing about its set.
			if (known.item !== undefined) return;
			if (field === 'likely') known.likely = value;
			else known.not = [...new Set([...known.not || [], ...value])];
		};
		const mayHave = (m, ...abilities) => abilitiesOf(m.species).some(a => abilities.includes(a));
		if (['move', 'switch', 'drag', 'turn', 'upkeep', ''].includes(kind)) {
			for (const m of Object.values(this.out)) {
				if (m.dealt && !m.recoiled && !mayHave(m, 'sheerforce', 'magicguard')) rule(m, 'not', ['lifeorb']);
				// When both sides send someone in, the damage comes after the second switch.
				if (kind === 'switch' && m.facedRocks) continue;
				if (m.facedRocks && !mayHave(m, 'magicguard')) m.rocked ? rule(m, 'not', ['heavydutyboots']) : rule(m, 'likely', 'heavydutyboots');
				m.dealt = m.recoiled = m.facedRocks = m.rocked = false;
			}
		}
		if (kind === 'switch' || kind === 'drag') {
			const species = Dex.species.get(what.split(',')[0]);
			this.out[side] = {id: who.slice(5), species, moves: new Set(), hp: hpOf(extra), facedRocks: !!this.rocks[side]};
		} else if (kind === '-sidestart' && line.includes('Stealth Rock')) this.rocks[side] = true;
		else if (kind === '-sideend' && line.includes('Stealth Rock')) this.rocks[side] = false;
		else if (kind === '-swapsideconditions') this.rocks = {p1: this.rocks.p2, p2: this.rocks.p1};
		else if (kind === '') for (const m of Object.values(this.out)) m.before = m.hp;
		else if (kind === 'upkeep') {
			for (const m of Object.values(this.out)) {
				if (m.hp > 0 && m.before < 1 && !m.healed) rule(m, 'not', m.species.types.includes('Poison') ? ['leftovers', 'blacksludge'] : ['leftovers']);
				m.healed = false;
			}
		} else if (!mon) return;
		else if (kind === 'move') {
			this.attacker = side;
			if (/\[from\]/.test(line)) { this.attacker = null; return; }
			const move = Dex.moves.get(what);
			if (move.id === 'struggle') return;
			mon.moves.add(move.id);
			if (mon.moves.size > 1) rule(mon, 'not', ['choiceband', 'choicespecs', 'choicescarf']);
			if (move.category === 'Status') rule(mon, 'not', ['assaultvest']);
		} else if (['-damage', '-heal', '-sethp'].includes(kind)) {
			mon.hp = hpOf(what);
			if (line.includes('Stealth Rock')) mon.rocked = true;
			if (line.includes('item: Life Orb')) mon.recoiled = true;
			if (kind === '-heal' && /Leftovers|Black Sludge/.test(line)) mon.healed = true;
			const foe = this.out[side === 'p1' ? 'p2' : 'p1'];
			if (kind === '-damage' && !line.includes('[from]') && this.attacker && this.attacker !== side && foe) foe.dealt = true;
		} else if (kind === 'faint') mon.hp = 0;
	}

	/** What this player has been shown since it last decided, in order. */
	events(side) {
		const lines = this.battle.log.slice(this.logRead[side.id]);
		this.logRead[side.id] = this.battle.log.length;
		const events = [];
		for (let i = 0; i < lines.length; i++) {
			let line = lines[i];
			if (line.startsWith('|split|')) {
				// The exact version for its owner comes first, then the one for everyone else.
				line = lines[i + (line === '|split|' + side.id ? 1 : 2)];
				i += 2;
			}
			const [, kind, who = '', what = ''] = line.split('|');
			const mon = /^(p[12])[a-z]: (.+)/.exec(who);
			const ours = mon && mon[1] === side.id;
			const cause = /\[from\] ?([^|]+)/.exec(line);
			if (kind === 'move') {
				// A move called by another move or an ability is not one the Pokemon chose.
				if (cause && toID(cause[1]) !== 'lockedmove') events.push({kind: 'changed'});
				else events.push({kind: 'used', ours, user: mon[2], move: Dex.moves.get(what).id});
			} else if (['-damage', '-heal', '-sethp'].includes(kind)) {
				if (!mon) continue; // Revival Blessing heals someone on the bench
				const [hp, max] = what.split(' ')[0].split('/').map(Number);
				events.push({kind: 'hp', ours, user: mon[2], left: ours ? hp : max ? hp / max * 100 : 0, byMove: kind === '-damage' && !cause});
			} else if (kind === '-crit') {
				events.push({kind: 'crit'});
			} else if (CHANGES.has(kind) && !line.includes('[upkeep]')) {
				events.push({kind: 'changed'});
			}
		}
		return events;
	}

	/** What Cobblemon's client would have been sent since the last time, in order: messages, changes in HP, and opponents coming in. */
	messages() {
		const viewer = this.asked.id;
		const lines = this.battle.log.slice(this.messagesRead[viewer]);
		this.messagesRead[viewer] = this.battle.log.length;
		const out = [];
		for (let i = 0; i < lines.length; i++) {
			let line = lines[i];
			if (line.startsWith('|split|')) {
				line = lines[i + (line === '|split|' + viewer ? 1 : 2)];
				i += 2;
			}
			out.push(...this.translators[viewer].translate(line, viewer));
			const [, kind, who = '', what = ''] = line.split('|');
			const mon = /^(p[12])[a-z]: (.+)/.exec(who);
			if (!mon) continue;
			const ours = mon[1] === viewer;
			// Its HP and status as printed at that moment: asking the engine now would tell what happened out of sight.
			if (!ours && (kind === 'switch' || kind === 'drag')) {
				const foe = this.battle[mon[1]].pokemon.find(p => p.uuid === mon[2]);
				const [health, status] = line.split('|')[4].split(' ');
				const [left, of] = health.split('/').map(Number);
				this.sighted = {...foeView(foe, {}), boosts: {}, hpPercent: of ? left / of * 100 : 0, status: status && status !== 'fnt' ? status : null};
				out.push({foe: this.sighted});
			} else if (!ours && (kind === '-status' || kind === '-curestatus') && this.sighted && this.sighted.id === mon[2]) {
				this.sighted = {...this.sighted, status: kind === '-status' ? what : null};
				out.push({foe: this.sighted});
			}
			if (!['-damage', '-heal', '-sethp'].includes(kind)) continue;
			const [hp, max] = what.split(' ')[0].split('/').map(Number);
			out.push({hp: mon[2], ours, left: ours ? hp : max ? hp / max * 100 : 0});
		}
		return out;
	}

	/** Reads abilities, items, moves and who has been out from messages, the way an attentive player would. */
	reveals() {
		let skip = false;
		for (const line of this.battle.log.slice(this.knownRead)) {
			// After "|split|" comes the exact version for one player and then the public one.
			if (!skip) this.absences(line);
			skip = line.startsWith('|split|');
			const [, kind, who = '', what = ''] = line.split('|');
			const subject = /^p[12][a-z]: (.+)/.exec(who);
			const other = /\[of\] p[12][a-z]: ([^|]+)/.exec(line);
			const learn = (id, field, value) => { (this.known[id] = this.known[id] || {})[field] = value; };
			const cause = /\[from\] ?(ability|item): ([^|]+)/.exec(line);
			if (cause && kind !== '-ability' && kind !== '-item' && kind !== '-enditem') {
				// "[of]" names whoever owns the cause, except that a healed Pokemon was healed by its own.
				const owner = other && kind !== '-heal' ? other[1] : subject && subject[1];
				// A berry is announced as eaten before the message about what it did.
				const gone = cause[1] === 'item' && owner && (this.known[owner] || {}).item === '';
				if (owner && !gone) learn(owner, cause[1], toID(cause[2]));
			}
			if (!subject) continue;
			const side = who.slice(0, 2);
			if (['switch', 'drag'].includes(kind)) this.transformed.delete(side);
			if (['switch', 'drag', 'replace'].includes(kind)) learn(subject[1], 'seen', true);
			if (kind === '-transform') this.transformed.add(side);
			if (kind === 'move' && !this.transformed.has(side)) {
				// As in events(): a called move was not chosen.
				const from = /\[from\] ?([^|]+)/.exec(line);
				const move = Dex.moves.get(what).id;
				const moves = (this.known[subject[1]] || {}).moves || [];
				if ((!from || toID(from[1]) === 'lockedmove') && move !== 'struggle' && !moves.includes(move)) {
					learn(subject[1], 'moves', [...moves, move]);
				}
			}
			// As One announces itself as three abilities, but Calyrex only ever has the one.
			if (kind === '-ability' && /As One|Unnerve|(Chilling|Grim) Neigh/.test(line)) continue;
			if (kind === '-ability') learn(subject[1], 'ability', toID(what));
			if (['-endability', '-transform', 'detailschange', '-formechange'].includes(kind)) learn(subject[1], 'ability', undefined);
			if (kind === '-item') learn(subject[1], 'item', toID(what));
			if (kind === '-enditem') learn(subject[1], 'item', '');
			if (kind === '-activate' && what.startsWith('ability: ') && what !== 'ability: Tera Shift') learn(subject[1], 'ability', toID(what.slice(9)));
		}
		this.knownRead = this.battle.log.length;
		return this.known;
	}

	/** Compares reveals() with the truth, only to test it; the players never see the count. */
	countMisreads() {
		for (const p of this.battle.sides.map(s => s.active[0])) {
			const known = p && !p.fainted && !p.illusion && !p.transformed && this.known[p.uuid];
			if (!known) continue;
			if (known.ability && known.ability !== p.ability || known.item !== undefined && known.item !== p.item) this.misread++;
		}
	}

	view(side) {
		const request = side.activeRequest;
		const active = side.active[0];
		const foe = side.foe.active[0];
		const forced = !!request.forceSwitch;
		const reviving = forced && request.side.pokemon.some(p => p.reviving);
		const slots = forced ? [] : request.active[0].moves;
		const canSwitch = forced || !request.active[0].trapped;
		// Read at every decision, so that a search never works from old news.
		const known = this.reveals();
		const foeOut = foe && !foe.fainted;
		if (foeOut) this.countMisreads();
		return {
			events: this.events(side),
			forced,
			active: ownView(active),
			field: {weather: this.battle.field.weather, terrain: this.battle.field.terrain, rooms: Object.keys(this.battle.field.pseudoWeather)},
			ourSide: layers(side), theirSide: layers(side.foe),
			ourFainted: side.totalFainted, theirFainted: side.foe.totalFainted,
			moves: slots.map(m => ({id: m.id, pp: m.pp === undefined ? 1 : m.pp, disabled: !!m.disabled})),
			bench: side.pokemon.filter(p => !p.isActive && !p.fainted).map(ownView),
			foe: foeOut ? foeView(foe, known[(foe.illusion || foe).uuid] || {}) : null,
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
				send({end: battle.ended ? battle.winner || '' : '', turns: battle.turn, rejected: this.rejected, misread: this.misread, styles: this.styles});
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

	/** Differs for every search of every game, and is the same on every run. */
	searchSeed() {
		return (this.seed * 2 + (this.swap ? 1 : 0)) * 10000 + this.searches++;
	}

	/** Every real set for an opponent's species, for the arena to compare with what has happened. */
	sets(id, source) {
		searcher = searcher || require('./search')(root);
		const mon = this.asked.foe.pokemon.find(p => p.uuid === id);
		const species = mon.transformed ? mon.baseSpecies : mon.species;
		return {species: species.id, sets: searcher.setsFor(pool(source), species.id).map(set => ({
			stats: this.battle.spreadModify(species.baseStats, {...set, level: mon.level}), ability: set.ability, item: set.item,
		}))};
	}

	guess(count, mode, odds, source, plain) {
		searcher = searcher || require('./search')(root);
		// Bots learn from the pool only, never from the teams they are tested on. Only the 'real-style' mode, a measuring tool, is told the opponent's true style.
		const style = mode === 'real-style' ? this.styles[this.asked.id === 'p1' ? 1 : 0] : null;
		return searcher.guesses(this.battle, this.asked.id, this.known, {count, mode, seed: this.searchSeed(), pool: mode.startsWith('real') ? pool(source) : null, style, odds, plain});
	}

	/** Turns "search <iterations> <depth> <mode>" into the choice the search picks. */
	search(request) {
		const [, iterations, depth, mode] = request.split(' ');
		searcher = searcher || require('./search')(root);
		return searcher.search(this.battle, this.asked.id, this.known, {iterations: +iterations, depth: +depth, mode, seed: this.searchSeed()});
	}

	choose(choice) {
		if (choice.startsWith('search ')) choice = this.search(choice);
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
		id: m.id, name: m.name, type: m.type.toLowerCase(), physical: m.category === 'Physical', status: m.category === 'Status',
		power: m.basePower, accuracy: m.accuracy === true ? -1 : m.accuracy, priority: m.priority,
	})),
	typeChart: Dex.types.all().filter(t => t.id !== 'stellar').map(t => ({id: t.id, damageTaken: t.damageTaken})),
});

let game = null;
readline.createInterface({input: process.stdin}).on('line', line => {
	const message = JSON.parse(line);
	if (message.messages) {
		send(game.messages());
		return;
	}
	if (message.sets) {
		send(game.sets(message.sets, message.from));
		return;
	}
	if (message.guess) {
		send({states: game.guess(message.guess, message.mode, message.odds, message.from, message.plain)});
		return;
	}
	if (message.start) game = new Game(message.start);
	else game.choose(message.choose);
	game.next();
});
