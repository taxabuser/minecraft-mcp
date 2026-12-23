import { has, isObject } from "./schema.js";

const encode = JSON.stringify;
const bytes = (value) => Buffer.byteLength(encode(value));

export class Recent extends Map {
  swap(key, value) {
    const old = this.get(key);
    this.delete(key);
    this.set(key, value);
    if (this.size > 32) this.delete(this.keys().next().value);
    return old;
  }
}

export function delta(before, now) {
  if (!before) return now;
  const changes = {};
  for (const [key, value] of Object.entries(now)) if (!has(before, key) || encode(before[key]) !== encode(value)) changes[key] = value;
  for (const key of Object.keys(before)) if (!has(now, key)) changes[key] = null;
  return changes;
}

export function compactRuns(reply) {
  if (!isObject(reply) || !Array.isArray(reply.data) || !has(reply, "palette") || reply.data.length % 2) return reply;
  const runs = reply.data;
  let cells = 0;
  for (let i = 1; i < runs.length; i += 2) cells += runs[i];
  if (!cells || cells > 1048576) return reply;
  if (runs.length <= 8 && runs.length <= cells) return { ...reply, encoding: "rle" };
  const flat = [];
  for (let i = 0; i < runs.length; i += 2) for (let n = runs[i + 1]; n > 0; n--) flat.push(runs[i]);
  const prefix = new Int32Array(cells);
  for (let i = 1; i < cells; i++) {
    let j = prefix[i - 1];
    while (j > 0 && flat[i] !== flat[j]) j = prefix[j - 1];
    prefix[i] = flat[i] === flat[j] ? j + 1 : j;
  }
  const period = cells - prefix[cells - 1];
  if (period + 6 < Math.min(runs.length, cells) && cells % period === 0) return { ...reply, encoding: "repeat_ids", data: flat.slice(0, period), repeat: cells / period };
  return runs.length <= cells ? { ...reply, encoding: "rle" } : { ...reply, encoding: "ids", data: flat };
}

export function compactSlots(reply) {
  if (!isObject(reply) || !isObject(reply.slots) || !Object.keys(reply.slots).length) return reply;
  const items = [];
  const slots = {};
  for (const [slot, row] of Object.entries(reply.slots)) {
    if (!row.length) continue;
    let id = items.indexOf(row[0]);
    if (id < 0) id = items.push(row[0]) - 1;
    slots[slot] = [id, ...row.slice(1)];
  }
  const packed = { ...reply, slots, items };
  return bytes(packed) < bytes(reply) ? packed : reply;
}

const companions = {
  data: ["palette", "encoding", "repeat"],
  nodes: ["palette", "encoding", "repeat"],
  changes: ["palette", "encoding", "repeat", "points", "firstTick"],
  faces: ["palette", "encoding", "repeat", "nodes"],
  slots: ["items"],
};

export function pickFields(reply, pick) {
  if (!isObject(reply)) return reply;
  const keep = new Set(["error", "conflicts", "unloaded", "truncated", "verification", "unloadedAtPreview", "next"]);
  for (const name of pick) for (const key of [name, ...(has(companions, name) ? companions[name] : [])]) keep.add(key);
  return Object.fromEntries(Object.entries(reply).filter(([key]) => keep.has(key)));
}

const handles = ["job", "status", "processed", "total", "changed", "wouldChange", "conflicts", "unloaded", "truncated", "next", "sceneRef"];

export function boundedReply(reply, limit) {
  const size = bytes(reply);
  if (size <= limit) return reply;
  const out = { overBudget: true, bytes: size };
  const cost = (key, value) => bytes(key) + 1 + bytes(value) + 1;
  let left = limit - bytes(out);
  let data = reply;
  if (isObject(reply)) {
    // Never lose the job handle, otherwise a client might repeat a write.
    for (const key of handles)
      if (has(reply, key) && cost(key, reply[key]) <= left) {
        out[key] = reply[key];
        left -= cost(key, reply[key]);
      }
    if (has(reply, "result")) data = reply.result;
  }
  const wrapper = 12;
  if (Array.isArray(data)) {
    out.count = data.length;
    left = limit - bytes(out) - wrapper;
    const sample = [];
    for (const row of data) {
      left -= bytes(row) + 1;
      if (left < 0) break;
      sample.push(row);
    }
    if (sample.length) out.sample = sample;
  } else if (isObject(data)) {
    const sample = {};
    left -= wrapper;
    for (const nested of [false, true])
      for (const [key, value] of Object.entries(data)) {
        if (has(out, key) || (typeof value === "object" && value !== null) !== nested || cost(key, value) > left) continue;
        sample[key] = value;
        left -= cost(key, value);
      }
    if (Object.keys(sample).length) out.sample = sample;
  }
  return out;
}
