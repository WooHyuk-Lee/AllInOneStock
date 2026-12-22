package com.lee.AllInOneStocks.catalog;

import com.lee.AllInOneStocks.global.config.ServiceSurface;
import com.lee.AllInOneStocks.kis.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.Map;

@RestController
@RequestMapping("/api/catalog/symbols/{code}/market")
public class CatalogMarket {
    private final StockCatalog catalog;
    private final KisReadOnlyConfig config;
    private final KisReadOnlyProvider provider;
    private final KisTransport transport;
    private final ServiceSurface surface;

    @org.springframework.beans.factory.annotation.Autowired
    private FinancialFeeds financialFeeds;

    public CatalogMarket(StockCatalog catalog,KisReadOnlyConfig config,KisReadOnlyProvider provider,
                         KisTransport transport,ServiceSurface surface) {
        this.catalog=catalog; this.config=config; this.provider=provider; this.transport=transport; this.surface=surface;
    }
    private StockCatalog.Item item(String code) {
        if (surface.demo()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return catalog.get(code);
    }
    private String state(StockCatalog.Item item) {
        if (!item.marketDataEligible()) return "UNSUPPORTED";
        if (!config.enabled || !config.multiSymbol) return "PROVIDER_OFF";
        if (config.key.isBlank() || config.secret.isBlank()) return "NOT_CONFIGURED";
        if (!config.permitsQuote(item.code())) return "NOT_IN_SESSION";
        return transport.displayActive() ? "READY" : "SESSION_UNAVAILABLE";
    }
    public StockCatalog.Item require(String code) {
        var item=item(code);
        String status=state(item);
        if (!status.equals("READY")) throw new KisTransport.Failure(status);
        return item;
    }
    @GetMapping("/status") public ResponseEntity<?> status(@PathVariable String code) {
        var item=item(code);
        var body=new java.util.LinkedHashMap<String,Object>();
        body.putAll(Map.of("code",code,"market",item.market(),"venue","KRX","state",state(item),
                "environment",config.environment,"stream",config.websocket && config.plaintext,
                "financialAuthority",item.engineSupported() && (!config.multiSymbol || financialFeeds != null && financialFeeds.lanes().containsKey(code)),
                "multiSymbol",config.multiSymbol,"source",config.displaySource(),"readOnly",true));
        if(config.continuousPaper) {
            // The browser can stay subscribed to STOMP overnight while the upstream socket sleeps.
            body.put("upstreamStreamAllowed",transport.streamActive());
            body.put("reviewedSession",transport.reviewedSession().name());
        }
        return ok(body);
    }
    @GetMapping("/snapshot") public ResponseEntity<?> snapshot(@PathVariable String code) {
        return ok(provider.detail(code,require(code).market(),"snapshot"));
    }
    @GetMapping("/chart") public ResponseEntity<?> history(@PathVariable String code,@RequestParam String interval) {
        if (!interval.equals("1m") && !interval.equals("1d")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return ok(provider.detail(code,require(code).market(),interval));
    }
    private ResponseEntity<?> ok(Object body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
    @ExceptionHandler(KisTransport.Failure.class) ResponseEntity<?> failed(KisTransport.Failure problem) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore())
                .body(Map.of("status",problem.getMessage()));
    }
    @ExceptionHandler(IllegalArgumentException.class) ResponseEntity<?> invalid() {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).cacheControl(CacheControl.noStore())
                .body(Map.of("status","INVALID_MARKET_DATA"));
    }
}
