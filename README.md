<p align="center"><img src="docs/banner.png" alt="Steve's Rotom" width="100%"></p>

Rotom floats beside your [Cobblemon](https://cobblemon.com/) battles, tells you what he would do, and can play them for you.

He looks several turns ahead on a battle simulator written for this mod, and works out what the opponent is probably hiding. Everything runs on your own computer, so nothing needs to be installed on the server.

For Cobblemon 1.8.4 on Minecraft 1.21.1, on Fabric and NeoForge. **WIP.** Download coming soon.

<p align="center">
  <img src="docs/advisor.png" alt="Rotom suggesting a switch to Scizor" width="49%">
  <img src="docs/settings.png" alt="Rotom's settings menu" width="49%">
</p>

## Installing

Put the Steve's Rotom jar in your `mods` folder, next to Cobblemon. That's it: everything he needs is inside.

On Fabric you also need [Fabric API](https://modrinth.com/mod/fabric-api), which Cobblemon already uses.

## What Rotom does

- **Advisor:** suggests a move or a switch, says why, and tells you how the battle looks.
- **Autobattler:** announces its choice, then plays it. It keeps going while the battle menu is hidden.
- **Knows when to stop:** it leaves shiny and uncaught wild Pokémon to you. It won't battle other players unless you turn that on, because some servers ban it. Check your server's rules first.
- **Stays out of the way:** drag him anywhere, resize him or hide him. His place is saved for each world and server.
- **Shows the numbers**, if you want them: damage ranges, type effectiveness and what the opponent has revealed.

## Controls

Click Rotom to open or close his menu. Change the keys under Options → Controls → Steve's Rotom.

| Action | Default key |
| --- | --- |
| Show/Hide Rotom | H |
| Toggle Autobattler | not set |
| Show/Hide the Numbers | not set |
| Export Party & PC to file | not set. Open your PC once first, so every box is loaded |

Settings, battle logs and exports are saved in the `stevesrotom` folder of your game.

## How he thinks

1. **Guess what's hidden.** He fills in the opponent's unseen Pokémon, moves, items and stats from public usage statistics, 16 different ways. Damage, turn order and items that should have shown themselves make some guesses likelier than others.
2. **Look ahead.** Monte Carlo tree search plays out up to 5,000 lines, three turns deep, across all of those guesses. Both players choose at once, so each side's choices are scored separately.
3. **Choose.** He picks the move the search kept coming back to. In testing this usually took about half a second, on a background thread so the game doesn't freeze.

## How good is he?

Every change is measured by playing thousands of battles on the Showdown engine that ships inside Cobblemon. Each pair of teams is played twice with the sides swapped, and a change to his strategy stays only if it wins more.

| Opponent | Teams | Games | Win rate (95% interval) |
| --- | --- | --- | --- |
| Always picks its strongest attack | Community-built | 400 | **89.8%** (86.9 to 92.6) |
| This mod's earlier one-turn advisor | Community-built | 400 | **87.3%** (84.1 to 90.4) |
| Always picks its strongest attack | Random | 400 | **87.0%** (83.8 to 90.2) |
| This mod's earlier one-turn advisor | Random | 400 | **82.3%** (78.6 to 85.9) |

The community teams were set aside and never used for tuning. An earlier version also won 46 of 50 games against Claude Haiku, told to play like a regular person.

# For developers

You don't need anything below here to play.

## How it is built

| Module | What it is |
| --- | --- |
| `brain` | The decision making: damage, simulator, guessing and search, in plain Kotlin with no Minecraft code |
| `common`, `fabric`, `neoforge` | The mod: feeds the brain from the live battle, draws Rotom and plays the moves |
| `arena` | Plays bots against each other, and checks the brain against the real engine |

## Running the arena

It needs [Node.js](https://nodejs.org/). Seeds make the battles repeatable.

```bash
./gradlew :arena:run --args="--a maxdamage --b random --games 200"
```

That first run unpacks the engine. `fast` also needs the usage statistics, downloaded once:

```bash
node arena/src/main/js/stats.js arena/build/showdown arena/teams/stats.json
```

Then play any two bots against each other:

```bash
./gradlew :arena:run --args="--a fast --b maxdamage --games 400 --seed 1000"
```

| Bot | What it does |
| --- | --- |
| `fast` | The search described above |
| `live` | The same search, reading the battle only through the messages the mod sees |
| `advisor` | The earlier advisor, which looks one turn ahead |
| `maxdamage`, `random` | Simple opponents to measure against |
| `search` | The first version of the search, on copies of the real engine. Much slower |
| `haiku` | Claude Haiku playing like a person. Needs the `claude` command line tool and uses your Claude plan |

## Checking the maths

Damage, speed, end-of-turn effects, recoil, healing and status rules are written in Kotlin and tested against the engine itself: random situations are set up in both, and every damage roll has to match.

| Command | What it checks |
| --- | --- |
| `./gradlew :arena:run --args="check --cases 36000"` | Single calculations. At the last full run, all but 3 of 36,000 matched |
| `./gradlew :arena:run --args="turns"` | Whole turns, played in both with the same luck. 99.96% of 18,014 ended exactly the same on random teams, and 99.70% on community teams |
| `./gradlew :arena:run --args="positions"` | How the mod's picture of a battle, made from what a player sees, compares with the real one |
| `./gradlew :arena:run --args="audit --games 250"` | Damage estimates against the damage that followed |

Move, ability and item data comes from the engine. Regenerate it after a Cobblemon update with `./gradlew :arena:exportMechanics`.

## Building from source

Requires Java 21.

```bash
./gradlew build
```

Jars are written to `fabric/build/libs` and `neoforge/build/libs`.

## Credits

- The scoring weights come from [poke-engine](https://github.com/pmariglia/poke-engine) by pmariglia (MIT), the engine behind the Foul Play bot. See [THIRD_PARTY_NOTICES.txt](THIRD_PARTY_NOTICES.txt).
- Guessing several possible opponent teams and searching each is an idea from [Foul Play](https://github.com/pmariglia/foul-play) by pmariglia (GPL-3.0). None of its code is used.
- Usage statistics come from [pkmn/smogon](https://github.com/pkmn/smogon) and are in the public domain.
- Battle mechanics and data follow [Pokémon Showdown](https://github.com/smogon/pokemon-showdown) (MIT), in the version bundled with Cobblemon.
- The mod was split out of [Cobblebuddy](https://github.com/xanzure/cobblebuddy). The Gradle setup derives from [PokéNav](https://github.com/gatekeep06/Cobblenav) by gatekeep06 (MPL-2.0).

## Licence

MPL-2.0. See [LICENSE](LICENSE) and [LICENSE.txt](LICENSE.txt).

Steve's Rotom is a fan project. It isn't affiliated with Cobblemon, Mojang, Nintendo, Game Freak or The Pokémon Company.
