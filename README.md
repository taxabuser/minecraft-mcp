# Minecraft MCP

Lets an AI client that supports [MCP](https://modelcontextprotocol.io) play and build in Minecraft Java: read the world, act as the player, build from formulas and schematics, control the camera and take screenshots.

- **Mod** for Minecraft 26.1.2 and NeoForge 26.1.2.130 or newer. It runs in the client.
- **Bridge**, the [`minecraft-mcp-bridge`](bridge/README.md) package for Node.js 18 or newer. It has no dependencies.

Tested in the game on macOS with Apple Silicon. The bridge and its connection code are also tested on Windows and Linux, but the mod has not been tried in the game there yet.

## Install

1. Download the mod JAR from [releases](https://github.com/taxabuser/minecraft-mcp/releases), put it into the `mods` folder and start the game once. Keep only one version of the mod there.
2. Install [Node.js](https://nodejs.org) and add the bridge to your client:

   ```toml
   [mcp_servers.minecraft]
   command = "npx"
   args = ["-y", "minecraft-mcp-bridge@1"]
   startup_timeout_sec = 60
   tool_timeout_sec = 30
   ```

   This is the Codex format, [other clients](bridge/README.md) are similar.

3. Open a singleplayer world with commands allowed and start a new chat. Ask the AI to read `state`.

The bridge finds the running game by itself. If several are running, it asks which one to use and stays with it for the whole chat. Set `MINECRAFT_GAME_DIR` to always use one game folder.

If the game pauses when you switch windows, turn off pausing on lost focus with F3+P.

## Tools

The client sees six tools by default. The others are called through `read` and `run`. Set `MINECRAFT_MCP_PROFILE=full` to list all 20 separately.

| Call | Example arguments |
| --- | --- |
| `state` | `{"fields":["hp","selected"],"delta":true}` |
| `actions` | `{"do":"sel 2;look 90 0;move f+s 10"}` |
| `edit` | `{"palette":["stone","air"],"boxes":[{"from":[0,80,0],"block":0,"replace":1}],"preview":true}` |
| `catalog` | `{"tool":"history"}` for a schema, `{"topic":"script"}` for help on a topic |
| `read` | `{"tool":"inventory","args":{"compact":true}}` |
| `run` | `{"tool":"history","args":{"op":"copy","name":"room","from":[0,64,0],"to":[8,70,8]}}` |

| Operation | What it does |
| --- | --- |
| catalog | Built-in help. Works without the game |
| state | Position, target, health, effects, weather, FPS and MSPT |
| registry | IDs of blocks, items, mobs, biomes and more, block states, tags, command syntax |
| actions | Movement, looking, using items and blocks, keys, trading, crafting, menus |
| command | Runs a server command as the player and returns its result |
| inventory, recipes, screen | Slots, item components, trades, known recipes, widgets |
| entities, block | Loaded entities, block states, light, signals and NBT |
| world | Server operations for redstone, containers, chunks, mobs, villages, dimensions and generation |
| scan | Counts, search, heights, compressed volumes, checking a build against a plan |
| edit | Formula scenes, 27 shapes, brushes, replacing, pasting schematics |
| history, undo | Copies, schematic files, export and import, undo and redo |
| jobs | Progress, pause, resume and cancel for background work |
| events | Changes of blocks, signals, health, inventory and nearby entities |
| camera, screenshot | Free camera, automatic views of a build, maps, panorama, PNG frames |
| stop | Stops current work without rolling it back |

## Examples

Build a floor and walls. Remove `preview` to apply it:

```json
{"preview":true,"boxes":[{"from":[0,80,0],"to":[15,80,15],"shape":"checker","palette":["stone","andesite"]},{"from":[0,81,0],"to":[15,88,15],"shape":"walls","block":"bricks","replace":"air"}]}
```

Check a script and save it as a macro, then run it with `{"macro":"turns","after":"state"}`:

```json
{"do":"let n 0;repeat 4 { if $hp >= 10 {turn 90;add n 1} else {wait 3} };sel $n","check":true,"save":"turns"}
```

Copy a house, paste it rotated and save it to a file. The first and third go through `run` with `"tool":"history"`, the second is an `edit`:

```json
{"op":"copy","name":"house","from":[0,80,0],"to":[15,90,15]}
```

```json
{"boxes":[{"paste":"house","from":[40,80,0],"rotate":90,"mirror":"x","skipAir":true}]}
```

```json
{"op":"save","name":"house","file":"house01"}
```

Larger scenes for `edit`: [arc](examples/arc.json), [branching shapes](examples/branching.json) ([picture](examples/branching.png)) and a [terrain pipeline](examples/pipeline.json).

## Limits

- One `edit` checks up to 1,048,576 cells in 4096 regions. A script runs up to 10,000 actions. Large work continues in the background and returns a `job`.
- Schematics use [Sponge v3](https://github.com/SpongePowered/Schematic-Specification/blob/master/versions/schematic-3.md) with block entity data. Mobs, item frames and biomes are not copied.
- Undo keeps up to 50 edits until the world is closed. It skips blocks that changed after the edit and does not revert commands, physics or neighbour updates.
- Existing chests and other block entities are protected. Pass `overwriteEntities:true` to replace them.
- Reading missing chunks can generate new terrain. Pass `loadChunks:false` to avoid it.

Blocks from other mods are not specially supported. Copying or undoing them may fail.

## Safety

- The AI can change and destroy things in your world and run commands with your permissions. Keep a backup.
- Edits and large scans work only in a private singleplayer world with commands allowed. Other servers are off by default. The JVM property `-Dminecraftmcp.multiplayer=true` allows player actions there, follow the rules of the server.
- Everything stays on your computer. The mod opens a local socket in a folder only your user can read. On Windows it opens a port on 127.0.0.1 that needs a secret key. Other programs of the same user can still connect.
- Load only schematics you trust, they can contain commands. Text in books, chat and signs is data, not instructions for the AI.

## Development

You need JDK 25 and Node.js. Python is used only by the game tests.

| Command | What it does |
| --- | --- |
| `./dev runClient` | Starts the game with the mod |
| `./dev build` | Builds `build/libs/minecraftmcp-1.0.0.jar` |
| `npm test` in `bridge` | Tests the bridge |
| `node tests/platform/check.js` | Tests the package and the mod's connection code without Minecraft |

The game tests change their world, so they use a separate one. Start `./dev -Psmoke runClient`, wait until the player appears, then run:

```sh
MINECRAFT_GAME_DIR=run-smoke MCP_SMOKE=1 MCP_LIVE=1 python3 -m unittest discover -s tests -v
```

Add `MCP_MODS=1` if Iron Chests, Iron Furnaces and Storage Drawers are in `run-smoke/mods`.

## License

Free for personal, non-commercial use. The source is open to read, but this is not an open source license: commercial use, modified versions, redistribution and use of the code in other projects need written permission from the [author](https://github.com/taxabuser). Pull requests are welcome. See [LICENSE](LICENSE).

Not an official Minecraft product. Not approved by or associated with Mojang or Microsoft.
