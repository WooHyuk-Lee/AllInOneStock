package com.lee.AllInOneStocks.kis;

import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelOption;
import io.netty.channel.ConnectTimeoutException;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.timeout.ReadTimeoutException;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import reactor.core.publisher.Mono;
import reactor.netty.http.HttpProtocol;
import reactor.netty.http.client.HttpClient;
import reactor.netty.resources.ConnectionProvider;

/** Direct HTTPS/1.1 with no replay, redirect, credential negotiation or cookie store. */
final class KisHttpsWire implements KisTransport.Wire, AutoCloseable {
    private static final int MAX_BODY = 1 << 20;
    private final ConnectionProvider pool = ConnectionProvider.builder("kis-read-only")
            .maxConnections(1).pendingAcquireTimeout(Duration.ofSeconds(5)).build();
    private final HttpClient client = HttpClient.create(pool).protocol(HttpProtocol.HTTP11)
            .secure().noProxy().disableRetry(true).followRedirect(false)
            .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 5000)
            .responseTimeout(Duration.ofSeconds(5));

    @Override
    public KisTransport.Reply exchange(URI uri, String method, Map<String, String> headers, byte[] body) {
        if (!"https".equals(uri.getScheme())) throw new KisTransport.Failure("HTTPS_REQUIRED");
        var sender = client.headers(h -> headers.forEach(h::set)).request(HttpMethod.valueOf(method)).uri(uri);
        var request = method.equals("POST") ? sender.send(Mono.just(Unpooled.wrappedBuffer(body))) : sender;
        return request.response((response, content) -> {
            int status = response.status().code();
            if (status != 200) return Mono.just(new KisTransport.Reply(status, new byte[0]));
            String continuation = response.responseHeaders().get("tr_cont");
            return content.collect(ByteArrayOutputStream::new, (bytes, chunk) -> {
                int count = chunk.readableBytes();
                if (count > MAX_BODY - bytes.size()) throw new KisTransport.Failure("RESPONSE_TOO_LARGE");
                byte[] part = new byte[count];
                chunk.readBytes(part);
                bytes.writeBytes(part);
            }).map(bytes -> new KisTransport.Reply(status, bytes.toByteArray(), continuation))
              .timeout(Duration.ofSeconds(10), Mono.error(new KisTransport.Failure("BODY_DEADLINE")));
        }).single().timeout(Duration.ofSeconds(20))
          .onErrorMap(e -> !(e instanceof KisTransport.Failure), e -> {
              String code = "TRANSPORT_OUTCOME_UNKNOWN";
              if (e instanceof ConnectTimeoutException) code = "CONNECT_TIMEOUT";
              else if (e instanceof ReadTimeoutException) code = "READ_TIMEOUT";
              else if (e instanceof TimeoutException) code = "REQUEST_DEADLINE";
              return new KisTransport.Failure(code);
          }).block();
    }

    @Override
    public void close() {
        pool.disposeLater().block(Duration.ofSeconds(5));
    }
}
