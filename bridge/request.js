import { any, has, isObject, longer, only, schema, tools, truthy, validate } from "./schema.js";

const MAX_CELLS = 1048576;
const fail = (message) => { throw new Error(message); };
const within = (value, low, high) => value >= low && value <= high;
const span = (from, to) => from.map((n, i) => Math.abs(n - to[i]) + 1);
const product = ([x, y, z]) => x * y * z;

export function normalize(name, args) {
  args = { ...args };
  if ((name === "edit" || name === "scan") && args.mask && has(args.mask, "seed") && !has(args.mask, "where")) fail("mask.seed requires mask.where");
  return [rules[name]?.(args) ?? name, args];
}

const rules = {
  block(args) {
    if (has(args, "pos") === has(args, "points") || (has(args, "points") && has(args, "nbt"))) fail("Use pos with optional nbt, or points alone");
  },
  screenshot({ crop }) {
    if (!crop) return;
    const [x, y, w, h] = crop;
    if (!(x >= 0 && y >= 0 && w > 0 && h > 0 && x + w <= 1 && y + h <= 1)) fail("Crop outside frame");
  },
  events(args) {
    if (args.op === "watch" && !truthy(args.types)) fail("Provide watch types");
  },
  undo(args) {
    args.background ??= true;
  },
  jobs(args) {
    if ((args.op ?? "list") !== "list" && !has(args, "job")) fail("Provide job id");
  },
  actions(args) {
    const steps = args.steps ?? [];
    if (steps.length > 64 || steps.reduce((sum, { ticks = 1 }) => sum + ticks, 0) > 240) args.background = true;
  },
  scan(args) {
    const { mode = "counts", from, to } = args;
    if (has(args, "mask")) {
      if (!["counts", "find", "survey"].includes(mode)) fail("Mask requires counts, find or survey");
      args.background = true;
    }
    if (mode === "verify") {
      if (!args.sceneRef || !only(args, "mode", "sceneRef", "limit", "background")) fail("verify needs sceneRef, optional limit");
      args.background = true;
      return;
    }
    if (!from || !to || has(args, "sceneRef")) fail("Use from/to or mode verify with sceneRef");
    if (mode !== "survey" && any(args, "start", "goal", "origin", "analysis", "resolution")) fail("Use survey for analysis options");
    if (has(args, "start") !== has(args, "goal")) fail("Provide both start and goal");
    if (has(args, "resolution") && !args.analysis) fail("resolution requires analysis");
    const cells = product(span(from, to));
    if (cells > MAX_CELLS) fail(`Max ${MAX_CELLS} cells`);
    if (mode === "height" && (cells > 65536 || from[1] !== to[1])) fail("Height scan requires one Y level and <=65536 columns");
    if (cells > 16384 || (mode === "height" && cells > 4096) || mode === "survey" || args.includeData || args.loadChunks || args.limit > 256) args.background = true;
  },
  history(args) {
    const { op = "list" } = args;
    const run = op === "copy" || op === "undo" || op === "redo";
    if (args.loadChunks && !run) fail("loadChunks requires copy, undo or redo");
    if (!["list", "undo", "redo"].includes(op) && !args.name) fail("Supply blueprint name");
    if (op === "import") {
      if (!has(args, "size") || !has(args, "palette") || !has(args, "data")) fail("Import requires size, palette, data");
      if (has(args, "repeat") !== (args.encoding === "repeat_ids")) fail("repeat required only for repeat_ids");
      for (const [index, tag] of args.blockEntities ?? []) if (!Number.isInteger(index) || typeof tag !== "string") fail("Expected [index,SNBT]");
    }
    if (!run) return "history";
    delete args.op;
    if (op === "copy" && (!has(args, "from") || !has(args, "to"))) fail("Copy requires from, to and name");
    if (op !== "copy") args.background ??= true;
    return op;
  },
  edit(args) {
    if (has(args, "pipeline")) return pipeline(args);
    if (has(args, "sceneRef")) {
      if (!only(args, "sceneRef", "preview", "origin", "seed", "background")) fail("sceneRef only accepts origin, seed, preview");
      args.background = true;
      args.preview ??= true;
      return;
    }
    if (has(args, "scene") === has(args, "boxes")) fail("Choose boxes or scene");
    if (has(args, "scene")) {
      args.background = true;
      return validateScene(args);
    }
    if (any(args, "origin", "defs", "seed", "terrain", "autoOrient")) fail("Use origin, defs, seed only with scene");
    if (args.loadChunks) args.background = true;
    expand(args);
  },
  camera(args) {
    const { op, from, to, width } = args;
    if (has(args, "views") && op !== "overview") fail("views requires overview");
    const bounded = op === "overview" || (op === "map" && any(args, "from", "to"));
    if (bounded) {
      const allowed = only(args, "op", "from", "to", "width", ...(op === "overview" ? ["views"] : []));
      if (!from || !to || !allowed) fail("Specify bounds with from/to and optional width");
      if (!within(args.views ?? 4, 1, 4)) fail("Use 1..4 views");
      if (has(args, "width") && !(op === "overview" ? within(width, 192, 1536) : within(width, 8, 512))) fail("Invalid image width");
    }
    if (op === "scout" && (!from || !to)) fail("scout requires from/to");
    if ((bounded || op === "scout") && ![...from, ...to].every(Number.isInteger)) fail("Use integer block bounds");
  },
  world(args) {
    const { op } = args;
    if (op === "configure" && (!truthy(args.properties) || !has(args, "pos"))) fail("configure requires pos and properties");
    const loading = schema.loadingReads.includes(op);
    if (has(args, "loadChunks") && !loading) fail("loadChunks requires a block read");
    if (has(schema.worldArgs, op)) {
      const { required, optional } = schema.worldArgs[op];
      if (!required.every((key) => has(args, key)) || !only(args, "op", ...required, ...optional, ...(loading ? ["loadChunks"] : [])))
        fail(`${op}: required [${required.join(" ")}], optional [${optional.join(" ")}]`);
    } else if (op !== "configure" && has(args, "preview")) fail("preview unsupported");
    else if (any(args, "dimension", "points", "speed", "ticks", "radius", "to")) fail(`Unsupported arguments for ${op}`);
    if (has(args, "kind") && !kinds[op]?.includes(args.kind)) fail(`Invalid kind for ${op}`);
    if (op === "raid_start" && ![1, 2, 3, 4, 5].includes(args.value ?? 1)) fail("Raid level must be 1..5");
    if (op === "fluid" && !["water", "lava", "empty"].includes(args.name)) fail("Use water, lava or empty");
  },
};
const kinds = { stats: ["mined", "used", "crafted", "killed", "custom"], generation: ["feature", "biome", "structure"], schedule: ["block", "fluid"] };

