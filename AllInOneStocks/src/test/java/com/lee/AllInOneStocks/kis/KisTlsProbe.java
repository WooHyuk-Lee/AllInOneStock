package com.lee.AllInOneStocks.kis;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSocket;

/** Separate JVM per trust setting so the default TLS context cannot leak between cases. */
public final class KisTlsProbe {
    public static void main(String[] args) throws Exception {
        boolean trusted = switch (args[0]) {
            case "trusted" -> true;
            case "untrusted" -> false;
            default -> throw new IllegalArgumentException("Unknown TLS case");
        };
        var store = Files.createTempDirectory("kis-tls").resolve("loopback.p12").toString();
        String password = UUID.randomUUID().toString();
        var keytool = new ProcessBuilder(System.getProperty("java.home") + "/bin/keytool",
                "-genkeypair", "-alias", "loopback", "-keyalg", "EC", "-dname", "CN=loopback",
                "-ext", "SAN=IP:127.0.0.1", "-storetype", "PKCS12", "-keystore", store,
                "-storepass", password).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        if (keytool.waitFor() != 0) throw new AssertionError("Loopback certificate setup");
        System.setProperty("javax.net.ssl.keyStore", store);
        System.setProperty("javax.net.ssl.keyStorePassword", password);
        if (trusted) {
            System.setProperty("javax.net.ssl.trustStore", store);
            System.setProperty("javax.net.ssl.trustStorePassword", password);
        }
        var received = new AtomicInteger();
        var idle = new CountDownLatch(1);
        try (var server = (SSLServerSocket) SSLServerSocketFactory.getDefault()
                .createServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(8000);
            var receiver = new FutureTask<>(() -> {
                for (int i = 0; i < (trusted ? 2 : 1); i++) {
                    try (var socket = (SSLSocket) server.accept()) {
                        socket.setSoTimeout(5000);
                        var input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                        if (input.readLine() == null) continue;
                        received.incrementAndGet();
                        String header;
                        do {
                            header = input.readLine();
                            if (header == null) throw new AssertionError("Incomplete request");
                        } while (!header.isEmpty());
                        socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}".getBytes(StandardCharsets.US_ASCII));
                        socket.setSoTimeout(200);
                        try {
                            input.read();
                            throw new AssertionError("Connection closed before pool disposal");
                        } catch (SocketTimeoutException expected) {
                            idle.countDown();
                        }
                        socket.setSoTimeout(5000);
                        return input.read() == -1;
                    } catch (SSLException expected) {
                        if (i != 0) throw expected;
                    }
                }
                return !trusted;
            });
            new Thread(receiver, "kis-loopback-tls").start();
            int port = server.getLocalPort();
            try (var wire = new KisHttpsWire()) {
                String host = trusted ? "localhost" : "127.0.0.1";
                try {
                    wire.exchange(URI.create("https://" + host + ":" + port + "/"), "GET", Map.of(), new byte[0]);
                    throw new AssertionError("Invalid TLS accepted");
                } catch (KisTransport.Failure expected) {
                    if (!"TRANSPORT_OUTCOME_UNKNOWN".equals(expected.getMessage())) throw expected;
                }
                if (trusted) {
                    var ok = wire.exchange(URI.create("https://127.0.0.1:" + port + "/"), "GET", Map.of(), new byte[0]);
                    if (ok.status() != 200 || !idle.await(3, TimeUnit.SECONDS)) throw new AssertionError("Expected idle pooled socket");
                }
            }
            if (!receiver.get(8, TimeUnit.SECONDS) || received.get() != (trusted ? 1 : 0))
                throw new AssertionError("Unexpected HTTP request count or missing EOF");
        }
        System.out.println("KIS_PROBE {\"tls\":\"" + args[0] + "\",\"result\":\"PASS\",\"httpReceived\":" + received.get() + "}");
    }
}
