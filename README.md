# Prison

ColdMC's prison-mines plugin for Paper 1.21.11 (FastAsyncWorldEdit required; WorldGuard, Nexo,
MythicMobs and MMOCore optional). It pastes each prison schematic, boxes it in barriers, refills
its mining cube with a weighted random mix (vanilla blocks or Nexo custom blocks), pays MMOCore
Mining experience for blocks MMOCore does not list, and runs each prison as a small dungeon with
mobs, elites and rare bosses.

Build with `./build.sh`. The plugin reads generated defaults from `plugins/Prison/mines.yml` and
`raids.yml`. In-game settings live in `overrides.yml` and survive regeneration and reloads.

## Setting a dungeon spawn

All commands require `prison.admin` (operators by default). Use `/prison list` or
`/prison raid list` to find an ID. Stand on dry ground inside that dungeon, outside
the mining cube and off its surface, then face the way players should arrive.

| Action | Prison example | Raid example |
| --- | --- | --- |
| Save your position and facing | `/prison setspawn a` | `/prison raid setspawn mushroom_hollow` |
| Test the arrival | `/prison tp a` | `/prison raid tp mushroom_hollow` |
| Restore the generated spawn | `/prison unsetspawn a` | `/prison raid unsetspawn mushroom_hollow` |

Changes apply immediately. Each spawn stores `[x, y, z, yaw, pitch]` under `<id>.spawn` for a
mine or `raids.<id>.spawn` for a raid. Refills move miners to the current prison spawn.
The console can append an exact online player name to either `tp` command for menu travel.
For example, `prison raid tp mushroom_hollow Alex` sends Alex to Mushroom Hollow.

Use `/prison help` for building, marking mining cubes, setting bosses and reloading.
