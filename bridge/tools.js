import { setTimeout as pause } from "node:timers/promises";
import { Rejected } from "./game.js";
import { Recent, boundedReply, compactRuns, compactSlots, delta, pickFields } from "./reply.js";
import { normalize } from "./request.js";
import { any, has, isObject, routes, schema, tools, validate } from "./schema.js";
import { compile, identifier } from "./script.js";

const REQUEST_LIMIT = 16 << 20;
const text = (value) => ({ type: "text", text: value });
function before(work) {
  try {
    return work();
  } catch (error) {
    throw new Rejected(error.message);
  }
}

class Raw {
  constructor(json) {
    this.json = json;
  }
}
const decode = (reply) => (reply instanceof Raw ? JSON.parse(reply.json) : reply);

const needs = {
  bind: "binding", slot: "slot", select: "slot", button: "button", recipe: "index", rename: "text", book: "pages",
  beacon: "primary", crafter: "slot", trade: "index", command: "text", keys: "keys", look_at: "pos",
};
const isImage = (name, op) => name === "screenshot" || (name === "camera" && ["map", "depth", "overview"].includes(op));

export class Tools {
  #game;
  #macros = new Recent();
  #snapshots = new Recent();

  constructor(game) {
    this.#game = game;
  }

  async invoke(name, args, signal) {
    try {
      return await this.#run(name, args, signal);
    } catch (error) {
      const result = { isError: true, content: [text(error.message)] };
      if (error instanceof Rejected) result._meta = { rejected: true };
      return result;
    }
  }

  async #run(name, args, signal) {
    before(() => {
      if (has(routes, name)) {
        validate(args, routes[name].inputSchema, "arguments");
        ({ tool: name, args = {} } = args);
      }
      validate(args, tools[name].inputSchema, "arguments");
    });
    if (name === "camera" && args.op === "panorama") return { content: await this.#panorama(args, signal) };
    const reply = await this.query(name, args, signal);
    if (isImage(name, args.op)) {
      const { image, ...details } = picture(reply);
      return Object.keys(details).length ? { content: [image], _meta: details } : { content: [image] };
    }
    return { content: [text(reply instanceof Raw ? reply.json : JSON.stringify(reply))] };
  }

  async query(name, { waitMs, pick, maxBytes, game, ...args }, signal) {
    if (game !== undefined) await this.#game.choose(game);
    before(() => {
      if (waitMs !== undefined) {
        if (waitMs < 0 || waitMs > 15000) throw new Error("waitMs must be 0..15000");
        const { op } = args;
        if ((name === "jobs" && op !== "status") || (name === "world" && op !== "trace" && !schema.loadingReads.includes(op)) || (name === "history" && !["copy", "undo", "redo"].includes(op)))
          throw new Error("waitMs requires a background operation or jobs status");
      }
      if (maxBytes !== undefined && (maxBytes < 256 || maxBytes > 1048576)) throw new Error("maxBytes must be 256..1048576");
    });
    if (name === "inventory" && pick && !pick.includes("type") && !pick.includes("layout")) delete args.layout;
    let reply = await this.#dispatch(name, args, waitMs, signal);
    if (reply instanceof Raw && !pick && (maxBytes === undefined || Buffer.byteLength(reply.json) <= maxBytes)) return reply;
    reply = decode(reply);
    if (isObject(reply)) {
      if (has(reply, "error") || reply.status === "failed" || reply.status === "cancelled") return reply;
      if (pick) {
        if (!has(reply, "job")) reply = pickFields(reply, pick);
        else if (has(reply, "result")) reply = { ...reply, result: pickFields(reply.result, pick) };
      }
    }
    return maxBytes === undefined ? reply : boundedReply(reply, maxBytes);
  }

