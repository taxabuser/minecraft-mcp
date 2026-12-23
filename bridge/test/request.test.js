import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { test } from "node:test";
import { version } from "../game.js";
import { boundedReply, compactRuns, compactSlots, delta, pickFields } from "../reply.js";
import { normalize } from "../request.js";
import { routes, schema, tools, validate } from "../schema.js";
import { compile } from "../script.js";

const prepare = (name, args) => {
  validate(args, tools[name].inputSchema, "arguments");
  return normalize(name, args)[1];
};
const example = (name) => JSON.parse(readFileSync(new URL(`../../examples/${name}.json`, import.meta.url), "utf8"));
const waits = (n) => ({ steps: Array.from({ length: n }, () => ({ op: "wait" })) });

test("accepted requests and the choice of background jobs", () => {
  const box = (to) => ({ boxes: [{ from: [0, 0, 0], to, block: "glass" }] });
  for (const [name, args, background] of [
    ["actions", waits(64), false],
    ["actions", waits(65), true],
    ["actions", waits(10000), true],
    ["edit", box([31, 31, 31]), false],
    ["edit", box([127, 63, 127]), true],
    ["edit", example("branching"), true],
    ["edit", example("arc"), true],
    ["edit", example("pipeline"), true],
    ["scan", { from: [5, 5, 5], to: [0, 0, 0] }, false],
  ]) assert.equal(prepare(name, args).background ?? false, background, name);
  const { boxes } = prepare("edit", { boxes: [{ from: [0, 0, 0], block: "stone", stride: [0, 1, 0], repeat: 4096 }] });
  assert.deepEqual(boxes.at(-1).from, [0, 4095, 0]);
  const { preview, ...pipeline } = example("pipeline");
  assert.equal(prepare("edit", pipeline).preview, true, "a pipeline defaults to preview");
});

const rejected = [
  ["actions", {"steps":[{"op":"typo"}]}],
  ["block", {"pos":[1,2]}],
  ["block", {"points":[],"pos":[0,0,0]}],
  ["block", {"points":[[0,0,0]],"pos":[0,0,0]}],
  ["block", {"points":[[0,0,0]],"nbt":true}],
  ["edit", {"boxes":[]}],
  ["edit", {"boxes":[{"from":[0,0,0],"to":[128,63,127],"block":"glass"}]}],
  ["edit", {"boxes":[{"from":[-2147483648,-2147483648,-2147483648],"to":[2147483647,2147483647,2147483647],"block":"glass"}]}],
  ["edit", {"palette":["air"],"boxes":[{"from":[0,0,0],"block":-1}]}],
  ["edit", {"palette":["air"],"boxes":[{"from":[0,0,0],"block":1}]}],
  ["edit", {"palette":["air"],"boxes":[{"from":[0,0,0],"block":true}]}],
  ["edit", {"boxes":[{"from":[0,0,0],"block":"a"}],"mask":{"seed":1}}],
  ["edit", {"boxes":[{"from":[0,0,0],"block":"a"}],"scene":[{"kind":"block","block":"a"}]}],
  ["edit", {"scene":[{"kind":"tree","block":"oak_log"}]}],
  ["edit", {"scene":[{"use":"missing"}]}],
  ["edit", {"scene":[{"group":[]}]}],
  ["edit", {"scene":[{"group":[{}],"kind":"block"}]}],
  ["edit", {"scene":[{"kind":"field","block":"stone"}]}],
  ["edit", {"scene":[{"kind":"box","block":1}]}],
  ["edit", {"scene":[{"kind":"block","block":"=x"}]}],
  ["edit", {"scene":[{"kind":"surface","block":"dirt","xyz":[0]}]}],
  ["edit", {"scene":[{"kind":"box","block":"air","step":[0,0]}]}],
  ["edit", {"scene":[{"kind":"bezier","points":[[0,0,0],[0,0,0]],"block":"glass"}]}],
  ["edit", {"scene":[{"kind":"block","block":"stone","snap":true}]}],
  ["edit", {"scene":[{"kind":"lsystem","block":"stone","axiom":"X","rules":{"XX":"F"}}]}],
  ["edit", {"scene":[{"kind":"spline","block":"stone","points":[],"section":[2,2],"radius":1}]}],
  ["history", {"op":"copy"}],
  ["history", {"op":"import"}],
  ["scan", {"mode":"survey","start":[1,1,1]}],
  ["scan", {"from":[0,0,0],"to":[199,199,199]}],
  ["scan", {"from":[0,0,0],"to":[1,1,1],"mode":"rle","mask":{"only":["air"]}}],
  ["screenshot", {"crop":[0.2,0,0.9,1]}],
  ["camera", {"op":"scout"}],
  ["camera", {"op":"overview"}],
  ["camera", {"op":"overview","from":[0,0,0],"to":[1,1,1],"views":6}],
  ["camera", {"op":"map","from":[0,0,0],"to":[1,1,1],"width":1024}],
  ["camera", {"op":"free","views":3}],
  ["world", {"op":"home"}],
  ["world", {"op":"schedule","pos":[1,2,3],"kind":"feature"}],
  ["world", {"op":"fluid","pos":[1,2,3],"name":"ice"}],
  ["world", {"op":"raid_start","value":1.5}],
  ["world", {"op":"raid_stop","preview":true}],
  ["world", {"op":"stats","kind":"fluid"}],
  ["world", {"op":"lever","loadChunks":true,"pos":[0,0,0]}],
];
test("rejected requests", () => {
  for (const [name, args] of rejected) assert.throws(() => prepare(name, args), Error, `${name} ${JSON.stringify(args)}`);
  assert.throws(() => prepare("actions", waits(10001)));
  const start = { op: "heightmap", radius: 4 };
  const end = { op: "apply", scene: [{ kind: "block", block: "glass" }] };
  const pipeline = (...stages) => prepare("edit", { origin: [0, 80, 0], pipeline: stages });
  pipeline(start, end);
  for (const stages of [
    [end, start], [start, start, end], [start, { op: "take", count: 4097 }, end], [start, { op: "filter", where: " " }, end],
    [start, { op: "scatter", count: 8, distance: 0 }, end], [start, { op: "command", text: "time set noon" }, end],
    [start, { op: "apply", scene: [{ kind: "block", block: "glass", snap: true }] }],
  ]) assert.throws(() => pipeline(...stages), Error, JSON.stringify(stages));
});

