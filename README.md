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
