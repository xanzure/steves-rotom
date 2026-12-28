# Steve's Rotom

A client-side battle assistant for [Cobblemon](https://cobblemon.com/) 1.8.4 on Minecraft 1.21.1 (Fabric and NeoForge). Nothing needs to be installed on the server.

It gives advice only. It does not choose moves or play for you.

## What it does

- Shows type effectiveness and estimated damage ranges on the move selection screen, counting abilities, items, weather, terrain, screens and hazards.
- Suggests a move or a switch, scored one turn ahead.
- Records the moves, abilities and items an opponent has revealed.
- Estimates an opponent's stats from the damage it deals and takes.
- Logs battles to `stevesrotom/battle_log.jsonl`.
- Exports your party and PC to `stevesrotom/party_export.json`.

## Keybinds

Both are unbound by default. Set them under Options → Controls → Steve's Rotom.

| Action | Notes |
| --- | --- |
| Toggle Battle Assist | Turns the overlay on or off |
| Export Party & PC to file | Open your PC once first so every box is synced |

## How it is built

| Module | What it is |
| --- | --- |
| `brain` | The decision making, in plain Kotlin with no Minecraft code |
| `common`, `fabric`, `neoforge` | The mod: feeds the brain from the live game and draws the overlay |
| `arena` | Plays bots against each other to measure how good the brain is |

## Measuring it

The arena plays full 6v6 singles battles on the Showdown engine that ships inside Cobblemon, with Cobblemon's own singles rules and random teams. Bots see only what a player could see. Each pair of teams is played twice with the sides swapped, so neither bot benefits from better teams. Seeds make every battle repeatable. It needs [Node.js](https://nodejs.org/).

```bash
./gradlew :arena:run --args="--games 2000 --seed 1000"
```

Pass `--a` and `--b` to pick the bots: `random`, `maxdamage`, `advisor`, or `advisor-stay` (the advisor without its switching advice), `search`, `fast` (the search on our own simulator, the strongest), or `haiku` (Claude Haiku playing like a person, which needs the `claude` command line tool and uses your Claude plan).

`fast` guesses the opponent's team from Smogon's public usage statistics. It narrows them down from the damage dealt, who moves first and items that would have shown themselves, and works out whether the opponent trains its Pokémon at all. Download them once, after the first run has unpacked the engine:

```bash
node arena/src/main/js/stats.js arena/build/showdown arena/teams/stats.json
```

`search` looks several turns ahead with Monte Carlo tree search on copies of the battle. It guesses what it can't see of the opponent's team, and runs only in the arena. Set `--iterations` and `--depth` to choose how much it looks ahead. `search-cheat` sees the real team and exists only as an upper limit.

Current one-turn advisor, 2,000 games per match from seed 500001, with 95% confidence intervals:

| Match | Win rate |
| --- | --- |
| Max damage vs random | 99.5% (99.2 to 99.8) |
| Advisor vs random | 99.6% (99.3 to 99.8) |
| Advisor vs max damage | 57.1% (55.2 to 59.0) |

## Checking the maths

Damage, speed, end-of-turn effects, recoil, healing and status rules are written in Kotlin and tested against the engine itself: random situations are set up in both, and every damage roll has to match.

```bash
./gradlew :arena:run --args="check --cases 36000"
./gradlew :arena:run --args="audit --games 250"
```

```bash
./gradlew :arena:run --args="turns"
```

`turns` plays whole turns in both `brain`'s simulator and the real engine with the same luck, and compares everything that is left.

`check` compares single calculations where everything is known. `audit` plays battles and compares the advisor's estimates, made with only what a player can see, with the damage that followed.

Move, ability and item data comes from the engine. Regenerate it after a Cobblemon update with `./gradlew :arena:exportMechanics`.

## Building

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
- The battle assistant was split out of [Cobblebuddy](https://github.com/xanzure/cobblebuddy). The Gradle setup derives from [PokéNav](https://github.com/gatekeep06/Cobblenav) by gatekeep06 (MPL-2.0).

## Licence

MPL-2.0. See [LICENSE](LICENSE) and [LICENSE.txt](LICENSE.txt).
