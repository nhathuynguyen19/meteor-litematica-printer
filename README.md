# Meteor Litematica Printer

A [Meteor Client](https://meteorclient.com/) addon for **Minecraft 1.21.11 (Fabric)**
that places blocks from your enabled [Litematica](https://modrinth.com/mod/litematica)
schematic placement around you, using blocks from your hotbar.

Works in single-player, LAN-open worlds, and on servers (the single-player
limitation was removed in v0.1.2). It contains no anti-cheat bypass: placement
goes through Meteor's normal block-placement interaction at normal reach, and it
never breaks or replaces a non-replaceable block.

## Required mods (Minecraft 1.21.11)

Put all of these in your `mods` folder:

| Mod | Version for 1.21.11 |
| --- | --- |
| Fabric Loader | 0.18.2 or newer |
| Meteor Client | 1.21.11 dev build (1.21.11-SNAPSHOT line) |
| Litematica | 0.26.17 |
| MaLiLib | 0.27.21 |
| Meteor Litematica Printer | this addon's jar from `build/libs/` |

Java 21 is required.

## Usage

1. Load a schematic in Litematica and enable its placement at the position you
   want to build.
2. Put the blocks the schematic needs into your **hotbar**.
3. Open the Meteor menu, go to **World → Litematica Printer**, and enable it.
4. Enable **auto-route** (on by default) and the player walks at normal
   speed toward the nearest unplaced schematic block, placing bottom-up,
   nearest first, as blocks come into reach. Only hotbar items are used
   (no auto-transfer from the main inventory).

### Settings

- **range** — maximum placement distance (default 4.5).
- **blocks-per-tick** — how many blocks to place per placement tick (default 1).
- **delay** — ticks to wait between placement ticks (default 2).
- **rotate** — rotate towards the placed block like a normal right-click.
- **auto-route** — walk toward the nearest unplaced block (straight-line
  steering with normal forward/jump keys; no pathfinding, scaffolding, or
  digging, so walls/holes can block it).

### Limitations (v0.1.5)

- Only fills air / replaceable positions; wrong blocks already placed are left
  alone (no breaking).
- If the current block type already matches the schematic, it is left alone
  even if facing/half/axis differ; placed orientation follows normal placement
  rules instead of forcing the exact schematic block state.
- Blocks with no item form (water, lava, fire, portals, ...) are skipped.
- Items must be on the hotbar; the mod does not pull stacks from the main
  inventory (by user request) and warns in chat when a needed block is
  missing from the hotbar.

## Building

```sh
./gradlew build
```

The addon jar is written to `build/libs/meteor-litematica-printer-0.1.2.jar`
(the `-sources.jar` next to it is not needed in `mods`).

Versions are pinned in `gradle.properties`: Minecraft 1.21.11, Yarn
1.21.11+build.6, Fabric Loader 0.18.4, Meteor Client 1.21.11-SNAPSHOT,
Litematica 0.26.17, MaLiLib 0.27.21, Fabric Loom 1.13.6.

## License

GPL-3.0-or-later, matching Meteor Client. See `LICENSE`.

## Debug log (v0.2.32+)

With `debug` ON, every INFO/WARN/ERROR debug line is saved on the
tester's machine to `logs/meteor-litematica-printer-debug.log` inside
the Minecraft folder. The file is **overwritten each time the module
is turned ON**, so one file = one test run, and each line is flushed
immediately. The same lines also go to `logs/latest.log`
(filter: `MeteorLitematicaPrinter`). No player name, server address,
or account info is logged.

Read it live from a terminal while testing (PowerShell on Windows):

```powershell
Get-Content "$env:APPDATA\.minecraft\logs\meteor-litematica-printer-debug.log" -Wait -Tail 100
```

Errors/warnings only, after a test:

```powershell
Select-String -Path "$env:APPDATA\.minecraft\logs\meteor-litematica-printer-debug.log" -Pattern 'ERROR|WARN|PLACE_BLOCKED|BUILDING_BUT_NOT_PLACING'
```

If the launcher uses a custom game directory, use that folder instead
of `$env:APPDATA\.minecraft` — the exact path is printed in the file
header and in the in-game message when the module is turned on.

## Guided debug testcases (v0.2.37)

One practical testcase per suspected cause. Set `debug-testcase` to the
number, turn the module off/on, do exactly the one action printed in
chat, and read `TESTCASE_RESULT` (measured snapshot + verdict) in the
debug log. Each testcase runs ONE attempt, then auto-stops; no retry
inside a testcase. `0` = normal building.

| TC | Cause | Quan does |
|---|---|---|
| 1 | Manual baseline | Building OFF, place 1 block by hand at the spot |
| 2 | Look direction | Head turned 90-180° away from pink block, build key once |
| 3 | Packet order/speed | Face pink block, build key once (single slow attempt) |
| 4 | Reach / line-of-sight | Stand near max range, face pink block, build key once |
| 5 | Face / block-state | Support is chest/door/button if possible, no sneak, build key once |
| 6 | Hotbar desync | Directional block in hotbar, different slot selected, build key once |
| 7 | Movement | Keep walking, build key once while moving |
| 8 | Protection/claim | Same spot as TC1, build key once |
| 9 | Version/protocol | Build key once on server; repeat in singleplayer to compare |

Measured per attempt: head-vs-target yaw/pitch delta, eye-to-hit
distance, support block + clickable, hit face, slot before/after swap,
main-hand item/count before/after, horizontal speed, onGround,
sneaking, delay, ticks since last place, interact tick delta,
singleplayer vs server, and server confirm/reject outcome.

## No hotbar swap for normal blocks (v0.2.38, aim-by-schematic-direction in v0.2.39)

Quan confirmed 26/12 22:31: every placed block appears then disappears
(server rejects, `placed=0` in his screenshot), and the hotbar must not
swap items. Hold the correct block first: normal blocks are placed only
at schematic positions matching the block already in hand, with no slot
change. Only directional blocks (facing / horizontal-facing / axis,
e.g. piston, observer) may swap the selected hotbar slot, and then the
mod waits for a later attempt instead of swapping and placing in the
same tick. Log events: `HELD_ITEM_MISMATCH_NO_SWAP`,
`SLOT_SWAP_DIRECTIONAL_WAIT`, `PLACE_ATTEMPT ... directional=...`.

Aim follows the schematic direction (Quan 22:32): the schematic is only
the model to look at; the real block is placed on the server at the same
position, of the same type, and with the same direction. For directional
blocks the mod simulates vanilla `getPlacementState` for each visible
support face and aim point on it, and only places when the simulated
facing/horizontal-facing/axis/half equals the schematic state
(`PLACE_ATTEMPT ... desiredState=... simulatedState=...`). If no aim
from the current position can produce that direction, it does not place
the block wrong (`ORIENTATION_NOT_REACHABLE_FROM_HERE`) - move to another
side and it becomes placeable.

v0.2.39 supersedes the first 0.2.38 jar sent to Discord (that build had
no-swap but not yet aim-by-schematic-direction).
