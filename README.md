<p align="center"><img src="docs/banner.png" alt="Steve's Rotom" width="100%"></p>

A game-playing AI for [Cobblemon](https://cobblemon.com/), a Pokémon mod for Minecraft. It runs Monte Carlo tree search over a battle simulator written from scratch in Kotlin, infers what the opponent is hiding, and lives in the game as a small animated Rotom who gives advice or plays for you.

**Kotlin · Java · JavaScript · Minecraft 1.21.1 · Fabric and NeoForge**

**[Download on CurseForge](https://www.curseforge.com/minecraft/mc-mods/steves-rotom)**

<p align="center"><img src="docs/demo.gif" alt="Rotom giving advice, battling by himself, then zapping away and coming back" width="100%"></p>

## Highlights

- **Beats a greedy bot in 89.8% of games** and the project's own one-turn advisor in 87.3%, on teams set aside for the final test.
- **A simulator about 200 times faster than the original engine**, at roughly 62,000 turns a second. 99.96% of 18,014 random-team turns ended exactly as they did in the real engine.
- **Plays fair.** It uses only what a player could see. A test changes the hidden information and checks that its decision stays the same.
- **Strategy changes are measured** over hundreds or thousands of paired games with confidence intervals. Most ideas didn't help, and were dropped.

## The problem

A Pokémon battle is a hard game to search. Both players choose at the same time, most of the opponent's team is hidden, and damage, accuracy and side effects are random. With about nine choices each, three turns ahead is already some 530,000 lines before counting luck.

The first version of this project scored moves one turn ahead with hand-written rules. Measured properly, it won **47.9%** against a bot that just picks its strongest attack. Everything below came from fixing that.

## How it works

```mermaid
flowchart LR
    A[Battle messages<br/>and visible state] --> B[Tracker]
    B --> C[Guesser<br/>16 possible opponents]
    C --> D[Tree search<br/>up to 5,000 lines]
    E[Simulator] <--> D
    D --> F[Advice or move]
```

1. **Track.** The mod rebuilds the battle from the messages the game shows a player, including things it is never told directly, like how long the rain has left.
2. **Guess.** Unseen Pokémon, moves, items and stats are filled in from public usage statistics, 16 different ways. Damage taken, turn order and items that should have shown themselves by now make some guesses likelier than others.
3. **Search.** Monte Carlo tree search looks three turns deep across all the guesses. Each side's choices are scored separately, because neither player sees the other's move first.
4. **Act.** The search runs on a background thread, usually for about half a second, so the game doesn't freeze.

| Module | What it is |
| --- | --- |
| `brain` | Damage, simulator, guessing and search. Plain Kotlin, with no Minecraft code |
| `common`, `fabric`, `neoforge` | The mod: feeds the brain from the live battle, draws Rotom and plays the moves |
| `arena` | Plays bots against each other, and checks the brain against the real engine |

Keeping `brain` free of Minecraft means the same code plays in the game and in thousands of test battles.

## Results

| Opponent | Teams | Games | Win rate (95% interval) |
| --- | --- | --- | --- |
| Always picks its strongest attack | Community-built | 400 | **89.8%** (86.9 to 92.6) |
| Earlier one-turn advisor | Community-built | 400 | **87.3%** (84.1 to 90.4) |
| Always picks its strongest attack | Random | 400 | **87.0%** (83.8 to 90.2) |
| Earlier one-turn advisor | Random | 400 | **82.3%** (78.6 to 85.9) |

Each pair of teams is played twice with the sides swapped, so neither bot gains from better teams. The community teams were never used for tuning. These are all bots from this project: it hasn't been measured against people or other well-known bots.

### What the measurements taught me

- **Better guesses beat more thinking.** Four times the search gave no clear gain, but guessing from usage statistics won 65.1% (62.3 to 67.9) against the version without them.
- **The same change made it worse elsewhere.** On random teams it dropped to 45.4%, because it assumed every opponent was carefully trained. It now works out which kind it is facing, and wins 52.1% (50.1 to 54.1) there.
- **Test the cheap version first.** Detecting the opponent's play style sounded promising, so I first told the bot the true answer. It didn't win any more, so the detector was never built.

**[Technical notes](docs/TECHNICAL.md)** has the design decisions, trade-offs, every major test, and the ideas that were tried and dropped.

## Checking it against the real engine

Cobblemon runs battles on Pokémon Showdown's engine. Random situations are set up in both that engine and `brain`, and the results are compared.

| Command | What it checks |
| --- | --- |
| `./gradlew :arena:run --args="check --cases 36000"` | Single calculations. At the last full run, all but 3 of 36,000 matched |
| `./gradlew :arena:run --args="turns"` | Whole turns, played in both with the same luck. 99.96% of 18,014 ended exactly the same on random teams, and 99.70% on community teams |
| `./gradlew :arena:run --args="positions"` | How the mod's picture of a battle, made from what a player sees, compares with the real one |
| `./gradlew :arena:run --args="audit --games 250"` | Damage estimates against the damage that followed |

Move, ability and item data comes from the engine. Regenerate it after a Cobblemon update with `./gradlew :arena:exportMechanics`.

## Try it

Requires Java 21.

```bash
./gradlew build
```

To just play, get him from [CurseForge](https://www.curseforge.com/minecraft/mc-mods/steves-rotom). When you build him yourself, the jars are written to `fabric/build/libs` and `neoforge/build/libs`. Put the right one in your `mods` folder next to Cobblemon 1.8.4 or newer. Everything he needs is inside.

To run battles between bots you also need [Node.js](https://nodejs.org/). The first run unpacks the engine, and the second command downloads the usage statistics:

```bash
./gradlew :arena:run --args="--a maxdamage --b random --games 200"
node arena/src/main/js/stats.js arena/build/showdown arena/teams/stats.json
./gradlew :arena:run --args="--a fast --b maxdamage --games 400 --seed 1000"
```

`fast` is the search, `live` is the same search reading the battle only through the mod's messages, and `advisor`, `maxdamage` and `random` are the opponents above. Seeds make the battles repeatable.

## Credits

- Rotom, his animations, the menu and the banners are pixel art by [xanzure](https://github.com/xanzure).
- The scoring weights come from [poke-engine](https://github.com/pmariglia/poke-engine) by pmariglia (MIT), the engine behind the Foul Play bot. See [THIRD_PARTY_NOTICES.txt](THIRD_PARTY_NOTICES.txt).
- Guessing several possible opponent teams and searching each is an idea from [Foul Play](https://github.com/pmariglia/foul-play) by pmariglia (GPL-3.0). None of its code is used.
- Usage statistics come from [pkmn/smogon](https://github.com/pkmn/smogon) and are in the public domain.
- Battle mechanics and data follow [Pokémon Showdown](https://github.com/smogon/pokemon-showdown) (MIT), in the version bundled with Cobblemon.
- The mod was split out of [Cobblebuddy](https://github.com/xanzure/cobblebuddy). The Gradle setup derives from [PokéNav](https://github.com/gatekeep06/Cobblenav) by gatekeep06 (MPL-2.0).

## Licence

MPL-2.0. See [LICENSE](LICENSE) and [LICENSE.txt](LICENSE.txt).

Steve's Rotom is a fan project. It isn't affiliated with Cobblemon, Mojang, Nintendo, Game Freak or The Pokémon Company.
