package com.lee.AllInOneStocks.catalog;

import java.util.List;
import com.lee.AllInOneStocks.global.config.ServiceSurface;
import org.springframework.boot.ApplicationRunner;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

@RestController
public class CatalogController {
    private final StockCatalog catalog;
    private final ServiceSurface surface;
    CatalogController(StockCatalog catalog,ServiceSurface surface) { this.catalog=catalog;this.surface=surface; }
    private void paper() { if (surface.demo()) throw new ResponseStatusException(NOT_FOUND); }

    @GetMapping("/api/catalog/status")
    StockCatalog.State status() { paper(); return catalog.state(); }
    @GetMapping("/api/catalog/search")
    List<StockCatalog.Item> search(@RequestParam(defaultValue="") String q,@RequestParam(required=false) String market,
                                   @RequestParam(defaultValue="12") int limit) {
        paper(); return catalog.search(q,market,limit);
    }
    @GetMapping("/api/catalog/suggestions")
    List<StockCatalog.Item> suggestions() { paper(); return catalog.suggestions(); }
    @GetMapping("/api/catalog/symbols/{code}")
    StockCatalog.Item symbol(@PathVariable String code) { paper(); return catalog.get(code); }
    @PostMapping("/api/admin/catalog/refresh")
    ResponseEntity<StockCatalog.Refresh> refresh() {
        paper();
        var result=catalog.refresh();
        return ResponseEntity.status(result.accepted()?OK:UNPROCESSABLE_ENTITY).body(result);
    }

    @Bean
    @ConditionalOnProperty(name="catalog.import-on-start",havingValue="true")
    ApplicationRunner importMountedSnapshot() {
        return args -> {
            paper();
            var result=catalog.refresh();
            if (!result.accepted()) LoggerFactory.getLogger(CatalogController.class)
                    .warn("Local catalog import rejected: {} (revision {})",result.outcome(),result.revision());
        };
    }
}
