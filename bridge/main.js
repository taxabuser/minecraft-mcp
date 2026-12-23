#!/usr/bin/env node
import { resolve } from "node:path";
import { version } from "./game.js";
import { serve } from "./server.js";

if (process.argv.includes("--version")) {
  console.log(version);
} else {
  if (process.stdin.isTTY) console.error("This is an MCP server. Add it to your AI client, see the package README. Press Ctrl+C to quit.");
  const { MINECRAFT_GAME_DIR: folder, MINECRAFT_MCP_PROFILE: profile } = process.env;
  if (folder) process.env.MINECRAFT_GAME_DIR = resolve(folder);
  process.stdout.on("error", () => process.exit());
  await serve(process.stdin, process.stdout, { full: profile === "full" });
}
