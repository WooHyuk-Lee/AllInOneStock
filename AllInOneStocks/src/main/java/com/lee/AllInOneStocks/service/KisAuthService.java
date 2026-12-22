package com.lee.AllInOneStocks.service;
import com.lee.AllInOneStocks.kis.*;
import org.springframework.stereotype.Service;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.Map;
/** Single-flight, configured-environment memory only; legacy shared Redis keys are never read. */
@Service
public class KisAuthService {
 private final KisTransport transport;private final KisReadOnlyConfig config;private final Clock clock;
 private String token,approval,environment;private long expires;
 @org.springframework.beans.factory.annotation.Autowired
 public KisAuthService(KisTransport t,KisReadOnlyConfig c){this(t,c,Clock.systemUTC());}
 public KisAuthService(KisTransport t,KisReadOnlyConfig c,Clock k){transport=t;config=c;clock=k;}
 public synchronized String getAccessToken(){
  checkEnvironment();config.configured();if(!transport.active())throw new KisTransport.Failure("SESSION_ENDED");
  if(token!=null&&clock.millis()<expires-60000)return token;
  var n=transport.call(KisTransport.Operation.TOKEN,Map.of(),Map.of("grant_type","client_credentials","appkey",config.key,"appsecret",config.secret),null);
  try{long ttl=Long.parseLong(n.path("expires_in").asText());long absolute=LocalDateTime.parse(n.path("access_token_token_expired").asText(),DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")).atZone(ZoneId.of("Asia/Seoul")).toInstant().toEpochMilli();String value=n.path("access_token").asText();
   if(ttl<=60||ttl>86400||value.isBlank())throw new IllegalArgumentException();expires=Math.min(Math.addExact(clock.millis(),ttl*1000),absolute);if(expires<=clock.millis()+60000)throw new IllegalArgumentException();token=value;return token;
  }catch(Exception e){transport.authenticationFailed();throw new KisTransport.Failure("INVALID_TOKEN_EXPIRY");}
 }
 public synchronized String getApprovalKey(){checkEnvironment();config.configured();if(!transport.active())throw new KisTransport.Failure("SESSION_ENDED");
  if(approval==null){var n=transport.call(KisTransport.Operation.APPROVAL,Map.of(),Map.of("grant_type","client_credentials","appkey",config.key,"secretkey",config.secret),null);approval=n.path("approval_key").asText();if(approval.isBlank()){approval=null;transport.authenticationFailed();throw new KisTransport.Failure("INVALID_APPROVAL");}}return approval;
 }
 private void checkEnvironment(){if(environment==null)environment=config.environment;else if(!environment.equals(config.environment))throw new KisTransport.Failure("ENVIRONMENT_CHANGED");}
 public synchronized void invalidateApprovalKey(){approval=null;}
}
