# Prison

ColdMC's prison-mines plugin for Paper 1.21.11 (FastAsyncWorldEdit required; WorldGuard, Nexo,
MythicMobs, Vault and MMOCore optional). It pastes each prison schematic, boxes it in barriers, refills
its mining cube with a weighted random mix (vanilla blocks or Nexo custom blocks), pays MMOCore
Mining experience for blocks MMOCore does not list, and runs each prison as a small dungeon with
mobs, elites and rare bosses.

Build with `./build.sh`. The plugin reads generated defaults from `plugins/Prison/mines.yml` and
`raids.yml`. In-game settings live in `overrides.yml` and survive regeneration and reloads.

## Prison 1.3 gameplay

Use `/prison edit [id]` with `prison.admin` for the paged editor. The three pages cover 92
prisons and ten raids. Click a location to visit, set or restore its arrival point or awaken
a boss. Mines also have controls to fill a WorldEdit selection, refill or remove a mining
area and change guardians. Changes require a confirmation click. Mark the mining areas
manually. Nothing activates historical automatic cubes.

| Player command | What it does |
| --- | --- |
| `/prison mines` | Browse mining areas, today's effects and personal ranks. Click an unlocked mine to travel. |
| `/prison progress [id]` or `mastery [id]` | Check blocks mined, open areas and mastery. |
| `/prison prestige` | Check mastery and the next permanent mining bonus. Use `/prison prestige confirm` to reset. |
| `/prison raids` | Visit any shared Raid Dungeon at any time. See its boss, cache and modifier. |
| `/prison chest` | Open the same personal cache as a chest or barrel in the current raid. |
| `/prison contracts` and `/prison weekly` | Track automatic mining, looting and boss goals. |
| `/prison collect` | Withdraw up to a stack of banked gold in survival or adventure mode inside a dungeon. |
| `/prison rush` and `/prison modifiers` | Check Golden Rush timing and the local daily effect. |

By default 128 verified breaks unlock the next marked mine. Expert requires 512 and
Master 2,048 in the same mine. Every rank improves the chance of uncovering a short
vein of bonus gold in adjacent blocks. Follow the sparks and coordinates before refill.
Golden Rush lasts ten minutes every two hours from midnight UTC. It doubles vein odds
and banks one extra ingot every 32 eligible breaks. Check `gameplay.yml` to tune these
values. Modifiers rotate among three effects for mines and three for raids each UTC day.

Every raid has one personal cache per account per UTC day. Claiming requires an empty
slot. Caches never store loot in world containers. Progress, claims and banked gold use
the player's persistent data. Daily contracts reset at midnight UTC and weeklies each
Monday. Switching character profiles on the same account does not refresh rewards.

## Coins and prestige

Inside a marked mining area, verified survival and adventure breaks pay Coins through
Vault. Vanilla and Nexo drops are suppressed. Duplicate break reports share one payment.
The default rate starts at 0.20 Coins per block and adds 0.02 per prison in the original
ordering. Change the rates and prestige cap under `mining-coins` in `gameplay.yml`.
The plugin batches payments once per second per active miner. Pending amounts and
fractions live in player data. If a deposit fails, mine again or run `/prison collect`
inside a dungeon to retry. Keep a working Vault economy installed for automatic payment.

Master all 92 prisons and confirm a prestige to reset the mining counts and unlocks.
Each level permanently adds 5% of the base rate up to ten levels. Raid access, cache
claims, balances, gold, daily and weekly progress survive. Unlocks still skip unmarked mines.

## Installing the raid encounters

Install the normal guardians from `mythic/coldmc_prison_raids.yml` into
`plugins/MythicMobs/Mobs/`. Copy the complete `mythic/Packs/PrisonWorldVariants/`
folder into `plugins/MythicMobs/Packs/` alongside the jar update.

On first install copy `mythic/spawners/prison_*.yml` to the server's
`plugins/MythicMobs/spawners/` directory. MythicMobs reads one spawner per file. It owns these files, including
staff moves. Preserve them on future upgrades. Each raid has four points named
`prison_<raid>_boss` and `prison_<raid>_guard1` through `guard3`. Use the raid editor
or stand at the intended feet position and enter
`/prison raid movespawner mushroom_hollow guard1`. List the positions and mob counts
with `/prison raid spawners mushroom_hollow`. Existing mobs stay in place until the
next spawn. Both commands require `prison.admin`.

