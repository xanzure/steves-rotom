# Technical notes

How Steve's Rotom works, why it was built this way, how it was tested, and what was tried and dropped. The [README](../README.md) is the short version.

- [The problem](#the-problem)
- [Timeline in numbers](#timeline-in-numbers)
- [Architecture](#architecture)
- [Battle maths](#battle-maths)
- [The simulator](#the-simulator)
- [The search](#the-search)
- [Hidden information](#hidden-information)
- [Inside the game](#inside-the-game)
- [How strategy changes are tested](#how-strategy-changes-are-tested)
- [Tried and not included](#tried-and-not-included)
- [Decisions and trade-offs](#decisions-and-trade-offs)
- [Bugs worth remembering](#bugs-worth-remembering)
- [Known limits](#known-limits)

Win rates are for the first bot named, with 95% intervals. 50% means two bots are equally strong.

## The problem

One-on-one Pokémon battles with six Pokémon a side are hard to search for three reasons:

- **Both players choose at once.** There is no "my move, then yours", so ordinary game-tree search doesn't fit.
- **Most of the opponent's team is hidden:** unseen Pokémon, moves, items, abilities and training.
- **Luck is everywhere:** damage rolls, accuracy, critical hits and side effects.

With about nine choices each, three turns ahead is 81³, or some 530,000 lines, before counting luck.

## Timeline in numbers

| Stage | Opponent | Teams | Games | Win rate |
| --- | --- | --- | --- | --- |
| Hand-written rules, one turn ahead | max damage | random | 2,000 | 47.9% (46.0 to 49.9) |
| Same rules, battle maths corrected | max damage | random | 2,000 | 57.1% (55.2 to 59.0) |
| Search on the original engine, 2 turns deep | max damage | random | 200 | 68.0% (61.7 to 74.3) |
| Search on the new simulator, tuned | max damage | random | 400 | 89.8% (86.8 to 92.7) |
| Final version | max damage | random | 400 | 87.0% (83.8 to 90.2) |
| Final version | max damage | community-built | 400 | 89.8% (86.9 to 92.6) |

"Max damage" always picks its strongest attack. It uses the project's own damage formula, so a win comes from strategy and not from better arithmetic.

The last three rows can't be told apart: once a bot beats max damage this often, that opponent stops being a useful measure. Later progress shows up in matches against earlier versions instead.

## Architecture

| Module | Job | Depends on |
| --- | --- | --- |
| `brain` | Every decision: maths, simulator, guessing, search | Nothing from Minecraft, Cobblemon or Showdown |
| `common`, `fabric`, `neoforge` | Reads the live battle, draws Rotom, plays moves | `brain`, Cobblemon |
| `arena` | Bot matches, and checks against the real engine | `brain`, Node.js, the engine inside Cobblemon's jar |

The game and the arena both run `brain`, so the code being measured is the code that plays. The cost is an adapter on each side, and an adapter can be wrong while everything behind it is tested. That happened: see [Bugs worth remembering](#bugs-worth-remembering).

The arena runs Cobblemon's bundled copy of Pokémon Showdown in Node processes and talks to them in JSON lines. A bot is only sent what a player in its seat could see.

## Battle maths

`Damage.kt`, `Speed.kt`, `EndOfTurn.kt` and `Healing.kt` reproduce the engine's rules in Kotlin, including its rounding. Data for every move, ability and item is exported from the engine to `mechanics.tsv`, and a test fails if that file goes stale. Rules that are code in the engine are code here too.

**Check:** set up random situations in both and compare every damage roll, speed, priority, end-of-turn change and so on. Of 36,000 situations, 3 differed: two were coin flips for Shell Side Arm, and one was Wishiwashi changing form.

**Effect on real estimates,** from 250 played battles, using only public information:

| Damage we deal | Before | After |
| --- | --- | --- |
| Hits above the highest estimate | 24.8% | 0.4% |
| Average miss, in points of HP % | 10.7 | 3.4 |

The corrected version beat the old one 63.5% of the time (61.6 to 65.4, 2,000 games). Some strategy code changed at the same time, so not all of that is the maths.

## The simulator

The original engine takes about 2.1 ms to copy a battle and 1.5 ms to play a turn. That allowed about 100 lines per decision. Giving the old search 400 lines instead won 65.5% (59.3 to 71.7) against 100 lines, so speed was worth paying for.

`Simulator.kt` plays whole turns: order, attacks, switching, fainting, statuses, stat stages, hazards, weather, terrain, abilities, items and end of turn. It manages roughly 62,000 turns a second on one thread, each on a fresh copy, against about 285 for the engine.

**Check:** play the same turn in both and compare HP, status, boosts, items, PP, timers, field, legal choices and winner. Every random draw in a test case is fixed to the same fraction `u`, so an event with chance *p* happens in both programs exactly when `u < p`, whatever order they ask in. This finds small errors quickly, but never tests mixed luck such as a high roll followed by a low one.

| Teams | Turns compared | Identical |
| --- | --- | --- |
| Random | 18,014 | 99.96% |
| Community-built, first check | 12,184 | 98.33% |
| Community-built, after fixes | about 12,000 | 99.70% |

Real teams exposed rules that random ones never used, such as Aegislash changing form and Pursuit hitting a Pokémon as it leaves.

## The search

`Search.kt` is Monte Carlo tree search, three turns deep, with up to 5,000 lines per decision.

- **Simultaneous moves:** each node keeps separate statistics for each side, and both pick by UCB1. This is known as decoupled UCT. It isn't guaranteed to find the best mixed strategy. Solving a small matrix game at each node would be more principled, but costs more.
- **Luck:** a node stands for the choices that led to it, and every visit rolls new dice. A branch for each outcome would be far too many.
- **Hidden information:** lines are spread over 16 guesses at the opponent, all sharing one tree. A move has to do well against many possible teams.
- **Judging a position:** HP, Pokémon left, status, stat stages, hazards and screens, turned into a chance of winning. The weights come from [poke-engine](https://github.com/pmariglia/poke-engine).

Two changes to the search survived testing:

| Change | Games | Win rate |
| --- | --- | --- |
| Don't expect the opponent to switch to a Pokémon nobody has seen, since it is only a guess | 600 | 54.8% (51.3 to 58.3) |
| Expect the opponent to settle on its best reply sooner (exploration 0.12, ours 0.25) | 800 | 53.1% (50.2 to 56.0) |

Our own exploration was also lowered from 0.5 to 0.25. It won 63.5% at first, but only 55.5% (49.3 to 61.7) when rerun with full settings, so that gain is uncertain.

## Hidden information

Once the search was fast, hidden information became the biggest weakness. A cheating version that saw the whole opposing team won 81.5% (76.4 to 86.6) against the normal one.

**Source of guesses.** `Guesser.kt` learns from public usage statistics, turned into about 7,700 believable teams covering 880 species.

| Usage statistics against the earlier hand-written guesses | Games | Win rate |
| --- | --- | --- |
| Community-built teams, set aside for the final test | 800 | **65.1%** (62.3 to 67.9) |
| Random teams | 800 | **45.4%** (42.1 to 48.6) |

The second row matters most. The statistics describe carefully trained Pokémon, and random teams aren't trained that way. Confident knowledge did worse than a neutral guess when it didn't apply.

**The fix.** Every possible set now also exists in an untrained version. The bot starts at 50/50 and lets evidence decide for the whole team. That version won 52.1% (50.1 to 54.1, 2,000 games) on random teams, and was no worse than the statistics alone on community teams at 51.6% (49.2 to 54.0). A first version that started at 20% untrained failed the same test.

**The evidence.** `Clues.kt` uses damage dealt, damage taken, who moved first, and items that would have shown themselves by now. Sets that don't fit become less likely, never impossible, because the real set may only resemble the known ones. Checked against the opponents' true sets, 5,186 of 5,199 damage and speed clues fitted.

**No peeking.** A test replaces everything hidden in a position and checks that the bot is given exactly the same information. A deliberately cheating version fails it, which shows the test can catch a leak.

## Inside the game

- **Client side only.** The server never sends the opponent's real stats, item or ability, so the mod works out what it can from battle messages. It reads message keys and not English text, so the game's language doesn't matter.
- **Same reader in both places.** The arena translates the engine's messages into Cobblemon's, so thousands of simulated battles exercise the code that reads a live one. Compared field by field with the real battle, about 4% of 4,065 positions differed somewhere, mostly in things a player can't know.
- **Nothing lost in the move.** The mod's version against the arena's: 52.2% (48.8 to 55.6) on community teams and 48.3% (44.9 to 51.8) on random ones, 600 games each.
- **Background thread.** All thinking happens on one low-priority thread, capped at 3 seconds and usually about half a second, so the game doesn't freeze.
- **Limits on the autobattler.** It is off when the game starts. It won't fight other players unless that is turned on, with a warning, and it leaves shiny and uncaught wild Pokémon to the player.

## How strategy changes are tested

- **Paired games.** Each pair of teams is played twice with the sides swapped, and intervals are worked out over pairs. Two copies of the same bot score 49.8% (47.6 to 51.9), so neither seat has an advantage.
- **Rules first.** For the main experiments, the number of games and what would count as success were written down before running.
- **Fresh seeds.** Tuning and final numbers use different teams. Community teams are split into some to learn from, some to tune on, and some set aside for the final test. Near-identical teams stay in the same group.
- **Rerun anything promising.** With many comparisons, some look good by luck. Nearly every promising first result shrank when repeated, so the reruns are the ones quoted.
- **Know the precision.** 2,000 games give about ±2 points. Seeing a 1-point change takes about 8,000.

**A different kind of opponent.** Claude Haiku, a small language model, was asked to play like an experienced person, seeing only what is on a player's screen. The bot won 43 of 50 games before tuning and 46 of 50 after, on the same 25 pairs of teams. That difference is within luck, and a language model isn't a person, so this was a check and never a tuning target.

## Tried and not included

Most ideas didn't help. Each row was one change against the same bot without it.

### Bigger ideas

| Idea | Result | Why it was dropped |
| --- | --- | --- |
| **Win conditions.** Work out who beats whom, and reward having a Pokémon that can sweep or an answer to everything left | 49.0% (44.8 to 53.2), 400 games | No gain in six smaller tests either, even with both teams visible. Only this form was tested: using it to choose which lines to explore first was not |
| **Detecting the opponent's play style** to improve guesses | 49.2% (46.6 to 51.8), 1,000 games | The bot was told the true style, which is better than any detector could do. It still didn't help, so the detector was never built |
| **Playing differently by style.** Value hazards and status more in slow games, and stat boosts more in fast ones | 44.0% to 47.9% in four versions, 800 games each | All four scored below 50%. The version expected to be best was among the worst |
| **Guessing from published sample teams** | 60.0% (57.0 to 63.0), 800 games | It worked, but usage statistics did at least as well, cover 99% of Pokémon instead of 85%, and are free to ship |
| **Hand-written rules for likely moves** | 25.6% of hidden moves right after one was shown, against 26.9% before | No better, and tuning it further would only have taught it the arena's own teams |
| **Valuing sooner over later,** to stop it stalling with Protect | 48.8% (45.6 to 52.1) and 47.5% (43.9 to 51.1), 600 games each | Failed the rule set beforehand. A simple rule is used instead, described below |
| **A separate search tree for each guess** | 34.9% (26.7 to 43.1) with 16 trees, 126 games | Splitting the same number of lines leaves each tree too shallow |

**Clues for naming exact sets** are a special case. They made guesses more accurate (hidden items right 58% of the time instead of 42%) but didn't clearly win more: 51.3% (48.8 to 53.8). They stayed only because they reveal whether an opponent trains its Pokémon.

### Settings

| Change | Games | Win rate |
| --- | --- | --- |
| 20,000 lines instead of 5,000 | 300 | 50.7% (45.6 to 55.7) |
| Two turns deep instead of three | 400 | 42.3% (38.0 to 46.5) |
| Five turns deep instead of three | 200 | 52.0% (45.9 to 58.1) |
| Always play out all three turns, given equal time | 1,000 | 48.6% (45.9 to 51.3) |
| 4 guesses instead of 16 | 400 | 50.5% (46.3 to 54.7) |
| 48 guesses instead of 16 | 400 | 48.5% (44.1 to 52.9) |
| Stat boosts count half | 400 | 49.5% (45.3 to 53.7) |
| Boosts count less on hurt Pokémon | 400 | 49.0% (44.4 to 53.6) |
| A living Pokémon is worth more | 600 | 51.2% (47.7 to 54.7) |
| A living Pokémon is worth less | 400 | 44.8% (40.2 to 49.3) |
| That, half status and double hazards combined | 1,000 | 48.1% (45.2 to 51.0) |

"That" in the last row is a living Pokémon being worth more. The first row is also why the simulator stayed in Kotlin: by then, more speed no longer made the bot clearly stronger.

### Considered, never built

- **A Rust or C++ simulator.** It would need a separate build for each operating system, a native crash takes Minecraft down with it, and the checked maths would have to be rewritten. More speed had also stopped helping.
- **Using poke-engine directly.** It is fast and well tested, but it is written in Rust and doesn't follow Cobblemon's own changes.
- **Changing one battle in place and undoing it,** as poke-engine does. Every rule needs a matching undo, which is easy to get wrong, and copying turned out cheap enough.
- **Training a model to judge positions.** Search was expected to help sooner and to be easier to debug. This is still a natural next step.

## Decisions and trade-offs

| Decision | Why | What it gives up |
| --- | --- | --- |
| One-on-one battles only | One choice per side per turn keeps the search manageable | Doubles, which need their own targeting and search |
| Measure before improving | An early HP bug went unnoticed because no number moved | Time spent on tools before any visible feature |
| Client side only | Works on any server | Hidden stats must be estimated |
| Decision code free of Minecraft | The same code runs in the game and the arena, and tests are quick | An adapter on each side that can be wrong |
| Cobblemon's own engine as the reference | It is what the game really runs | Tied to Cobblemon's version |
| Rewrite the maths in Kotlin | The engine isn't available on a player's client | A second copy of the rules, kept honest by the random checks |
| Copy the battle for every line | Simple, and rules can't leave damage behind | Some speed |
| Borrow poke-engine's weights | Much better tuned than numbers picked by hand | They weren't tuned for this search |
| Forget everything between battles | Servers change movesets, so old knowledge can be wrong | Learning from rematches |
| Say how a battle looks in words | The search's win chance was never checked against real win rates | A precise-looking number |

## Bugs worth remembering

- **Every opponent looked nearly dead.** HP arrived as a fraction from 0 to 1 and was read as a percentage, so everything looked like a knockout. Nothing was being measured, so nobody noticed. This is why the arena was built first.
- **Tested maths behind untested parsing.** "X used Y!" was matched before "X used Y on Z!", so moves with a target were never recorded in the real game. The code behind it was tested, but the parsing wasn't. The arena now runs the same message reader as the mod.
- **Copied battles changed rules without an error.** The engine restored copies under standard rules instead of Cobblemon's. A test caught it before any result was recorded.
- **Nine turns of Protect.** When every option looked about equally good, the bot kept putting off a knockout. After the scoring change above failed, a plain rule was added: no Protect-type move twice in a row, and after three moves without an attack, only attacks or switches. It isn't always the best play. Over the same 60 games against max damage it won 85% with the rule and 90% without, too few games to tell apart.
- **Moving Rotom didn't work with a real mouse.** The first test faked the mouse button and passed. The new one sends real presses and movement.

## Known limits

- It has never been measured against people or other well-known bots. Apart from the language model, every opponent was built for this project.
- Community teams were built by experienced players. Casual teams are not represented, except loosely by random ones.
- Unseen moves are the largest remaining unknown among Pokémon already on the field. A version told their true moves, items, abilities and training won 69.3% (66.2 to 72.5). Without the moves, it won 59.2% (56.0 to 62.4).
- Terastallization and similar mechanics aren't searched.
- A few rules are simplified or missing in the simulator, such as Illusion.
- Servers that change how moves, abilities or items work are invisible to the mod.
- NeoForge has had one short battle test. Most in-game testing was on Fabric.