function expand(args) {
  const { palette = [] } = args;
  delete args.palette;
  const resolve = (value) => (typeof value === "string" ? value : (palette[value] ?? fail("Unknown block palette index")));
  const boxes = [];
  let volume = 0;
  for (const { repeat = 1, stride = [0, 0, 0], ...box } of args.boxes) {
    for (const key of ["block", "replace"]) if (has(box, key)) box[key] = resolve(box[key]);
    if (box.palette) box.palette = box.palette.map(resolve);
    if (repeat < 1 || repeat > 4096 || (repeat > 1 && !stride.some(Boolean))) fail("repeat 1..4096 requires stride");
    if (["block", "palette", "paste"].filter((key) => has(box, key)).length !== 1) fail("Specify exactly one of block, palette or paste");
    if (has(box, "paste")) {
      if (any(box, "shape", "to")) fail("Paste uses from, not to or shape");
      args.background = true;
    }
    let parts = [box];
    if (box.shape === "polygon") {
      const { points, ...edge } = box;
      if (!points) fail("Polygon needs points");
      const corners = [box.from, ...points];
      parts = corners.map((from, i) => ({ ...edge, shape: "line", from, to: corners[(i + 1) % corners.length] }));
    }
    if (boxes.length + parts.length * repeat > 4096) fail("Expanded shape exceeds 4096 boxes");
    for (let i = 0; i < repeat; i++)
      for (const part of parts) {
        const copy = { ...part };
        for (const key of ["from", "to"]) if (part[key]) copy[key] = part[key].map((n, axis) => n + i * stride[axis]);
        const size = span(copy.from, copy.to ?? copy.from);
        volume += copy.shape === "line" ? Math.max(...size) : product(size);
        boxes.push(copy);
      }
    if (volume > MAX_CELLS) fail(`Max ${MAX_CELLS} cells`);
  }
  args.boxes = boxes;
  if (volume > 32768 || boxes.length > 128) args.background = true;
}

const stageSpec = (properties, required) => ({ type: "object", required, properties: { op: { type: "string" }, ...properties } });
const integer = { type: "integer" };
const stageSpecs = new Map([
  ["filter", stageSpec({ where: { type: "string", maxLength: 512 } }, ["op", "where"])],
  ["take", stageSpec({ count: integer }, ["op", "count"])],
  ["scatter", stageSpec({ count: integer, distance: integer }, ["op", "count"])],
]);
const applySpec = stageSpec({ scene: { type: "array", minItems: 1, maxItems: 4096, items: { type: "object", additionalProperties: true } } }, ["op", "scene"]);

function pipeline(args) {
  const stages = args.pipeline;
  if (any(args, "scene", "boxes", "sceneRef", "terrain") || !has(args, "origin")) fail("Pipeline needs origin and its own heightmap and apply stages");
  const last = stages.at(-1);
  const { op: first, ...terrain } = stages[0];
  if (first !== "heightmap" || last.op !== "apply") fail("Expected heightmap ... apply");
  validate(terrain, tools.edit.inputSchema.properties.terrain, "heightmap");
  if (!within(terrain.radius ?? 32, 1, 127)) fail("Radius 1..127");
  const middle = stages.slice(1, -1);
  for (const stage of middle) {
    const spec = stageSpecs.get(stage.op) ?? fail("Pipeline steps: filter, scatter, take");
    validate(stage, spec, stage.op);
    if (stage.op === "filter") {
      if (!stage.where.trim()) fail("Empty filter");
    } else if (!within(stage.count, 1, 4096) || !within(stage.distance ?? 1, 1, 512)) fail("Use count 1..4096 and distance 1..512");
  }
  validate(last, applySpec, "apply");
  Object.assign(args, { scene: last.scene, pipeline: middle, terrain, background: true });
  args.preview ??= true;
  validateScene(args);
}