test("scripts", () => {
  const { steps, ticks } = compile("let n 3; repeat 3 { if $hp >= 10 { wait $n } else { wait 2 }; add n 1 }\nmove f+s 40");
  assert.deepEqual([steps, ticks], [4, 3 * 72000 + 40]);
  for (const source of ["", ";", "sel 9", "wait 0", "wait 1.5", "if $hp > 0 {let n 1};sel $n", "add a 1", "repeat 10001 { wait }", "wait 0x10",
    "repeat 101 {repeat 100 {wait}}", `${"repeat 1 {".repeat(9)}wait${"}".repeat(9)}`, "turn nan", "wait; }", "repeat 2 { wait", "{ wait }"])
    assert.throws(() => compile(source), Error, source);
});

test("compact replies", () => {
  const encoding = (data) => compactRuns({ palette: ["a", "b"], data }).encoding;
  assert.equal(encoding([0, 4096]), "rle");
  assert.equal(encoding([0, 1]), "ids");
  assert.equal(encoding(Array(256).fill([0, 1, 1, 1]).flat()), "repeat_ids");
  assert.equal(encoding([0, 1, 1, 1, 0, 1, 1, 1, 0, 1]), "ids");
  assert.deepEqual(compactSlots({ slots: { 0: ["diamond_pickaxe", 1], 1: [], 2: ["diamond_pickaxe", 1, 3] } }), { slots: { 0: [0, 1], 2: [0, 1, 3] }, items: ["diamond_pickaxe"] });
  assert.deepEqual(delta({ hp: 20, x: 1 }, { x: 1, y: 2 }), { y: 2, hp: null });
  assert.deepEqual(pickFields({ data: [1], palette: ["a"], size: 1, next: -1 }, ["data"]), { data: [1], palette: ["a"], next: -1 });
});

test("replies stay within the byte limit", () => {
  const rows = Array.from({ length: 1000 }, (_, i) => ["漢字🪨", i]);
  for (const reply of [rows, { job: 123, status: "done", result: { größe: 3, data: rows } }, { items: ["ñéöü".repeat(500)], slots: { 0: [0, 1] } }])
    for (const limit of [256, 257, 312, 500]) {
      const short = boundedReply(reply, limit);
      assert.equal(short.overBudget, true);
      assert.ok(Buffer.byteLength(JSON.stringify(short)) <= limit);
      if (reply.job) assert.equal(short.job, 123, "the job handle must survive");
    }
});

test("the schema covers every tool, and versions agree", () => {
  assert.equal(schema.tools.length, 20);
  const routed = ["read", "run"].flatMap((name) => routes[name].inputSchema.properties.tool.enum);
  assert.deepEqual([...routed, "catalog", "state", "actions", "edit"].sort(), Object.keys(tools).sort());
  const project = new URL("../../gradle.properties", import.meta.url);
  if (existsSync(project)) assert.equal(version, readFileSync(project, "utf8").match(/^mod_version=(.+)$/m)[1].trim());
});
