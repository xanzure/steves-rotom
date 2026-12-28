'use strict';
/*
 * Turns the engine's protocol lines into the messages Cobblemon would show a player,
 * as translation keys without "cobblemon." and their arguments. It follows Cobblemon's
 * interpreters in battles/interpreter/instructions. Singles only: nothing for spread
 * moves or shifting. One instance per battle, fed every line in order.
 */

const toID = text => ('' + text).toLowerCase().replace(/[^a-z0-9]+/g, '');
/** "move: Leech Seed" -> "Leech Seed" */
const typeless = text => text.replace(/^(ability|item|move|bagitem):/, '').trim();
const effectID = text => text ? toID(typeless(text)) : '';

const word = text => ({id: toID(typeless('' + text)), mon: null, ours: null});

const STATUS = {brn: 'burn', frz: 'frozen', par: 'paralysis', psn: 'poison', tox: 'poisonbadly', slp: 'sleep'};

/** Messages that only name the Pokemon. */
const NAMED = {
	'-clearboost': 'clearboost', '-endability': 'endability', '-immune': 'immune', '-invertboost': 'invertboost',
	'-mustrecharge': 'recharge', '-mega': 'mega', '-zbroken': 'zbroken', '-zpower': 'zpower',
};
/** Messages with no arguments. */
const BARE = {
	'-center': 'center', '-clearallboost': 'clearallboost', '-combine': 'combine', '-crit': 'crit',
	'-nothing': 'nothing', '-resisted': 'resisted', '-supereffective': 'superEffective',
};
/** Messages naming the effect in the key and the Pokemon in the arguments. */
const EFFECT = {'-block': 'block', '-singlemove': 'singlemove'};

/** Items whose loss, with nothing said about the cause, has the general wording. */
const PLAIN_LOSS = new Set([
	'boosterenergy', 'electricseed', 'grassyseed', 'mistyseed', 'psychicseed', 'roomservice', 'blunderpolicy', 'weaknesspolicy', 'absorbbulb',
]);

