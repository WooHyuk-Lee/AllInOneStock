package com.lee.AllInOneStocks.kis;
import java.util.Map;
/** Read-only market data contract. Deliberately exposes no execution or account operation. */
public interface MarketDataProvider {
 Map<String,Object> snapshot(String code);
 Map<String,Object> history(String code,String interval);
 Map<String,Object> status();
}
