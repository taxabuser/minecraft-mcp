import { readFileSync } from "node:fs";

export const schema = JSON.parse(readFileSync(new URL("schema.json", import.meta.url), "utf8"));
export const tools = Object.fromEntries(schema.tools.map((tool) => [tool.name, tool]));
export const routes = Object.fromEntries(schema.compact.filter(({ name }) => name === "read" || name === "run").map((tool) => [tool.name, tool]));

export const has = (object, key) => Object.hasOwn(object, key);
export const any = (object, ...keys) => keys.some((key) => has(object, key));
export const only = (object, ...keys) => Object.keys(object).every((key) => keys.includes(key));
export const isObject = (value) => typeof value === "object" && value !== null && !Array.isArray(value);
export const truthy = (value) => (typeof value === "object" && value !== null ? Object.keys(value).length > 0 : Boolean(value));

export const longer = (text, limit) => text.length > limit && [...text].length > limit;

function check(value, spec) {
  if (spec.anyOf) return spec.anyOf.some((option) => !check(value, option)) ? undefined : ["", "invalid value"];
  switch (spec.type) {
    case undefined:
      return undefined;
    case "object": {
      if (!isObject(value)) break;
      const missing = (spec.required ?? []).filter((key) => !has(value, key));
      if (missing.length) return ["", `missing ${missing.sort().join(", ")}`];
      if (spec.additionalProperties === true) return undefined;
      for (const key of Object.keys(value)) {
        if (!has(spec.properties, key)) return ["", `unexpected ${key}`];
        const problem = check(value[key], spec.properties[key]);
        if (problem) return [`.${key}${problem[0]}`, problem[1]];
      }
      return undefined;
    }
    case "array": {
      if (!Array.isArray(value)) break;
      const { minItems = 0, maxItems = 10000 } = spec;
      if (value.length < minItems || value.length > maxItems) return ["", `expected ${minItems}..${maxItems} items`];
      for (let i = 0; i < value.length; i++) {
        const problem = check(value[i], spec.items);
        if (problem) return [`[${i}]${problem[0]}`, problem[1]];
      }
      return undefined;
    }
    case "integer":
      if (Number.isInteger(value) && value >= -(2 ** 31) && value < 2 ** 31) return undefined;
      break;
    case "number":
      if (Number.isFinite(value)) return undefined;
      break;
    case "boolean":
      if (typeof value === "boolean") return undefined;
      break;
    case "string":
      if (typeof value === "string" && !longer(value, spec.maxLength ?? 2048) && (!spec.enum || spec.enum.includes(value))) return undefined;
  }
  return ["", `invalid ${spec.type}`];
}

export function validate(value, spec, name) {
  const problem = check(value, spec);
  if (problem) throw new Error(`${name}${problem[0]}: ${problem[1]}`);
}
