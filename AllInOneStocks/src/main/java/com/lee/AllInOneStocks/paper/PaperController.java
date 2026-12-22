package com.lee.AllInOneStocks.paper;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.io.IOException;
import com.lee.AllInOneStocks.domain.order.dto.OrderQuantityDeserializer;
import com.lee.AllInOneStocks.kis.KisPriceContract.Side;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/paper")
public class PaperController {
    private final PaperTrading trading;
    private final PaperMarket market;
    public PaperController(PaperTrading trading, PaperMarket market) { this.trading=trading; this.market=market; }

    public static final class OrderSideDeserializer extends JsonDeserializer<Side> {
        @Override public Side deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.hasToken(JsonToken.VALUE_STRING)) {
                switch (parser.getText()) {
                    case "BUY": return Side.BUY;
                    case "SELL": return Side.SELL;
                }
            }
            return context.reportInputMismatch(Side.class, "Expected BUY or SELL as a JSON string");
        }
    }

    public record Request(String symbol, @JsonDeserialize(using=OrderSideDeserializer.class) Side side,
            @JsonDeserialize(using=OrderQuantityDeserializer.class) Integer quantity) {
        public Request {
            if (side == null) throw new IllegalArgumentException("Order side required");
        }
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void unexpected(String field,Object value) { throw new IllegalArgumentException("Unexpected order field"); }
    }
    public record Lookup(String outcome, PaperTrading.Fill order) {}

    @PutMapping("/account") public Map<String,String> issue(Authentication user) {
        return Map.of("id",trading.issue(user.getName()));
    }
    @GetMapping("/account") public PaperTrading.Portfolio portfolio(Authentication user) {
        return trading.portfolio(user.getName());
    }
    public record DisplayCandidate(Long price, Long availableQuantity, String session, Long receivedAt, String reason, String environment, String generation) {}
    public record DisplayQuote(String source, boolean available, String decision, long observedAt, PaperMarket.SessionEvidence evidence,
                               DisplayCandidate candidate, PaperMarket.Policy policy, PaperMarket.Facts facts) {}

    @GetMapping("/quote")
    public DisplayQuote quote(@RequestParam Side side) {
        var q = market.quote(side);
        return new DisplayQuote(q.source(), q.available(), q.decision(), q.observedAt(), q.evidence(), display(q), q.policy(), q.facts());
    }

    static DisplayCandidate display(PaperMarket.Quote q) {
        var c = q.candidate();
        // A read-only KIS session alone does not authorize displaying execution prices on this route.
        return new DisplayCandidate(q.available() ? c.price() : null,
                q.available() ? c.availableQuantity() : null, c.session().name(), c.receivedAt(), c.reason().name(),
                q.available() ? c.environment() : null, q.available() ? c.generation() : null);
    }
    @PostMapping("/accounts/{id}/orders") public PaperTrading.Fill order(Authentication user,@PathVariable String id,
            @RequestHeader("Idempotency-Key") String key,@RequestBody Request request) {
        return trading.execute(user.getName(),id,key,request.symbol(),request.side(),request.quantity());
    }
    @GetMapping("/accounts/{id}/orders") public List<PaperTrading.Fill> orders(Authentication user,@PathVariable String id,
            @RequestParam(defaultValue="0") int page) { return trading.history(user.getName(),id,page); }
    @GetMapping("/accounts/{id}/orders/search")
    public PaperTrading.HistoryWindow search(Authentication user, @PathVariable String id,
            @RequestParam(required=false) String symbol, @RequestParam(required=false) Side side,
            @RequestParam(required=false) java.time.LocalDate from, @RequestParam(required=false) java.time.LocalDate to,
            @RequestParam(required=false) String cursor) {
        return trading.search(user.getName(), id, symbol, side, from, to, cursor);
    }
    @GetMapping("/accounts/{id}/orders/by-key") public Lookup lookup(Authentication user,@PathVariable String id,@RequestParam String key) {
        var order=trading.lookup(user.getName(),id,key);
        return new Lookup(order==null?"NOT_FOUND_YET":"CONFIRMED",order);
    }
    @ExceptionHandler(ResponseStatusException.class) public ResponseEntity<Map<String,String>> business(ResponseStatusException e) {
        return ResponseEntity.status(e.getStatusCode()).body(Map.of("code",e.getReason()));
    }
}