module.exports = Dex => {
	// Kept per viewer, so that one instance can be fed each line once for each of them.
	const fresh = () => ({out: {}, fainted: new Set(), weather: ''});
	const states = {p1: fresh(), p2: fresh()};

	/**
	 * @param line one protocol line, with Pokemon named by uuid: "p1a: a0"
	 * @param viewer "p1" or "p2"
	 * @returns [{key, args}] in the order Cobblemon sends them
	 */
	function translate(line, viewer) {
		const [, kind, ...rest] = line.trim().split('|');
		const args = [], opts = {};
		for (const part of rest) {
			const tag = /^\[([^\]]+)\](.*)$/.exec(part);
			if (tag) opts[tag[1].toLowerCase()] = tag[2].trim();
			else args.push(part);
		}
		const state = states[viewer];
		const messages = [];
		const say = (key, ...list) => messages.push({key, args: list});
		const lang = (key, ...list) => say('battle.' + key, ...list);
		const ident = text => /^(p[12])([a-c])?: (.+)$/.exec(text || '');
		const pokemon = text => {
			const match = ident(text);
			return match && {id: match[3], mon: match[3], ours: match[1] === viewer};
		};
		const trainer = side => ({id: '', mon: null, ours: side === viewer});
		const name = pokemon(args[0]);
		const of = pokemon(opts.of);
		const from = effectID(opts.from);
		const effect = effectID(args[1]);
		/** "Its ability showed!", which comes before whatever the ability did. */
		const ability = (text, mon) => { if (mon && /^ability:/.test(text || '')) lang('ability.generic', mon, word(text)); };

		if (BARE[kind]) lang(BARE[kind]);
		else if (NAMED[kind]) { if (name) lang(NAMED[kind], name); }
		else if (EFFECT[kind]) { if (name && effect) lang(`${EFFECT[kind]}.${effect}`, name); }
		else switch (kind) {
		case 'turn': lang('turn', word(args[0])); break;
		case 'win': lang('win', trainer(args[0])); break; // a trainer battle: the loser is told who won too
		case '-miss': if (name) lang('missed'); break;
		case '-hitcount':
			if (+args[1] === 1) lang('hit_count_singular');
			else lang('hit_count', word(args[1]));
			break;
		case '-fieldactivate': lang('fieldactivate.' + effectID(args[0])); break;
		case '-fieldend': lang('fieldend.' + effectID(args[0])); break;
		case '-fieldstart':
			ability(opts.from, of);
			lang('fieldstart.' + effectID(args[0]), of || word('UNKNOWN'));
			break;
		case '-sidestart':
		case '-sideend':
			lang(`${kind.slice(1)}.${args[0].slice(0, 2) === viewer ? 'ally' : 'opponent'}.${effect}`);
			break;
		case '-weather': {
			const weather = effectID(args[0]);
			ability(opts.from, of);
			if ('upkeep' in opts) lang(`weather.${weather}.upkeep`);
			else if (weather !== 'none') {
				state.weather = weather;
				lang(`weather.${weather}.start`);
			} else if (state.weather) {
				lang(`weather.${state.weather}.end`);
				state.weather = '';
			}
			break;
		}
		case 'move': {
			ability(opts.from, name);
			const target = pokemon(args[2]);
			const move = word(args[1]);
			if (from === 'magicbounce') lang('ability.magicbounce', name, move);
			else if (move.id !== 'struggle' && !opts.spread && target && target.mon !== name.mon && !state.fainted.has(target.mon)) {
				lang('used_move_on', name, move, target);
			} else lang('used_move', name, move);
			break;
		}
		case 'switch':
		case 'drag': {
			const [, side, slot] = ident(args[0]);
			const at = side + slot;
			const shown = pokemon(opts.is) || name;
			const old = state.out[at];
			state.out[at] = {real: name.mon, shown};
			state.fainted.delete(name.mon);
			if (kind === 'drag') lang('dragged_out', name);
			else if (!old || old.real !== name.mon) {
				if (old) {
					if (side === viewer) lang('withdraw.self', old.shown);
					else lang('withdraw.other', trainer(side), old.shown);
				}
				if (side === viewer) lang('switch.self', shown);
				else lang('switch.other', trainer(side), shown);
			}
			break;
		}
		case 'replace': { // an Illusion ends without a word
			const [, side, slot] = ident(args[0]);
			state.out[side + slot] = {real: name.mon, shown: name};
			break;
		}
		case 'faint': {
			const [, side, slot] = ident(args[0]);
			delete state.out[side + slot];
			state.fainted.add(name.mon);
			lang('fainted', name);
			break;
		}
		case 'detailschange':
		case '-formechange': {
			const details = args[1].split(',')[0].toLowerCase();
			const species = details.split('-')[0];
			const form = details.split('-').pop() || species;
			ability(opts.from, name);
			if (['busted', 'hero', 'complete'].includes(form)) break;
			if (['school', 'wishiwashi', 'meteor', 'minior'].includes(form)) lang('formechange.' + form, name);
			else if (form === species) lang('formechange.default.temporary.end', name);
			else lang(`formechange.default.${kind === 'detailschange' ? 'permanent' : 'temporary'}`, name, word(form));
			break;
		}
		case '-ability': {
			if (!name || !effect) break;
			lang('ability.generic', name, word(opts.from || args[1]));
			if (from === 'trace') { if (of) lang('ability.trace', name, of, word(args[1])); }
			else if (from === 'receiver' || from === 'powerofalchemy') { if (of) lang('ability.receiver', of, word(args[1])); }
			else if (['worryseed', 'entrainment', 'simplebeam', 'roleplay', 'doodle'].includes(from)) lang('ability.replace', name, word(args[1]));
			else if (['sturdy', 'unnerve', 'anticipation'].includes(effect)) lang('ability.' + effect, name);
			else if (effect === 'airlock' || effect === 'cloudnine') lang('ability.airlock');
			break;
		}
		case '-activate': {
			if (!name || !effect) break;
			ability(args[1], name);
			const extra = word(args[2] || 'UNKNOWN');
			if (effect === 'magnitude') lang('activate.magnitude', word(parseInt(args[2], 10) || 1));
			else if (effect === 'spite' || effect === 'eeriespell') lang('activate.spite', name, extra, word(args[3]));
			else if (['toxicdebris', 'shedskin', 'iceface', 'owntempo', 'vitalspirit'].includes(effect)) break;
			else if (effect === 'destinybond') lang('activate.destinybond', name);
			else if (effect === 'maxguard' || effect === 'protect') lang('activate.protect', name);
			else if (['shadowforce', 'hyperspacefury', 'hyperspacehole'].includes(effect)) lang('activate.phantomforce', name);
			else lang(`activate.${effect}${opts.msg === undefined ? '' : '.' + opts.msg}`, name, of || word('UNKNOWN'), extra);
			break;
		}
		case '-boost':
		case '-unboost': {
			const severity = ['cap.single', 'slight', 'sharp'][+args[2]] || 'severe';
			lang(`${kind.slice(1)}.${severity}${'zeffect' in opts ? '.zeffect' : ''}`, name, word(args[1]));
			break;
		}
		case '-setboost': if (name && from) lang('setboost.' + from, name); break;
		case '-swapboost': {
			const target = pokemon(args[1]);
			if (!name || !target || !from) break;
			if (['guardswap', 'powerswap', 'heartswap'].includes(from)) lang('swapboost.' + from, name);
			else lang('swapboost.generic', name, target);
			break;
		}
		case '-copyboost': lang('copyboost.generic', name, pokemon(args[1])); break;
		case '-clearnegativeboost':
			if (name && !('silent' in opts)) lang('clearallnegativeboost' + ('zeffect' in opts ? '.zeffect' : ''), name);
			break;
		case 'cant': {
			const move = word(args[2] || '(Unrecognized: null)');
			if (['armortail', 'damp', 'dazzling', 'queenlymajesty'].includes(effect)) lang('cant.generic', name, move);
			else if (['par', 'slp', 'frz'].includes(effect)) say(`status.${STATUS[effect]}.is`, name);
			else lang('cant.' + effect, name, move);
			break;
		}
		case '-status': {
			const status = STATUS[args[1]];
			if (!name || !status) break;
			ability(opts.from, of || name);
			say(`status.${status}.apply`, name);
			break;
		}
		case '-curestatus': {
			const status = STATUS[args[1]];
			if (!name || !status) break;
			ability(opts.from, name);
			if (/^ability:/.test(opts.from || '')) lang('curestatus.' + from, name);
			else say(`status.${status === 'poisonbadly' ? 'poison' : status}.cure`, name);
			break;
		}
		case '-damage': {
			if (!from) break; // a move's own damage goes unannounced
			ability(opts.from, of);
			if (['blacksludge', 'stickybarb', 'jabocaberry', 'rowapberry'].includes(from)) lang('damage.item', name, word(opts.from));
			// The engine calls bad poison "psn" here, so it reads as ordinary poison.
			else if (['brn', 'psn', 'tox'].includes(from)) say(`status.${STATUS[from]}.hurt`, name);
			else if (from === 'aftermath' || from === 'innardsout') lang('damage.generic', name);
			else if (from === 'chloroblast' || from === 'steelbeam') lang('damage.mindblown', name);
			else if (from === 'jumpkick') lang('damage.highjumpkick', name);
			else lang('damage.' + from, name, of || word('UNKOWN'));
			break;
		}
		case '-heal': {
			state.fainted.delete(name.mon);
			ability(opts.from, name);
			// shortcut: Cobblemon also announces a status that first appears in the HP field; the engine sends -status before that.
			if ('silent' in opts) break;
			if ('zeffect' in opts) lang('heal.zeffect', name);
			// The wisher is named, not identified: it is on the bench, where the client cannot find it either.
			else if ('wisher' in opts) lang('heal.wish', {id: toID(opts.wisher), mon: null, ours: name.ours});
			else if (!from) lang('heal.generic', name);
			else if (/^item:/.test(opts.from)) {
				lang(['leftovers', 'shellbell', 'blacksludge'].includes(from) ? 'heal.leftovers' : 'heal.item', name, word(opts.from));
			} else if (from === 'drain') { if (of) lang('heal.drain', of); }
			else lang('heal.' + from, name);
			break;
		}
		case '-sethp': if (from && !('silent' in opts)) lang('sethp.' + from); break;
		case '-item': {
			ability(opts.from, of);
			if ('silent' in opts) break;
			const item = word(args[1]);
			const source = of || word('UNKNOWN');
			if (!opts.from) lang('item.' + effect, name, item);
			else if (['magician', 'pickpocket', 'covet', 'thief'].includes(from)) lang('item.thief', name, item, source);
			else if (from === 'pickup' || from === 'recycle') lang('item.recycle', name, item);
			else if (from === 'switcheroo' || from === 'trick') lang('item.trick', name, item);
			else lang('item.' + from, name, item, source);
			break;
		}
		case '-enditem': {
			if (!name || !effect || 'silent' in opts) break;
			const item = word(args[1]);
			if ('eat' in opts) lang('item.eat', name, item);
			else if (from) lang('enditem.' + from, name, item, of || word('UNKNOWN'));
			else if (PLAIN_LOSS.has(effect)) lang('enditem.generic', name, item);
			else lang('enditem.' + effect, name);
			break;
		}
		case '-start': {
			if (!name || !effect || 'silent' in opts) break;
			const counted = /^(perish|stockpile)(\d)$/.exec(effect);
			if (from === 'reflecttype' && of) lang('start.reflecttype', name, of);
			else if (effect === 'perish3') break;
			else if (counted) lang('start.' + counted[1], name, word(counted[2]));
			else if (effect === 'dynamax') lang('start.' + (effectID(args[2]) || effect), name);
			else if (effect === 'curse') lang('start.curse', of, name);
			else lang('start.' + effect, name, word(args[2] || 'UNKOWN'));
			break;
		}
		case '-end':
			if (!name || !effect || 'silent' in opts) break;
			if (effect === 'yawn') say('status.sleep.apply', name);
			else lang('end.' + effect, name);
			break;
		case '-singleturn': if (name && effect) lang('singleturn.' + effect, name, of || word('UNKOWN')); break;
		case '-fail': {
			if (!name) break;
			if (!effect || ['burnup', 'doubleshock', 'allyswitch'].includes(effect)) lang('fail');
			else if (effect === 'shedtail') lang('fail.substitute', name);
			else if (effect === 'hyperspacefury' || effect === 'aurawheel') lang('fail.darkvoid', name);
			else if (effect === 'corrosivegas') lang('fail.healblock', name);
			else if (effect === 'dynamax') lang('fail.grassknot', name);
			else if (effect === 'unboost' && args[2]) lang('fail.unboost.single', name, word(args[2]));
			else lang('fail.' + effect, name);
			break;
		}
		case '-prepare': {
			if (!name || !effect) break;
			const shared = {shadowforce: 'phantomforce', solarblade: 'solarbeam'};
			lang('prepare.' + (shared[effect] || effect), name);
			break;
		}
		case '-terastallize': lang('terastallize', name, word(Dex.types.get(args[1]).name)); break;
		case '-transform':
			ability(opts.from, name);
			lang('transform', name, pokemon(args[1]));
			break;
		case '-waiting': lang('waiting', name, pokemon(args[1])); break;
		}
		return messages;
	}

	return {translate};
};
