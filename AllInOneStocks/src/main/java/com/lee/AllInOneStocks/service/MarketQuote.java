package com.lee.AllInOneStocks.service;
public record MarketQuote(String code,long price,String time,long change,double rate,long volume,
 String source,long sourceTime,long receivedAt,long lastValidAt,boolean valid,String connectionState,String marketState,String generation) {}
