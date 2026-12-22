package com.lee.AllInOneStocks.catalog;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import javax.net.ssl.HttpsURLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Operator-only download. The web application never invokes this entry point. */
public final class MasterSource {
    private MasterSource() {}
    static final int ZIP_LIMIT = 2 * 1024 * 1024;
    public enum Market {
        KOSPI(227, 22, 29, 158), KOSDAQ(221, 18, 24, 153);
        final int tail, etp, spac, preferred;
        Market(int tail, int etp, int spac, int preferred) {
            this.tail = tail; this.etp = etp; this.spac = spac; this.preferred = preferred;
        }
        String entry() { return name().toLowerCase(Locale.ROOT) + "_code.mst"; }
        String file() { return entry() + ".zip"; }
    }
    static void copy(InputStream in, OutputStream out, long cap, long deadline) throws IOException {
        byte[] buffer = new byte[8192];
        int size; long total = 0;
        while ((size = in.read(buffer)) != -1) {
            total += size;
            if (total > cap || System.nanoTime() - deadline >= 0) throw new IOException("MASTER_READ_LIMIT");
            out.write(buffer, 0, size);
        }
    }
    static void download(Market market, Path file) throws IOException {
        URI uri = URI.create("https://new.real.download.dws.co.kr/common/master/" + market.file());
        var connection = (HttpsURLConnection) uri.toURL().openConnection();
        receive(connection, file);
    }
    static void receive(HttpsURLConnection connection, Path file) throws IOException {
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(7000);
        connection.setReadTimeout(7000);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
        try {
            if (connection.getResponseCode() != 200 || connection.getContentLengthLong() > ZIP_LIMIT)
                throw new IOException("MASTER_DOWNLOAD_REJECTED");
            try (var in = connection.getInputStream(); var out = Files.newOutputStream(file)) {
                copy(in, out, ZIP_LIMIT, deadline);
            }
            if (connection.getContentLengthLong() >= 0 && Files.size(file) != connection.getContentLengthLong())
                throw new IOException("MASTER_LENGTH_MISMATCH");
        } finally { connection.disconnect(); }
    }
    public static void main(String[] args) throws IOException {
        if (args.length != 1) throw new IllegalArgumentException("Expected a new, private snapshot directory");
        Path dest = Path.of(args[0]).toAbsolutePath();
        if (Files.exists(dest)) throw new IOException("Snapshot already exists");
        Files.createDirectories(dest.getParent());
        Path temp = Files.createTempDirectory(dest.getParent(), ".master-");
        try {
            for (Market m : Market.values()) download(m, temp.resolve(m.file()));
            Files.move(temp, dest, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            for (Market m : Market.values()) Files.deleteIfExists(temp.resolve(m.file()));
            Files.deleteIfExists(temp);
        }
    }
}
