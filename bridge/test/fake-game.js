import { mkdirSync, rmSync, writeFileSync } from "node:fs";
import net from "node:net";
import { join } from "node:path";

export const transports = process.platform === "win32" ? ["port"] : ["socket", "port"];

export async function startGame(dir, transport, { answer = (request) => request.arguments, hello = {}, proof = "right" } = {}) {
  const folder = join(dir, "minecraft-mcp");
  mkdirSync(folder, { recursive: true });
  const sockets = new Set();
  const game = { connections: 0, cancelled: [], sockets };
  const server = net.createServer((socket) => {
    sockets.add(socket);
    socket.on("close", () => sockets.delete(socket)).on("error", () => {});
    let data = Buffer.alloc(0);
    let admitted = transport === "socket";
    const send = (id, kind, value) => {
      const body = Buffer.from(JSON.stringify(value));
      const head = Buffer.alloc(9);
      head.writeUInt32BE(body.length, 0);
      head.writeUInt32BE(id, 4);
      head[8] = kind;
      const frame = Buffer.concat([head, body]);
      socket.write(frame.subarray(0, 5));
      socket.write(frame.subarray(5));
    };
    const welcome = () => {
      game.connections++;
      send(0, 0, { protocol: 3, version: "test", world: "World", proof, ...hello });
    };
    if (admitted) welcome();
    socket.on("data", async (chunk) => {
      data = Buffer.concat([data, chunk]);
      if (!admitted) {
        if (data.length < 64) return;
        if (data.subarray(0, 64).toString() !== "k".repeat(64)) return void socket.destroy();
        data = data.subarray(64);
        admitted = true;
        welcome();
      }
      while (data.length >= 9 && data.length >= 9 + data.readUInt32BE(0)) {
        const size = data.readUInt32BE(0);
        const id = data.readUInt32BE(4);
        const kind = data[8];
        const body = data.subarray(9, 9 + size).toString();
        data = data.subarray(9 + size);
        if (kind === 2) game.cancelled.push(id);
        else
          Promise.resolve(body).then(JSON.parse).then(answer).then((value) => send(id, 0, value), (error) => send(id, 1, { error: error.message }));
      }
    });
  });
  const home = process.cwd();
  process.chdir(dir);
  const path = join("minecraft-mcp", "v3.sock");
  rmSync(path, { force: true });
  rmSync(join("minecraft-mcp", "v3.port"), { force: true });
  try {
    await new Promise((resolve, reject) => server.on("error", reject).listen(transport === "socket" ? { path } : { host: "127.0.0.1", port: 0 }, resolve));
  } finally {
    process.chdir(home);
  }
  if (transport === "port") writeFileSync(join(folder, "v3.port"), JSON.stringify({ port: server.address().port, key: "k".repeat(64), proof: "right" }));
  game.stop = () => new Promise((resolve) => {
    server.close(() => setTimeout(resolve, 20));
    for (const socket of sockets) socket.destroy();
  });
  return game;
}
