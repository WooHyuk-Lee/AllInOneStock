export type PaperSide = "BUY" | "SELL";

export function paperQuantity(text: string): number | null {
  if (!/^[1-9]\d{0,9}$/.test(text)) return null;
  const value = Number(text);
  return value <= 2147483647 ? value : null;
}

export function estimatedGross(price: number | null, quantity: number | null): string | null {
  return price !== null && Number.isSafeInteger(price) && price > 0 && quantity !== null
    ? (BigInt(price) * BigInt(quantity)).toString() : null;
}

/** Display the decimal average supplied by the ledger without converting it to a JS number. */
export function paperAverage(value: string | null): string {
  if (value === null || !/^[0-9]+(?:\.[0-9]{1,6})?$/.test(value)) return "—";
  const [whole, fraction] = value.split(".");
  return BigInt(whole).toLocaleString("ko-KR") + (fraction ? "." + fraction : "");
}