  async #dispatch(name, args, waitMs, signal) {
    if (name === "catalog") return lookup(args);
    let checked;
    const body = before(() => {
      if (name === "actions") {
        checked = this.#script(args);
        if (checked) return undefined;
        for (const step of args.steps ?? [])
          if (has(needs, step.op) && !has(step, needs[step.op]) && !(step.op === "look_at" && has(step, "entity"))) throw new Error(`${step.op} needs ${needs[step.op]}`);
      }
      [name, args] = normalize(name, args);
      const body = Buffer.from(JSON.stringify({ name, arguments: args, waitMs }));
      if (body.length > REQUEST_LIMIT) throw new Error("Request exceeds 16 MiB");
      return body;
    });
    if (checked) return checked;
    const reply = await this.#game.call(body, signal);
    if (reply.failed) throw new Error(JSON.parse(reply.text).error);
    if (name === "state" && args.delta) {
      const { session, snapshot } = JSON.parse(reply.text);
      if (!isObject(snapshot)) throw new Error("Unexpected reply from the game");
      return delta(this.#snapshots.swap(session + JSON.stringify(args), snapshot), snapshot);
    }
    if (args.compact && (name === "inventory" || name === "world")) return compactSlots(JSON.parse(reply.text));
    if (args.compact && (name === "history" || name === "scan")) return compactRuns(JSON.parse(reply.text));
    return new Raw(reply.text);
  }

  #script(args) {
    if (has(args, "steps")) {
      if (any(args, "do", "macro", "save", "check")) throw new Error("Choose steps or script");
      return undefined;
    }
    const { macro, save, check } = args;
    let source = args.do ?? "";
    for (const key of ["do", "macro", "save", "check"]) delete args[key];
    if (macro !== undefined) {
      if (source) throw new Error("Choose do or macro");
      source = this.#macros.get(macro);
      if (source === undefined) throw new Error(`Unknown macro ${macro}`);
    }
    const program = compile(source);
    if (save !== undefined) {
      if (!identifier.test(save)) throw new Error("Invalid macro name");
      this.#macros.swap(save, source);
    }
    if (check) return { checked: true, saved: save ?? null, maxSteps: program.steps, maxTicks: program.ticks };
    if (program.steps > 64 || program.ticks > 240 || program.work > 500) args.background = true;
    args.program = program;
    return undefined;
  }

  async #panorama({ pos, width = 480 }, signal) {
    if (!pos) throw new Rejected("Supply panorama pos");
    if (width < 160 || width > 960) throw new Rejected("Panorama width 160..960");
    const camera = async (args, using = signal) => decode(await this.query("camera", args, using));
    const { attached, hud, perspective } = await camera({});
    if (!attached) throw new Error("Reset camera before panorama");
    const frames = [];
    let failure;
    try {
      await camera({ op: "hud", visible: false });
      for (const [yaw, pitch] of [[0, 0], [90, 0], [180, 0], [270, 0], [0, 90], [0, -90]]) {
        await camera({ op: "free", pos, yaw, pitch });
        for (let tries = 0; ; tries++) {
          if (tries === 12) throw new Error("Camera did not reach requested angle");
          await pause(70, undefined, { signal });
          const now = await camera({});
          const turn = (((now.yaw - yaw) % 360) + 540) % 360 - 180;
          if (Math.abs(turn) < 0.1 && Math.abs(now.pitch - pitch) < 0.1) break;
        }
        await pause(120, undefined, { signal });
        frames.push(picture(await this.query("screenshot", { width }, signal)).image);
      }
    } catch (error) {
      failure = error;
    }
    const index = Math.max(0, ["FIRST_PERSON", "THIRD_PERSON_BACK", "THIRD_PERSON_FRONT"].indexOf(perspective));
    for (const step of [{ op: "reset" }, { op: "hud", visible: hud }, { op: "perspective", index }])
      await camera(step, null).catch((error) => { failure ??= new Error(`Camera not restored: ${error.message}`); });
    if (failure) throw failure;
    return frames;
  }
}

function picture(reply) {
  const { png, ...details } = decode(reply);
  if (typeof png !== "string") throw new Error("The game returned no image");
  return { image: { type: "image", mimeType: "image/png", data: png }, ...details };
}

function lookup({ tool, topic, filter = "" }) {
  if (tool) return tools[tool];
  const wanted = filter.toLowerCase();
  const found = Object.entries(schema.help).filter(([key]) => key === (topic ?? key));
  return Object.fromEntries(found.map(([key, rows]) => [key, rows.filter((row) => row.toLowerCase().includes(wanted))]));
}