Keep `UseTimer: false`, both radii zero in YAML, and one mob per point. MythicMobs
5.11.2 reads a vertical radius of zero as one. With a horizontal radius of zero,
both values keep the spawn fixed. Prison activates the native spawners from
its occupancy check. MythicMobs applies its conditions,
warmup, cooldown and mob count. Native activation is gated to prevent a second timer
bypassing the fight limits. Guards activate within 32 blocks and bosses within 56.
The raid stays open when a point is missing, obstructed or outside loaded terrain.

Run `/usr/bin/python3 tools/raid_templates.py [server-directory]` with PyYAML to regenerate
both sets after a base rebalance. Each base ID in `gameplay.yml` maps to a separate
`worldvariant_<id>` mob. Each copy declares 10× health, 2× damage and a Minecraft
scale of 4.0. The pack omits quest hooks, repeating skill timers and minions.
Prison checks the full scaled hitbox before spawning and never force-loads terrain.
Regular prison guardians keep base stats and size. Missing templates leave raids accessible.
Use `/prison raid status [id]` to check availability and `/prison raid boss <id>` to
attempt an immediate spawn using the same safety checks, limits and cooldowns.

A shared boss may awaken on nearby loaded ground while a survival or adventure player
is present. At most one per raid and three total can be active by default. Bosses warn
twice before a slowing pulse. Hit the boss and stay alive within 64 blocks inside its
raid for credit. The world saves a 45-minute cooldown on defeat. After 60 seconds
empty the encounter is removed without a defeat reward. Entry never depends on a
boss, rank, time or party. The plugin adds no HUD, repeating placeholder or chunk ticket.

## Server performance in 1.3.1

Prison reads the starting layout before players can mine. It reads the large floor file
on the first build that needs it. A worker handles reload parsing, selection scans,
schematic work and atomic edits to `overrides.yml`. Wait for the confirmation before
issuing another edit. A rejected edit leaves the previous settings in place.

`/prison reset all` queues each marked mine once. One refill runs at a time.
Prison waits for the destination chunk asynchronously before lifting a miner.
A failed lift prevents the fill. Automatic failures wait 30 seconds before retrying.
`/prison cancel` clears waiting refills and lets an active fill finish.

Entity checks, player inventory and progress, Nexo lookups, MythicMobs activation
and Vault payments run on the server thread. Simultaneous mine waves are spread
over successive ticks. Routine payments process up to eight miners per tick.
Quitting, collecting and shutting down flush outstanding payments immediately.

`/prison reload` validates the gameplay settings before replacing them. It clears live
encounters and temporary vein markings. A jar change needs a full server restart.
Run `./build.sh && ./tests/run.sh` for the offline suite with the generated data,
Java 21 and the server's test libraries. Tests write only to the ignored build directory.

## Setting a dungeon spawn

Spawn and administration commands require `prison.admin` (operators by default). Use `/prison list` or
`/prison raid list` to find an ID. Stand on dry ground inside that dungeon, outside
the mining cube and off its surface, then face the way players should arrive.

| Action | Prison example | Raid example |
| --- | --- | --- |
| Save your position and facing | `/prison setspawn a` | `/prison raid setspawn mushroom_hollow` |
| Test the arrival | `/prison tp a` | `/prison raid tp mushroom_hollow` |
| Restore the generated spawn | `/prison unsetspawn a` | `/prison raid unsetspawn mushroom_hollow` |

Changes apply when the save succeeds. Each spawn stores `[x, y, z, yaw, pitch]` under `<id>.spawn` for a
mine or `raids.<id>.spawn` for a raid. Refills move miners to the current prison spawn.
The console can append an exact online player name to either `tp` command for menu travel.
For example, `prison raid tp mushroom_hollow Alex` sends Alex to Mushroom Hollow.

Use `/prison help` for building, marking mining cubes, setting bosses and reloading.
