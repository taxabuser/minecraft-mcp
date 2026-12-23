import { existsSync, readFileSync, readdirSync } from "node:fs";
import net from "node:net";
import { homedir } from "node:os";
import { isAbsolute, join } from "node:path";
import { fileURLToPath } from "node:url";

export const version = JSON.parse(readFileSync(new URL("package.json", import.meta.url), "utf8")).version;

const PROTOCOL = 3;
const HEAD = 9;
const KIND = { call: 0, error: 1, cancel: 2 };
const REPLY_LIMIT = 24 << 20;
const REPLY_TIMEOUT = 23_000;

export class Rejected extends Error {}
class NotRunning extends Error {}
const lost = () => new Error("Game disconnected; check state before retry");

class Link {
  #socket;
  #pending = new Map();
  #next = 1;
  #retired = false;
  #head = Buffer.alloc(HEAD);
  #body = null;
  #filled = 0;
  alive = true;
  hello;

  constructor(socket) {
    this.#socket = socket;
    this.hello = new Promise((resolve, reject) => this.#pending.set(0, { resolve, reject }));
    socket.on("data", (chunk) => this.#receive(chunk));
    socket.on("error", () => {});
    socket.on("close", () => {
      this.alive = false;
      for (const call of this.#pending.values()) call.reject(lost());
      this.#pending.clear();
    });
  }

  #receive(chunk) {
    for (let at = 0; at < chunk.length || this.#body?.length === 0; ) {
      const target = this.#body ?? this.#head;
      const copied = chunk.copy(target, this.#filled, at);
      at += copied;
      this.#filled += copied;
      if (this.#filled < target.length) return;
      this.#filled = 0;
      if (this.#body === null) {
        const size = this.#head.readUInt32BE(0);
        if (size > REPLY_LIMIT) return void this.#socket.destroy();
        this.#body = Buffer.allocUnsafe(size);
      } else {
        const body = this.#body;
        this.#body = null;
        this.#take(this.#head.readUInt32BE(4))?.resolve({ failed: this.#head[8] === KIND.error, text: body.toString() });
      }
    }
  }

  #take(id) {
    const call = this.#pending.get(id);
    this.#pending.delete(id);
    if (this.#retired && !this.#pending.size) this.close();
    return call;
  }

  #send(id, kind, body) {
    const head = Buffer.allocUnsafe(HEAD);
    head.writeUInt32BE(body.length, 0);
    head.writeUInt32BE(id, 4);
    head[8] = kind;
    this.#socket.cork();
    this.#socket.write(head);
    if (body.length) this.#socket.write(body);
    this.#socket.uncork();
  }

  /** Never retries: a lost connection does not tell whether a write was applied. */
  call(body, signal) {
    if (!this.alive) throw new Rejected(lost().message);
    signal?.throwIfAborted();
    const id = this.#next;
    this.#next = (id % 0xffffffff) + 1; // zero is the hello frame
    return new Promise((resolve, reject) => {
      const give = (error) => () => {
        this.#take(id);
        if (this.alive) this.#send(id, KIND.cancel, Buffer.alloc(0));
        done(reject)(error);
      };
      const done = (settle) => (value) => {
        clearTimeout(timer);
        signal?.removeEventListener("abort", abort);
        settle(value);
      };
      const abort = give(new Error("Cancelled"));
      const timer = setTimeout(give(new Error("Game timeout; check state before retry")), REPLY_TIMEOUT);
      signal?.addEventListener("abort", abort, { once: true });
      this.#pending.set(id, { resolve: done(resolve), reject: done(reject) });
      this.#send(id, KIND.call, body);
    });
  }

  retire() {
    this.#retired = true;
    if (!this.#pending.size) this.close();
  }
  close() {
    this.alive = false;
    this.#socket.destroy();
  }
}

async function dial(place) {
  const folder = join(place.dir, "minecraft-mcp");
  let door = null;
  try {
    door = JSON.parse(readFileSync(join(folder, "v3.port"), "utf8"));
  } catch {}
  const socket = door ? net.connect({ host: "127.0.0.1", port: door.port, noDelay: true }) : connectSocket(place.dir);
  const link = new Link(socket);
  if (door) socket.write(door.key);
  const timer = setTimeout(() => socket.destroy(), 3000);
  let hello;
  try {
    hello = JSON.parse((await link.hello).text);
    if (door && hello.proof !== door.proof) throw new Error("Another program answers on the port of the game");
  } catch {
    link.close();
    if (!door && existsSync(join(folder, "v2.sock")) && !existsSync(join(folder, "v3.sock")))
      throw new Rejected(`The game in ${place.dir} runs an older Minecraft MCP mod, install the version matching this bridge (${version})`);
    throw new NotRunning(`Start Minecraft MCP in ${place.dir} first`);
  } finally {
    clearTimeout(timer);
  }
  if (hello.protocol !== PROTOCOL) {
    link.close();
    throw new Rejected(`Minecraft MCP versions differ, mod ${hello.version ?? "unknown"} and bridge ${version}`);
  }
  place.world = hello.world ?? "";
  return link;
}

function connectSocket(dir) {
  const path = join(dir, "minecraft-mcp", "v3.sock");
  // macOS limits a socket address to 104 bytes, Linux to 108. A relative path always fits.
  if (Buffer.byteLength(path) <= 100 || !existsSync(dir)) return net.connect({ path });
  const home = process.cwd();
  process.chdir(dir);
  try {
    return net.connect({ path: join("minecraft-mcp", "v3.sock") });
  } finally {
    process.chdir(home);
  }
}

async function running(places) {
  const found = await Promise.all(places.map((place) => dial(place).then((link) => ({ place, link }), (error) => ({ error }))));
  return {
    games: found.filter(({ link }) => link),
    problem: found.find(({ error }) => error && !(error instanceof NotRunning))?.error,
  };
}
const describe = (places) => JSON.stringify(places.map(({ id, world, dir }) => ({ game: id, world: world || "(main menu)", folder: dir })));

export class Game {
  #find;
  #link = null;
  #chosen = null;
  #queue = Promise.resolve();

  constructor(find = locate) {
    this.#find = find;
  }

  #exclusive(work) {
    const result = this.#queue.then(work);
    this.#queue = result.catch(() => {});
    return result;
  }

  async call(body, signal) {
    const link = this.#link?.alive ? this.#link : await this.#exclusive(() => this.#connect());
    return link.call(body, signal);
  }

  async #connect() {
    if (this.#link?.alive) return this.#link;
    const { fixed, places = [] } = this.#find();
    try {
      if (fixed) return (this.#link = await dial({ dir: fixed }));
      if (this.#chosen) return (this.#link = await dial(this.#chosen));
    } catch (error) {
      if (!(error instanceof NotRunning)) throw error;
      if (fixed) throw new Rejected(error.message);
      const { games } = await running(places);
      for (const { link } of games) link.close();
      const others = games.length ? ` Other running games: ${describe(games.map(({ place }) => place))}. Ask the user before switching with state {"game":"ID"}` : "";
      throw new Rejected(`The game used in this chat is closed: ${describe([this.#chosen])}. Start it again.${others}`);
    }
    const { games, problem } = await running(places);
    if (games.length === 1) {
      this.#chosen = games[0].place;
      return (this.#link = games[0].link);
    }
    for (const { link } of games) link.close();
    if (games.length)
      throw new Rejected(`${games.length} games are running: ${describe(games.map(({ place }) => place))}. Ask the user which one to use, then call state {"game":"ID"}`);
    throw problem ?? new Rejected("Start Minecraft with the Minecraft MCP mod first, or set MINECRAFT_GAME_DIR");
  }

  choose(id) {
    return this.#exclusive(async () => {
      const { fixed, places = [] } = this.#find();
      if (fixed) throw new Rejected("MINECRAFT_GAME_DIR already selects the game");
      const place = places.find((place) => place.id === id);
      if (!place) {
        const { games } = await running(places);
        for (const { link } of games) link.close();
        throw new Rejected(`Unknown game ${JSON.stringify(id)}, running: ${describe(games.map(({ place }) => place))}`);
      }
      if (this.#chosen?.id === id && this.#link?.alive) return;
      const link = await dial(place).catch((error) => { throw new Rejected(error.message); });
      this.#link?.retire();
      this.#link = link;
      this.#chosen = place;
    });
  }

  close() {
    this.#link?.close();
  }
}

export function locate() {
  if (process.env.MINECRAFT_GAME_DIR) return { fixed: process.env.MINECRAFT_GAME_DIR };
  const list = join(process.env.MINECRAFT_MCP_HOME || join(homedir(), ".minecraft-mcp"), "games");
  const places = [];
  const add = (id, dir) => places.some((place) => place.dir === dir) || places.push({ id, dir });
  try {
    for (const id of readdirSync(list).sort()) {
      const dir = readFileSync(join(list, id), "utf8").trim();
      if (isAbsolute(dir)) add(id, dir);
    }
  } catch {}
  const project = fileURLToPath(new URL("../run", import.meta.url));
  if (existsSync(join(project, "minecraft-mcp"))) add("run", project);
  return { places };
}
