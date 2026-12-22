export default function Allocation({
  cash,
  total,
  stock,
}: {
  cash: string;
  total: string | null;
  stock: string | null;
}) {
  if (
    total === null ||
    stock === null ||
    BigInt(total) <= 0n ||
    BigInt(cash) + BigInt(stock) !== BigInt(total)
  )
    return <p className="fine-print">자산 구성 비율 · 평가 불가</p>;
  const cashPercent = Number((BigInt(cash) * 10000n) / BigInt(total)) / 100;
  return (
    <div className="allocation">
      <div>
        <i style={{ width: cashPercent + "%" }} />
      </div>
      <p>
        현금 {cashPercent.toFixed(2)}% · 주식 {(100 - cashPercent).toFixed(2)}%
      </p>
    </div>
  );
}
