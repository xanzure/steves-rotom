# Steve's Rotom

A client-side battle assistant for [Cobblemon](https://cobblemon.com/) 1.8.4 on Minecraft 1.21.1 (Fabric and NeoForge). Nothing needs to be installed on the server.

It gives advice only. It does not choose moves or play for you.

## What it does

- Shows type effectiveness and estimated damage ranges on the move selection screen.
- Suggests a move or a switch, scored one turn ahead.
- Records the moves an opponent has revealed.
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

Pass `--a` and `--b` to pick the bots: `random`, `maxdamage`, `advisor`, or `advisor-stay` (the advisor without its switching advice).

Baseline for the current one-turn advisor, 2,000 games per match, with 95% confidence intervals:

| Match | Win rate |
| --- | --- |
| Max damage vs random | 99.2% (98.7 to 99.6) |
| Advisor vs random | 98.6% (98.0 to 99.1) |
| Advisor vs max damage | 47.9% (46.0 to 49.9) |

So the advisor does not yet beat simply picking the strongest attack. That is the number to improve.

## Building

Requires Java 21.

```bash
./gradlew build
```

Jars are written to `fabric/build/libs` and `neoforge/build/libs`.

## Credits

- The scoring weights come from [poke-engine](https://github.com/pmariglia/poke-engine) by pmariglia (MIT), the engine behind the Foul Play bot. See [THIRD_PARTY_NOTICES.txt](THIRD_PARTY_NOTICES.txt).
- The battle assistant was split out of [Cobblebuddy](https://github.com/xanzure/cobblebuddy). The Gradle setup derives from [PokéNav](https://github.com/gatekeep06/Cobblenav) by gatekeep06 (MPL-2.0).

## Licence

MPL-2.0. See [LICENSE](LICENSE) and [LICENSE.txt](LICENSE.txt).
