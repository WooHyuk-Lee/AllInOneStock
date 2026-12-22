package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.*;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.Set;

/** Compiled only in the test source set. Both transports terminate on container loopback. */
@Configuration
@Profile("catalog-wire-fixture")
public class CatalogWireFixture {
    @Bean(initMethod="start",destroyMethod="close") CatalogWireServer marketWireServer(){return new CatalogWireServer();}
    @Bean @Primary KrxSessionPolicy wireCalendar() {
        // A deterministic open session for the loopback transport, including after-hours CI.
        return new KrxSessionPolicy() {
            @Override public Session at(long now) { return Session.CONTINUOUS; }
            @Override public PaperScheduleChecks.Decision scheduleDecision(String env,long now) {
                return new PaperScheduleChecks.Decision(1,null);
            }
        };
    }
    @Bean com.lee.AllInOneStocks.paper.PaperMarket.MultiExecutionGrant loopbackGrant(KisReadOnlyConfig config) {
        if (!"SYNTHETIC".equals(config.displaySource()) || !config.socket().startsWith("ws://127.0.0.1:"))
            throw new IllegalArgumentException("Loopback fixture required");
        return (symbol,generation) -> Set.of("005930","000660").contains(symbol)
            && generation!=null && !CatalogWireServer.denied.contains(symbol);
    }
    @Bean @Primary KisReadOnlyConfig fixtureCatalogConfig() {
        return new KisReadOnlyConfig() {
            @Override public String displaySource(){return "SYNTHETIC";}
            @Override public String socket(){return "ws://127.0.0.1:19044/ticks";}
        };
    }
    @Bean @Primary KisTransport fixtureCatalogTransport(KisReadOnlyConfig config,ObjectMapper mapper,CatalogWireServer server,PaperGateB gate) {
        HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        return new KisTransport(config,mapper,(address,method,headers,body)->{
            var uri=URI.create("http://127.0.0.1:19044/fixture"+address.getRawPath()
                    +(address.getRawQuery()==null?"":"?"+address.getRawQuery()));
            var request=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(3))
                    .method(method,HttpRequest.BodyPublishers.ofByteArray(body==null?new byte[0]:body)).build();
            var response=client.send(request,HttpResponse.BodyHandlers.ofByteArray());
            return new KisTransport.Reply(response.statusCode(),response.body());
        },Clock.systemUTC(),gate);
    }
}
