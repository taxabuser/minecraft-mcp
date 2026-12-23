import assert from "node:assert/strict";
import { mkdirSync, mkdtempSync, realpathSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { PassThrough } from "node:stream";
import { setTimeout as pause } from "node:timers/promises";
import { after, test } from "node:test";
import { Game, locate } from "../game.js";
import { serve } from "../server.js";
import { Tools } from "../tools.js";
import { startGame, transports } from "./fake-game.js";

const temp = realpathSync(mkdtempSync(join(tmpdir(), "mcp-")));
after(() => rmSync(temp, { recursive: true, force: true }));
let count = 0;
const folder = (...names) => {
  const dir = join(temp, String(count++), ...names);
  mkdirSync(dir, { recursive: true });
  return dir;
};
const open = (dir) => {
  const game = new Game(() => ({ fixed: dir }));
  const tools = new Tools(game);
  return { game, call: async (name, args = {}, signal) => {
    const { content, isError = false, _meta } = await tools.invoke(name, args, signal);
    return { text: content[0].text, content, failed: isError, rejected: _meta?.rejected ?? false };
  } };
};

for (const transport of transports) {
  test(`${transport}: thousands of parallel calls share one connection`, async () => {
    const dir = folder();
    const fake = await startGame(dir, transport, { answer: async ({ arguments: { pos } }) => (await pause(pos[0] % 7), pos) });
    const { game, call } = open(dir);
    const replies = await Promise.all(Array.from({ length: 2000 }, (_, i) => call("block", { pos: [i, 2, 3] })));
    replies.forEach(({ text }, i) => assert.equal(text, `[${i},2,3]`));
    assert.equal(fake.connections, 1);
    game.close();
    await fake.stop();
  });

  test(`${transport}: a large reply and a folder too long for a socket address`, async () => {
    const dir = folder("Game with é 世界", "a-long-launcher-folder-name-".repeat(4));
    const fake = await startGame(dir, transport, { answer: () => "é🍎".repeat(1_000_000) });
    const { game, call } = open(dir);
    const { text } = await call("screen");
    assert.equal(text.length, 3_000_002);
    game.close();
    await fake.stop();
  });

  test(`${transport}: errors, lost connection and restart`, async () => {
    const dir = folder();
    let answer = () => { throw new Error('No "blöck"'); };
    let fake = await startGame(dir, transport, { answer: (request) => answer(request) });
    const { game, call } = open(dir);
    assert.deepEqual(await call("screen").then(({ text, failed, rejected }) => [text, failed, rejected]), ['No "blöck"', true, false]);
    answer = () => new Promise(() => {});
    const hanging = call("command", { text: "say hi" });
    await pause(50);
    await fake.stop();
    const { text, rejected } = await hanging;
    assert.match(text, /disconnected; check state/);
    assert.equal(rejected, false, "the command may have run");
    const closed = await call("screen");
    assert.match(closed.text, /Start Minecraft MCP/);
    assert.equal(closed.rejected, true);
    fake = await startGame(dir, transport);
    assert.equal((await call("block", { pos: [1, 2, 3] })).failed, false);
    game.close();
    await fake.stop();
  });

  test(`${transport}: another protocol version`, async () => {
    const dir = folder();
    const fake = await startGame(dir, transport, { hello: { protocol: 4, version: "9.9" } });
    assert.match((await open(dir).call("state")).text, /versions differ, mod 9\.9/);
    await fake.stop();
  });

  test(`${transport}: a chat stays with its game`, async () => {
    const home = folder();
    mkdirSync(join(home, "games"));
    Object.assign(process.env, { MINECRAFT_MCP_HOME: home, MINECRAFT_GAME_DIR: "" });
    const launch = (id, dir) => {
      writeFileSync(join(home, "games", id), dir);
      return startGame(dir, transport, {
        hello: { world: `World ${id}` },
        answer: async ({ name, arguments: args }) => {
          assert.ok(!("game" in args), "the game id must not reach the mod");
          if (name === "inventory") await pause(200);
          return id;
        },
      });
    };
    const chat = () => {
      const game = new Game(locate);
      const tools = new Tools(game);
      return async (name, args = {}) => {
        const { content, isError = false } = await tools.invoke(name, args);
        return isError ? `ERROR ${content[0].text}` : content[0].text;
      };
    };
    const [dirA, dirB] = [folder(), folder()];
    const call = chat();
    assert.match(await call("state"), /ERROR Start Minecraft with/);

    let a = await launch("aa", dirA);
    assert.deepEqual(await Promise.all([call("state"), call("state")]), ['"aa"', '"aa"']);
    assert.equal(a.connections, 1);
    const b = await launch("bb", dirB);
    assert.equal(await call("state"), '"aa"');

    await a.stop();
    const closed = await call("command", { text: "fill 0 0 0 9 9 9 air" });
    assert.match(closed, /ERROR .*closed: \[\{"game":"aa","world":"World aa".*World bb/);
    a = await launch("aa", dirA);
    assert.equal(await call("state"), '"aa"');

    const slow = call("inventory");
    await pause(50);
    assert.equal(await call("state", { game: "bb" }), '"bb"');
    assert.equal(await slow, '"aa"');
    await pause(50);
    assert.equal(a.sockets.size, 0, "the old connection closes after its last reply");
    assert.match(await call("state", { game: "zz" }), /Unknown game "zz"/);

    const other = chat();
    assert.match(await other("state"), /ERROR 2 games are running/);
    assert.equal(await other("state", { game: "aa" }), '"aa"');
    process.env.MINECRAFT_GAME_DIR = dirA;
    const fixed = chat();
    assert.equal(await fixed("state"), '"aa"');
    assert.match(await fixed("state", { game: "bb" }), /MINECRAFT_GAME_DIR/);
    await Promise.all([a.stop(), b.stop()]);
  });

  test(`${transport}: a whole MCP session`, async () => {
    const dir = folder();
    const fake = await startGame(dir, transport, { answer: ({ name }) => (name === "state" ? new Promise(() => {}) : { ok: "é" }) });
    const input = new PassThrough();
    const output = new PassThrough();
    const finished = serve(input, output, { find: () => ({ fixed: dir }) });
    const send = (message) => input.write(`${JSON.stringify({ jsonrpc: "2.0", ...message })}\n`);
    send({ id: 1, method: "initialize", params: { protocolVersion: "2025-06-18" } });
    send({ method: "notifications/initialized" });
    send({ id: "slow", method: "tools/call", params: { name: "state", arguments: {} } });
    const split = Buffer.from(`${JSON.stringify({ jsonrpc: "2.0", id: 2, method: "tools/call", params: { name: "run", arguments: { tool: "command", args: { text: "say Héllo" } } } })}\r\n`);
    for (const byte of split) input.write(Buffer.from([byte]));
    send({ id: 3, method: "tools/call", params: { name: "read", arguments: { tool: "command", args: { text: "stop" } } } });
    send({ id: 4, method: "tools/call", params: { name: "missing" } });
    send({ id: 5, method: "unknown" });
    send({ id: 6, method: "tools/list" });
    input.write("not json\n[1]\n");
    await pause(100);
    send({ method: "notifications/cancelled", params: { requestId: "slow" } });
    await pause(50);
    input.end('{"jsonrpc":"2.0","id":7,"method":"ping"}');
    await finished;
    const replies = Object.fromEntries(output.read().toString().trim().split("\n").map((line) => JSON.parse(line)).map((reply) => [reply.id, reply]));
    assert.equal(fake.cancelled.length, 1);
    assert.ok(!("slow" in replies), "a cancelled request stays unanswered");
    assert.equal(replies[1].result.protocolVersion, "2025-06-18");
    assert.equal(replies[2].result.content[0].text, '{"ok":"é"}');
    assert.equal(replies[3].result.isError, true, "read must not run commands");
    assert.deepEqual([replies[4].error.code, replies[5].error.code], [-32602, -32601]);
    assert.equal(replies[6].result.tools.length, 6);
    assert.deepEqual(replies[7].result, {});
    await fake.stop();
  });
}

test("port: a program that does not know the secret is not the game", async () => {
  const dir = folder();
  const fake = await startGame(dir, "port", { proof: "wrong" });
  const { text, rejected } = await open(dir).call("command", { text: "say hi" });
  assert.match(text, /Start Minecraft MCP/);
  assert.equal(rejected, true);
  await fake.stop();
});

test("panorama gives the reason of a failure and the view back", async () => {
  const dir = folder();
  let view = { yaw: 0, pitch: 0 };
  let broken = true;
  const steps = [];
  const fake = await startGame(dir, transports[0], {
    answer: ({ name, arguments: { op, yaw, pitch } }) => {
      if (name === "screenshot") {
        if (broken) throw new Error("Screenshot busy");
        return { png: "AAAA" };
      }
      if (op === "free") view = { yaw: yaw === 270 ? -90 : yaw, pitch };
      else if (op) steps.push(op);
      return { attached: true, hud: true, perspective: "FIRST_PERSON", ...view };
    },
  });
  const { game, call } = open(dir);
  assert.equal((await call("camera", { op: "panorama", pos: [0, 90, 0] })).text, "Screenshot busy");
  assert.deepEqual(steps, ["hud", "reset", "hud", "perspective"]);
  broken = false;
  assert.equal((await call("camera", { op: "panorama", pos: [0, 90, 0] })).content.length, 6);
  game.close();
  await fake.stop();
});