const commonFields = ["group", "use", "kind", "at", "step", "repeat", "rotate", "spin", "mirror", "angles", "let", "when", "scatter", "snap"];
const pathFields = ["points", "radius", "section", "oval"];
const curveFields = ["xyz", "samples", "alt", "where", "trim", "radius"];
const solidFields = ["size", "where", "alt", "trim", "thickness"];
const kindFields = {
  lsystem: ["axiom", "rules", "angle", "length", "radius", "iterations"],
  curve: curveFields,
  surface: [...curveFields, "rows"],
  line: pathFields,
  bezier: pathFields,
  spline: pathFields,
  polyline: pathFields,
  polygon: ["points", "height"],
  revolve: ["profile", "thickness", "trim", "solid"],
  block: [],
  heightfield: [...solidFields, "height", "solid"],
};
const materialSpec = tools.edit.inputSchema.properties.boxes.items.properties.block;

function validateScene(args) {
  const { defs = {}, palette = [] } = args;
  if (Object.keys(defs).length > 256) fail("Up to 256 definitions");

  function primitive(node) {
    const { kind, block, points } = node;
    if (!schema.sceneKinds.includes(kind)) fail("Unknown primitive, see catalog topic scene");
    validate(block, materialSpec, "block");
    if (has(node, "trim")) validate(node.trim, materialSpec, "trim");
    if (typeof block === "string" && block.startsWith("=") && (block === "=" || !palette.length)) fail("Formula materials require expression and palette");
    if (typeof block === "number" && !within(block, 0, palette.length - 1)) fail("Invalid palette index");
    if (kind === "lsystem") {
      if (typeof node.axiom !== "string") fail("Provide axiom");
      const { rules = {} } = node;
      if (!isObject(rules) || !Object.entries(rules).every(([key, text]) => [...key].length === 1 && typeof text === "string" && !longer(text, 4096)))
        fail("Rules map characters to strings of up to 4096 characters");
    } else if (kind === "curve" || kind === "surface") {
      if (!Array.isArray(node.xyz) || node.xyz.length !== 3) fail("Expected xyz");
    } else if (kindFields[kind]?.includes("points")) {
      if (kind !== "polygon") {
        if (has(node, "section") && (has(node, "radius") || !Array.isArray(node.section) || node.section.length !== 2)) fail("Use either radius or section [width,height]");
        if (has(node, "oval") && !has(node, "section")) fail("oval requires section");
      }
      if (!Array.isArray(points)) fail("Expected points");
      if (kind === "bezier" && points.length !== 3 && points.length !== 4) fail("Bezier needs 3 or 4 points");
    } else if (kind === "revolve") {
      if (!Array.isArray(node.profile)) fail("Expected profile");
    } else if (kind === "field" && !has(node, "where")) fail("field needs where");
    if (has(node, "alt") && !has(node, "trim")) fail("alt needs trim");
    return ["block", "drape", ...(kindFields[kind] ?? solidFields)];
  }

  function visit(node, depth) {
    if (!isObject(node) || depth > 24) fail("Expected node, depth <=24");
    if (["group", "use", "kind"].filter((key) => has(node, key)).length !== 1) fail("Node needs one of kind, group, use");
    let fields = commonFields;
    if (has(node, "group")) {
      if (!Array.isArray(node.group) || !node.group.length) fail("Empty group");
      for (const child of node.group) visit(child, depth + 1);
    } else if (has(node, "use")) {
      if (typeof node.use !== "string" || !has(defs, node.use)) fail("Missing definition");
    } else fields = [...fields, ...primitive(node)];
    for (const key of Object.keys(node)) if (!fields.includes(key)) fail(`Unexpected node field ${key}`);
    const snap = truthy(node.snap);
    const drape = truthy(node.drape);
    if (has(args, "pipeline") && (snap || drape)) fail("Pipeline anchors each site already");
    if (snap && drape) fail("Choose snap or drape");
    if ((snap || drape) && !has(args, "terrain")) fail("Provide terrain");
    for (const key of ["solid", "mirror", "snap", "drape", "oval"]) if (has(node, key)) validate(node[key], { type: "boolean" }, key);
    for (const key of ["at", "step", "size", "angles", "scatter"])
      if (has(node, key) && (!Array.isArray(node[key]) || node[key].length !== 3)) fail(`${key} needs three coordinates`);
  }

  for (const node of [...args.scene, ...Object.values(defs)]) visit(node, 0);
}
