package com.lee.AllInOneStocks.kis;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.util.Set;
@Component
public class KisReadOnlyConfig {
 @Value("${kis.readonly.enabled:false}") public boolean enabled;
 @Value("${kis.readonly.environment:REAL}") public String environment="REAL";
 @Value("${kis.readonly.app-key:}") public String key="";
 @Value("${kis.readonly.app-secret:}") public String secret="";
 @Value("${kis.readonly.symbol:005930}") public String symbol="005930";
 @Value("${kis.readonly.rest-budget:12}") public int budget=12;
 @Value("${kis.readonly.session-seconds:600}") public int seconds=600;
 @Value("${kis.readonly.websocket:false}") public boolean websocket;
 @Value("${kis.readonly.allow-plaintext-websocket:false}") public boolean plaintext;
 @Value("${kis.readonly.gate-a:false}") public boolean gateA;
 @Value("${kis.readonly.gate-date:}") public String gateDate="";
 @Value("${kis.readonly.gate-control-dir:}") public String controlDir="";
 @Value("${kis.readonly.gate-session-id:}") public String gateSessionId="";
 @Value("${kis.readonly.gate-b:false}") public boolean gateB;
 @Value("${kis.readonly.multi-symbol:false}") public boolean multiSymbol;
 @Value("${kis.readonly.multi-max-connections:1}") public int multiMaxConnections=1;
 @Value("${kis.readonly.review-symbols:}") public String reviewSymbols="";
 @Value("${kis.readonly.information-budget:0}") public int informationBudget;
 @Value("${kis.readonly.multi-execution:false}") public boolean multiExecution;
 @Value("${kis.readonly.quote-continuity:false}") public boolean quoteContinuity;
 @Value("${kis.readonly.day-operation:false}") public boolean dayOperation;
 @Value("${kis.readonly.continuous-paper:false}") public boolean continuousPaper;
 public enum FinalProfile { NONE, FINAL_LIVE_A, FINAL_LIVE_B }
 @Value("${kis.readonly.final-profile:NONE}") public FinalProfile finalProfile=FinalProfile.NONE;
 public String displaySource(){return "KIS";}
 public Set<String> reviewedSymbols(){
  if(reviewSymbols.isBlank())return Set.of();
  var codes=new java.util.HashSet<>(java.util.Arrays.asList(reviewSymbols.split(",",-1)));
  if(codes.size()>8||codes.stream().anyMatch(code->!code.matches("[0-9]{6}")))
   throw new IllegalArgumentException("Invalid reviewed symbols");
  return Set.copyOf(codes);
 }
 public boolean permitsQuote(String code){
  return code!=null && (multiSymbol ? !gateA && !gateB && reviewedSymbols().contains(code) : symbol.equals(code));
 }
 public void checkGateDay(java.time.Clock clock){
  if((!gateA && !multiExecution) || !"REAL".equals(environment) || !"005930".equals(symbol)
    || !java.time.LocalDate.now(clock.withZone(KisBars.SEOUL)).toString().equals(gateDate))
   throw new KisTransport.Failure("GATE_SCOPE");
 }
 public String host(){validate();return "REAL".equals(environment)?"https://openapi.koreainvestment.com:9443":"https://openapivts.koreainvestment.com:29443";}
 public String socket(){validate();return "REAL".equals(environment)?"ws://ops.koreainvestment.com:21000":"ws://ops.koreainvestment.com:31000";}
 public void validate(){
  if(continuousPaper && (!enabled || !dayOperation || !quoteContinuity || !multiExecution || finalProfile!=FinalProfile.NONE
          || !gateDate.isBlank() || !gateSessionId.isBlank() || gateA || gateB))
   throw new IllegalArgumentException("Invalid continuous PAPER configuration");
  if(finalProfile!=FinalProfile.NONE && (!dayOperation || !multiExecution || budget!=4 ||
      seconds>(finalProfile==FinalProfile.FINAL_LIVE_A?900:600) ||
      multiMaxConnections!=(finalProfile==FinalProfile.FINAL_LIVE_A?2:1)))
   throw new IllegalArgumentException("Invalid final session scope");
  if (informationBudget<0 || informationBudget>3 || informationBudget>0 && (!multiSymbol || gateA || gateB || multiExecution || !"REAL".equals(environment) || informationBudget>budget))
   throw new IllegalArgumentException("Invalid supplementary data budget");
  if ((quoteContinuity && !multiExecution) || (dayOperation && !quoteContinuity))
   throw new IllegalArgumentException("Continuity requires a dedicated financial permit");
  if (multiExecution && (!multiSymbol || gateA || gateB || !"REAL".equals(environment) || !dayOperation && (multiMaxConnections!=1 || budget!=4)
        || !websocket || !plaintext || !reviewedSymbols().equals(Set.of("005930","000660"))))
   throw new IllegalArgumentException("Invalid multi-symbol rehearsal scope");
  if(multiSymbol && (gateA || gateB || multiMaxConnections<1 || multiMaxConnections>(dayOperation?4:2) || reviewedSymbols().isEmpty()))throw new IllegalArgumentException("Incompatible quote session");
  if(!Set.of("REAL","VIRTUAL").contains(environment)||!Set.of("005930","000660").contains(symbol)||budget<1||!dayOperation&&budget>12||seconds<30||seconds>(dayOperation?86400:600))throw new IllegalArgumentException("Invalid KIS settings");}
 public void configured(){validate();if(!enabled||key.isBlank()||secret.isBlank())throw new KisTransport.Failure("NOT_CONFIGURED");}
}
