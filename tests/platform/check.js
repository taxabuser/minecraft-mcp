import { execFileSync, execSync, spawn } from "node:child_process";
import { mkdirSync, mkdtempSync, realpathSync, rmSync } from "node:fs";
import { createInterface } from "node:readline";
import { tmpdir } from "node:os";
import { fileURLToPath } from "node:url";
import { join } from "node:path";

const root = fileURLToPath(new URL("../..", import.meta.url));
const temp = realpathSync(mkdtempSync(join(tmpdir(), "mcp-")));
const bin = process.env.JAVA_HOME ? join(process.env.JAVA_HOME, "bin") + "/" : "";
const windows = process.platform === "win32";
const processes = [];
const timer = setTimeout(() => { console.error("Timed out"); process.exit(1); }, 90_000);

try {
  execFileSync(`${bin}javac`, ["-d", join(temp, "classes"), join(root, "src/main/java/dev/minecraftmcp/PrivateDir.java"), join(root, "src/main/java/dev/minecraftmcp/Endpoint.java"), join(root, "tests/platform/FakeGame.java")], { stdio: "inherit" });
  mkdirSync(join(temp, "client"));
  const pack = join(temp, execSync(`npm pack --silent --pack-destination "${temp}"`, { cwd: join(root, "bridge"), encoding: "utf8" }).trim().split("\n").at(-1));
  execSync(`npm install --silent --no-audit --no-fund --prefix . "${pack}"`, { cwd: join(temp, "client"), stdio: "inherit" });
  const home = join(temp, "home");
  const start = async (folder, world, port) => {
    const cwd = join(temp, folder);
    mkdirSync(cwd, { recursive: true });
    const java = spawn(`${bin}java`, ["-cp", join(temp, "classes"), "dev.minecraftmcp.FakeGame", home, world, String(port)], { cwd, stdio: ["ignore", "pipe", "inherit"] });
    processes.push(java);
    const id = (await createInterface({ input: java.stdout })[Symbol.asyncIterator]().next()).value;
    if (!/^[0-9a-f]{8}$/.test(id)) throw new Error("The game side did not start");
    return { id, stop: () => new Promise((done) => { java.on("exit", done); java.kill(); }) };
  };
  const first = await start("game", "First", true);
  const second = await start(join("Game with é 世界", "a-long-launcher-folder-name-".repeat(3)), "Second", windows);

  const env = { ...process.env, MINECRAFT_MCP_HOME: home };
  delete env.MINECRAFT_GAME_DIR;
  const bridge = spawn("npx --no-install minecraft-mcp-bridge", { cwd: join(temp, "client"), env, shell: true, stdio: ["pipe", "pipe", "inherit"] });
  const lines = createInterface({ input: bridge.stdout })[Symbol.asyncIterator]();
  const expect = async (name, args, failed, ...words) => {
    bridge.stdin.write(JSON.stringify({ jsonrpc: "2.0", id: 1, method: "tools/call", params: { name, arguments: args } }) + "\n");
    const { result } = JSON.parse((await lines.next()).value);
    const text = result.content[0].text;
    if (!!result.isError !== failed || !words.every((word) => text.includes(word))) throw new Error(`${name} ${JSON.stringify(args)}: ${text}`);
  };
  const say = { text: "say Héllo" };
  await expect("command", say, true, "2 games are running", "First", "Second", first.id, second.id);
  await expect("state", { game: second.id }, false, '"world":"Second"');
  await expect("command", say, false, '"world":"Second"', "Héllo");
  await expect("state", { game: first.id }, false, '"world":"First"');
  await first.stop();
  await new Promise((done) => setTimeout(done, 300));
  await expect("command", say, true, "is closed", "First", second.id);
  bridge.stdin.end();
  if ((await new Promise((done) => bridge.on("exit", done))) !== 0) throw new Error("The bridge failed on exit");
  console.log("ok");
} finally {
  clearTimeout(timer);
  for (const process of processes) process.kill();
  rmSync(temp, { recursive: true, force: true, maxRetries: 5, retryDelay: 200 });
}
