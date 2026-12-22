import assert from "node:assert/strict";
import { test } from "node:test";
import { requestSequence } from "../src/utils/requestSequence.ts";

test("a late status reply cannot replace the accepted newer reply", async () => {
  const sequence = requestSequence();
  let resolveFirst;
  const first = new Promise(resolve => { resolveFirst = resolve; });
  const applied = [];
  async function fetchStatus(reply) {
    const current = sequence.begin();
    const value = await reply;
    if (current()) applied.push(value);
  }
  const slow = fetchStatus(first);
  await fetchStatus(Promise.resolve("new"));
  resolveFirst("old");
  await slow;
  assert.deepEqual(applied, ["new"]);
});

test("invalidating a mounted scope discards every outstanding reply", () => {
  const sequence = requestSequence();
  const previous = sequence.begin();
  sequence.invalidate();
  const next = sequence.begin();
  assert.equal(previous(), false);
  assert.equal(next(), true);
});
