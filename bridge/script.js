import { tools } from "./schema.js";

const MAX_TICKS = 72000;
export const identifier = /^[A-Za-z_][A-Za-z_0-9]{0,31}$/;
const words = (text) => new Set(text.split(" "));
const builtins = words("hp hunger xp air x y z yaw pitch selected count ground flying using tick paused");
const aliases = new Map(Object.entries({ f: "forward", b: "back", l: "left", r: "right", s: "sprint", j: "jump", c: "sneak", a: "attack", u: "use" }));
const synonyms = new Map(Object.entries({ sel: "select", go: "move", hit: "attack", aim: "look_at" }));
const targeted = words("look_at attack mine use place interact pick");
const timed = words("wait resume pause respawn jump sneak sprint use place interact attack mine pick swap drop perspective inventory close release_use swing");
const relations = words("== != < <= > >=");
const step = tools.actions.inputSchema.properties.steps.items.properties;
const bindings = new Set(step.keys.items.enum);
const faces = new Set(step.face.enum);

export function compile(source) {
  if (source.length < 1 || (source.length > 32768 && [...source].length > 32768)) throw new Error("Script length 1..32768");
  const tokens = source.split(/([{}])|[;\n]/).map((token) => token?.trim()).filter(Boolean);
  let known = new Set();
  let i = 0;

  function value(text) {
    if (text.startsWith("$")) {
      const name = text.slice(1);
      if (!builtins.has(name) && !known.has(name)) throw new Error(`Unknown variable ${text}`);
      return text;
    }
    const n = /^[+-]?(\d+\.?\d*|\.\d+)(e[+-]?\d+)?$/i.test(text) ? Number(text) : NaN;
    if (!(Math.abs(n) <= 1e12)) throw new Error(`Invalid number ${text}`);
    return n;
  }

  function leaf(line) {
    const a = line.slice(1);
    const n = a.length;
    const op = synonyms.get(line[0]) ?? line[0];
    const r = { op };
    if ((op === "look" && n === 2) || (op === "turn" && (n === 1 || n === 2))) {
      r.yaw = value(a[0]);
      r.pitch = n === 2 ? value(a[1]) : 0;
    } else if (op === "select" && n === 1) {
      r.slot = value(a[0]);
    } else if ((op === "move" || op === "keys") && (n === 1 || n === 2)) {
      r.keys = a[0].split("+").map((key) => aliases.get(key) ?? key);
      if (r.keys.length > 12 || !r.keys.every((key) => bindings.has(key))) throw new Error("Invalid bindings");
      if (n === 2) r.ticks = value(a[1]);
    } else if (targeted.has(op) && (n === 3 || n === 4)) {
      r.pos = a.slice(0, 3).map(value);
      r.center = true;
      if (n === 4) {
        if (!faces.has(a[3])) throw new Error("Unknown face");
        r.face = a[3];
      }
    } else if (op === "equip" && (n === 1 || n === 2)) {
      r.item = a[0];
      if (n === 2) r.dest = value(a[1]);
    } else if ((op === "move_stack" || op === "merge" || op === "split") && n === 2) {
      r.slot = value(a[0]);
      r.dest = value(a[1]);
    } else if ((op === "slot" || op === "button") && n === 1) {
      r[op] = value(a[0]);
    } else if ((op === "recipe" || op === "trade") && n === 1) {
      r.index = value(a[0]);
    } else if (op === "command" && n > 0) {
      r.text = a.join(" ");
    } else if (timed.has(op) && n <= 1) {
      if (n === 1) r.ticks = value(a[0]);
    } else {
      throw new Error(`Invalid instruction: ${line.join(" ")}`);
    }
    const outside = (n, low, high) => typeof n === "number" && !(Number.isInteger(n) && n >= low && n <= high);
    if (op === "select" && outside(r.slot, 0, 8)) throw new Error("sel 0..8");
    if (outside(r.ticks, 1, MAX_TICKS)) throw new Error(`ticks 1..${MAX_TICKS}`);
    return r;
  }

  function block(depth) {
    if (depth > 8) throw new Error("Nesting >8");
    if (depth > 0 && tokens[i++] !== "{") throw new Error("Expected {");
    const p = { code: [], work: 0, ticks: 0, steps: 0 };
    while (i < tokens.length && tokens[i] !== "}") {
      const line = tokens[i++].split(/\s+/);
      const [op, ...a] = line;
      p.work++;
      if (op === "repeat" && a.length === 1) {
        const n = /^\+?\d+$/.test(a[0]) ? Number(a[0]) : 0;
        if (n < 1 || n > 10000) throw new Error("repeat 1..10000");
        const body = block(depth + 1);
        p.work += n * body.work;
        p.ticks += n * body.ticks;
        p.steps += n * body.steps;
        p.code.push({ repeat: n, body: body.code });
      } else if (op === "if" && a.length === 3 && relations.has(a[1])) {
        const test = [value(a[0]), a[1], value(a[2])];
        const before = new Set(known);
        const yes = block(depth + 1);
        const afterYes = known;
        known = before;
        let no = { code: [], work: 0, ticks: 0, steps: 0 };
        if (tokens[i] === "else") {
          i++;
          no = block(depth + 1);
        }
        // Only names set on both paths are defined afterwards.
        known = new Set([...known].filter((name) => afterYes.has(name)));
        for (const key of ["work", "ticks", "steps"]) p[key] += Math.max(yes[key], no[key]);
        p.code.push({ test, yes: yes.code, no: no.code });
      } else if ((op === "let" || op === "add") && a.length === 2) {
        const [name] = a;
        if (!identifier.test(name) || builtins.has(name) || (op === "add" && !known.has(name))) throw new Error(`Invalid variable ${name}`);
        p.code.push({ [op]: name, value: value(a[1]) });
        known.add(name);
      } else {
        const r = leaf(line);
        p.code.push(r);
        p.steps++;
        p.ticks += typeof r.ticks === "string" ? MAX_TICKS : (r.ticks ?? 1);
      }
      if (p.steps > 10000 || p.work > 40000) throw new Error("Exceeded 10000 actions or 40000 instructions");
    }
    if (depth > 0 && tokens[i++] !== "}") throw new Error("Missing }");
    if (!p.code.length) throw new Error("Empty program");
    return p;
  }

  const program = block(0);
  if (i !== tokens.length) throw new Error("Unexpected }");
  return program;
}
