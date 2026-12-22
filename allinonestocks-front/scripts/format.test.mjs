import assert from "node:assert/strict";
import { money, signed, portfolioTotals } from "../src/utils/format.ts";
let passed = 0;
function check(name, run) {
  run();
  passed++;
  console.log("PASS " + name);
}
const portfolio = (rows, complete = true) => ({
  complete,
  holdings: rows.map(([cost, pnl]) => ({ cost, unrealizedPnl: pnl })),
});
check("large integer formatting", () =>
  assert.equal(money("9007199254740993123"), "9,007,199,254,740,993,123"),
);
check("signed gain", () => assert.equal(signed("1000"), "+1,000"));
check("signed loss", () => assert.equal(signed("-1000"), "-1,000"));
check("zero is neutral", () => assert.equal(signed("0"), "0"));
check("unavailable is not zero", () => assert.equal(money(null), "—"));
check("malformed price never crashes formatting", () =>
  assert.equal(money(NaN), "—"),
);
check("unsafe Number is not displayed as exact money", () =>
  assert.equal(money(9007199254740992), "—"),
);
check("empty portfolio has no return denominator", () =>
  assert.deepEqual(portfolioTotals(portfolio([])), { pnl: 0n, percent: null }),
);
check("aggregate uses total cost, not average returns", () =>
  assert.deepEqual(
    portfolioTotals(
      portfolio([
        ["100", "20"],
        ["900", "-10"],
      ]),
    ),
    { pnl: 10n, percent: "+1.00%" },
  ),
);
check("positive HALF_UP", () =>
  assert.equal(portfolioTotals(portfolio([["20000", "1"]])).percent, "+0.01%"),
);
check("negative HALF_UP", () =>
  assert.equal(portfolioTotals(portfolio([["20000", "-1"]])).percent, "-0.01%"),
);
check("incomplete valuation hides aggregate", () =>
  assert.deepEqual(
    portfolioTotals(
      portfolio(
        [
          ["100", "20"],
          ["200", null],
        ],
        false,
      ),
    ),
    { pnl: null, percent: null },
  ),
);
check("zero cost hides return", () =>
  assert.equal(portfolioTotals(portfolio([["0", "100"]])).percent, null),
);
check("large cost and gain retain precision", () =>
  assert.deepEqual(
    portfolioTotals(
      portfolio([["90071992547409930000", "9007199254740993000"]]),
    ),
    { pnl: 9007199254740993000n, percent: "+10.00%" },
  ),
);
check("rounded tiny gain has no signed zero", () => assert.equal(portfolioTotals(portfolio([["1000000", "1"]])).percent, "0.00%"));
check("rounded tiny loss has no signed zero", () => assert.equal(portfolioTotals(portfolio([["1000000", "-1"]])).percent, "0.00%"));
console.log(JSON.stringify({ passed, failed: 0 }));
