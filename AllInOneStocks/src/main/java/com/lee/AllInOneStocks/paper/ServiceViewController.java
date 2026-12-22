package com.lee.AllInOneStocks.paper;

import com.lee.AllInOneStocks.global.config.ServiceSurface;
import com.lee.AllInOneStocks.kis.KisPriceContract.Side;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/service")
@RequiredArgsConstructor
public class ServiceViewController {
    private final ServiceSurface surface;
    private final PaperMarket market;
    private final PaperTrading trading;

    public record View(ServiceSurface.Mode mode, String source) {}
    public record SideView(String source, boolean available, String decision, long observedAt,
                           PaperController.DisplayCandidate candidate, PaperMarket.Policy policy, PaperMarket.Facts facts) {}
    public record Snapshot(String symbol, Long mark, Long markTime, SideView buy, SideView sell) {}

    @GetMapping
    public View view() {
        return new View(surface.mode(), surface.demo() ? "DEMO" : market.source());
    }

    // Reads the server's existing in-memory decisions. A view never obtains a grant or issues a provider request.
    @GetMapping("/market")
    public Snapshot snapshot(@RequestParam String symbol) {
        var lane = market.authority(symbol);
        if (surface.demo() || lane == null || !trading.eligible(symbol)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var mark = lane.valuation();
        return new Snapshot(symbol, mark.price(), mark.sourceTime(), side(lane,Side.BUY), side(lane,Side.SELL));
    }

    private SideView side(PaperMarket lane,Side side) {
        var q = lane.quote(side);
        return new SideView(q.source(), q.available(), q.decision(), q.observedAt(), PaperController.display(q),
                q.policy(), q.facts());
    }
}
