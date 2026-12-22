package com.lee.AllInOneStocks.kis;

import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@ConditionalOnProperty(name="service.surface",havingValue="PAPER",matchIfMissing=true)
@RequestMapping("/api/catalog/market-information")
public class MarketInformationController {
    private final KisReadOnlyProvider provider;
    private final KrxSessionPolicy calendar;
    public MarketInformationController(KisReadOnlyProvider provider,KrxSessionPolicy calendar) {
        this.provider=provider;this.calendar=calendar;
    }
    @GetMapping("/{group}")
    public ResponseEntity<Map<String,Object>> read(@PathVariable String group) {
        if (!"sectors".equals(group) && !MarketInformation.INDICES.containsKey(group))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(provider.information(group,calendar));
    }
}
