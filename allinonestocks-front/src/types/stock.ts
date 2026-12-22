export interface RealTimeStock {
  generation?: string;
  source: 'LIVE' | 'DEMO';
  sourceTime: number;
  receivedAt: number;
  valid: boolean;
  code: string;      // 종목코드
  time: string;      // 체결시간
  price: number;     // 현재가
  change: number;    // 전일대비
  rate: number;      // 등락률
  volume: number;    // 거래량
}

export interface OrderBookLevel {
  price: string;
  quantity: string;
}

export interface RealTimeOrderBook {
  source: 'LIVE' | 'DEMO';
  sourceTime: number;
  code: string;
  askLevels: OrderBookLevel[]; // 매도 호가 배열
  bidLevels: OrderBookLevel[]; // 매수 호가 배열
}
