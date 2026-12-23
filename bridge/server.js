import { Game, version } from "./game.js";
import { has, isObject, routes, schema, tools } from "./schema.js";
import { Tools } from "./tools.js";

const PROTOCOLS = ["2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05"];
const LINE_LIMIT = 32 << 20;
const WORKERS = 128;

export async function serve(input, output, { find, full = false } = {}) {
  const game = new Game(find);
  const calls = new Tools(game);
  const active = new Map();
  const tasks = new Set();
  const waiting = [];
  let working = 0;

  const send = (message) => output.write(`${JSON.stringify({ jsonrpc: "2.0", ...message })}\n`);
  const fail = (id, code, message) => send({ id, error: { code, message } });

  async function run(id, name, args) {
    const key = JSON.stringify(id);
    const cancel = new AbortController();
    active.set(key, cancel);
    if (working >= WORKERS) await new Promise((resolve) => waiting.push(resolve));
    working++;
    const result = cancel.signal.aborted ? null : await calls.invoke(name, args, cancel.signal);
    working--;
    waiting.shift()?.();
    active.delete(key);
    if (!cancel.signal.aborted) send({ id, result });
  }

  function handle(line) {
    let request;
    try {
      request = JSON.parse(line);
    } catch {
      return fail(null, -32700, "Parse error");
    }
    if (!isObject(request)) return fail(null, -32600, "Invalid request");
    const { id = null, method, params = {} } = request;
    if (request.jsonrpc !== "2.0" || typeof method !== "string") return fail(id, -32600, "Invalid request");
    const notification = !has(request, "id");
    if (!isObject(params)) return notification ? undefined : fail(id, -32602, "Invalid params");
    if (notification) {
      if (method === "notifications/cancelled") active.get(JSON.stringify(params.requestId))?.abort();
      return undefined;
    }
    switch (method) {
      case "initialize": {
        const protocolVersion = PROTOCOLS.includes(params.protocolVersion) ? params.protocolVersion : PROTOCOLS[0];
        return send({ id, result: { protocolVersion, capabilities: { tools: { listChanged: false } }, serverInfo: { name: "minecraft", version } } });
      }
      case "ping":
        return send({ id, result: {} });
      case "tools/list":
        return send({ id, result: { tools: full ? schema.tools : schema.compact } });
      case "tools/call": {
        const { name, arguments: args = {} } = params;
        if (typeof name !== "string" || !(has(tools, name) || has(routes, name))) return fail(id, -32602, "Unknown tool");
        const task = run(id, name, args).finally(() => tasks.delete(task));
        tasks.add(task);
        return undefined;
      }
      default:
        return fail(id, -32601, "Method not found");
    }
  }

  let parts = [];
  let size = 0;
  const finish = () => {
    if (size > LINE_LIMIT) fail(null, -32700, "Request line over 32 MiB");
    else if (size) {
      const line = Buffer.concat(parts, size).toString().trim();
      if (line) handle(line);
    }
    parts = [];
    size = 0;
  };
  for await (const chunk of input) {
    let start = 0;
    for (let end; (end = chunk.indexOf(10, start)) >= 0; start = end + 1) {
      size += end - start;
      if (size <= LINE_LIMIT) parts.push(chunk.subarray(start, end));
      finish();
    }
    size += chunk.length - start;
    if (size <= LINE_LIMIT) parts.push(chunk.subarray(start));
    else parts = [];
  }
  finish();
  await Promise.all(tasks);
  game.close();
}
