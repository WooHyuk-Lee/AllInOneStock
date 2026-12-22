package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.Clock;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

/** Only the physical transport and trading calendar are synthetic in this rehearsal. */
@Configuration
@Profile("bounded-wire-fixture")
public class BoundedWireFixture {
    @Bean @Primary PaperGateB boundedTestPermit(KisReadOnlyConfig config, KisFeed feed, JdbcTemplate db,
                                                ObjectMapper mapper, Environment env) {
        if (!config.multiExecution || !"SYNTHETIC".equals(config.displaySource())
                || !config.socket().startsWith("ws://127.0.0.1:")) throw new IllegalStateException("Loopback required");
        var gate = new PaperGateB(Clock.systemUTC(), Path.of("/run/gate-b-ledger"));
        try {
            gate.arm(config, feed, db, mapper, Path.of("/run/gate-b/approval.json"), Path.of("/app/app.jar"),
                    System.getenv("HOSTNAME"), env.getRequiredProperty("paper.gate-b.image"));
        } catch (Exception rejected) {
            gate.close();
        }
        return gate;
    }
}
