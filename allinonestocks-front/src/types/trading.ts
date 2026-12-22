export interface Position {
  stockCode: string;
  stockName: string;
  quantity: number;
  avgPrice: string | null;
  cost: string | null;
  currentPrice: string | null;
  priceTime: number | null;
  value: string | null;
  unrealizedPnl: string | null;
  returnPercent: string | null;
  valuationStatus: string;
}
export interface Portfolio {
  scope: string;
  mode: string;
  nickname: string;
  cash: string;
  stockValue: string | null;
  totalAssets: string | null;
  complete: boolean;
  holdings: Position[];
}
export interface OrderRow {
  id: number;
  stockCode: string;
  stockName: string;
  type: "BUY" | "SELL";
  quantity: number;
  price: string;
  totalAmount: string;
  executedAt: string | null;
  status: string;
}
export interface OrderPage {
  content: OrderRow[];
  page: number;
  totalPages: number;
  totalElements: number;
}
