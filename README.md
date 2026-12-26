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
