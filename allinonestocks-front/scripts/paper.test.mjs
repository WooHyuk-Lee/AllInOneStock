import {serviceView} from "../src/api/service.ts";
import assert from "node:assert/strict";
import {paperQuantity,estimatedGross,paperAverage} from "../src/utils/paper.ts";
const cases=[["1",1],["2147483647",2147483647],["0",null],["-1",null],["1.2",null],["2147483648",null],["1e2",null],["",null]];
for (const [input,expected] of cases)assert.equal(paperQuantity(input),expected);
assert.equal(estimatedGross(null,3),null);
assert.equal(estimatedGross(70000,100),"7000000");
assert.equal(estimatedGross(9007199254740991,2),"18014398509481982");
console.log(JSON.stringify({passed:cases.length+3,failed:0}));

const supported = [
  {mode: "PAPER", source: "KIS"}, {mode: "PAPER", source: "SYNTHETIC"}, {mode: "DEMO", source: "DEMO"}
];
const invalid = [null, {}, "DEMO", {mode: "PAPER", source: "DEMO"}, {mode: "DEMO", source: "KIS"}];
for (const contract of supported) assert.deepEqual(serviceView(contract), contract);
for (const contract of invalid) assert.throws(() => serviceView(contract));
console.log(JSON.stringify({suite: "service-surface", passed: supported.length + invalid.length, failed: 0}));

for (const [input,expected] of [[null,"—"],["0","0"],["1001.5","1,001.5"],["9007199254740993.000001","9,007,199,254,740,993.000001"]])
  assert.equal(paperAverage(input),expected);
console.log(JSON.stringify({suite:"position-average",passed:4,failed:0}));
