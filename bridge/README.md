# minecraft-mcp-bridge

Connects an AI client that supports [MCP](https://modelcontextprotocol.io) to Minecraft Java. The AI can look around, act as the player, build from formulas and take screenshots.

This package is only the bridge. It needs the **Minecraft MCP** mod of the same major version, Minecraft 26.1.2 and NeoForge.

## Setup

1. Install [Node.js](https://nodejs.org) 18 or newer.
2. Download the mod JAR from [GitHub releases](https://github.com/taxabuser/minecraft-mcp/releases), put it into the `mods` folder and start the game once.
3. Add the bridge to your client.

   Claude Code:

   ```sh
   claude mcp add minecraft -- npx -y minecraft-mcp-bridge@1
   ```

   Codex, in `~/.codex/config.toml`:

   ```toml
   [mcp_servers.minecraft]
   command = "npx"
   args = ["-y", "minecraft-mcp-bridge@1"]
   startup_timeout_sec = 60
   tool_timeout_sec = 30
   ```

   Claude Desktop and most other clients:

   ```json
   {"mcpServers": {"minecraft": {"command": "npx", "args": ["-y", "minecraft-mcp-bridge@1"]}}}
   ```

   If a Windows client cannot start `npx`, use `cmd` as the command and put `/c`, `npx` before the other arguments.

4. Open a singleplayer world with commands allowed and start a new chat. Ask the AI to read `state`.

## Notes

- The bridge finds the running game. If several are running, the AI asks which one to use, and the chat stays with it. To fix the choice, set `MINECRAFT_GAME_DIR` to the folder that contains `mods` and `saves`.
- Everything stays on your computer. The bridge talks to the game through a local socket that only your user can open, or on Windows through a local port protected by a secret key.
- The AI can change and destroy things in your world, and run commands with your permissions. Keep a backup. Other players' servers are off by default.
- `MINECRAFT_MCP_PROFILE=full` shows all 20 tools instead of 6.

## License

Free for personal, non-commercial use. The source is included and open to read, but it is not an open source license: commercial use, modified versions and redistribution need [permission from the author](https://github.com/taxabuser). See `LICENSE`.

Not an official Minecraft product. Not approved by or associated with Mojang or Microsoft.
