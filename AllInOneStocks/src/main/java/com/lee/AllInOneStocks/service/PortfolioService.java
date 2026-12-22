package com.lee.AllInOneStocks.service;
import com.lee.AllInOneStocks.domain.account.repository.AccountRepository;
import com.lee.AllInOneStocks.domain.holding.repository.HoldingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.math.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Service @RequiredArgsConstructor
public class PortfolioService {
 private final UserService users;
 private final AccountRepository accounts;
 private final HoldingRepository holdings;
 private final MarketDataService market;
 public record Position(String stockCode,String stockName,int quantity,String avgPrice,String cost,
   String currentPrice,Long priceTime,String value,String unrealizedPnl,String returnPercent,String valuationStatus) {}
 public record Portfolio(String scope,String mode,String nickname,String cash,String stockValue,String totalAssets,
   boolean complete,List<Position> holdings) {}
 public static String percent(BigInteger pnl,BigInteger cost){return cost.signum()==0?null:
  new BigDecimal(pnl).multiply(BigDecimal.valueOf(100)).divide(new BigDecimal(cost),2,RoundingMode.HALF_UP).toPlainString();}
 @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
 public Portfolio get(String email){
  Long uid=users.getUserIdByEmail(email);
  var account=accounts.findByUserId(uid).orElseThrow(()->new IllegalArgumentException("No account"));
  com.lee.AllInOneStocks.global.security.AccountOwnership.requireOwner(account.getUser());
  if(account.getBalance()==null || account.getBalance()<0)throw new IllegalArgumentException("Invalid cash");
  List<Position> result=new ArrayList<>();BigInteger total=BigInteger.ZERO;boolean complete=true;
  for(var h:holdings.findAllByUserId(uid)){
   String code=h.getStock().getCode(),name=h.getStock().getName();
   if(h.getQuantity()==null || h.getQuantity()<0 || h.getAvgPrice()==null || h.getAvgPrice()<0){
    complete=false;result.add(new Position(code,name,0,null,null,null,null,null,null,null,"INVALID_DATA"));continue;
   }
   int qty=h.getQuantity();BigInteger cost=BigInteger.valueOf(h.getAvgPrice()).multiply(BigInteger.valueOf(qty));
   if(qty==0){result.add(new Position(code,name,0,h.getAvgPrice().toString(),"0",null,null,"0","0",null,"EMPTY"));continue;}
   try {
    var quote=market.valuation(code);BigInteger value=BigInteger.valueOf(quote.price()).multiply(BigInteger.valueOf(qty));
    BigInteger pnl=value.subtract(cost);total=total.add(value);
    result.add(new Position(code,name,qty,h.getAvgPrice().toString(),cost.toString(),""+quote.price(),quote.sourceTime(),value.toString(),pnl.toString(),percent(pnl,cost),"AVAILABLE"));
   }catch(IllegalArgumentException e){complete=false;result.add(new Position(code,name,qty,h.getAvgPrice().toString(),cost.toString(),null,null,null,null,null,"UNAVAILABLE"));}
  }
  String scope = scope(market.mode(), uid, email, account.getUser().getCreatedAt());
  return new Portfolio(scope,market.mode(),account.getUser().getNickname(),account.getBalance().toString(),complete?total.toString():null,
   complete?total.add(BigInteger.valueOf(account.getBalance())).toString():null,complete,result);
 }
 @Transactional(readOnly=true)
 public Optional<String> legacyDemoScope(String email) {
  long uid=users.getUserIdByEmail(email);
  return accounts.findByUserId(uid).map(a -> scope("DEMO", uid, email, a.getUser().getCreatedAt()));
 }
 private static String scope(String mode, long uid, String email, java.time.LocalDateTime createdAt) {

  try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((mode+":"+uid+":"+email+":"+createdAt).getBytes(StandardCharsets.UTF_8))); }
  catch(Exception e){throw new IllegalStateException("Scope unavailable");}
 }
}
