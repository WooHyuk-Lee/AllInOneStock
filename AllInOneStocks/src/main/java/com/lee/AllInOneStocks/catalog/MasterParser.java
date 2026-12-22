package com.lee.AllInOneStocks.catalog;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.*;
import java.text.Normalizer;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.zip.*;
import static com.lee.AllInOneStocks.catalog.MasterSource.Market;

final class MasterParser {
    private static final Charset CP949 = Charset.forName("MS949");
    private static final int MAX_EXPANDED = 8 * 1024 * 1024;
    record Row(String code, String isin, String name, String normalized, String initials, Market market,
               String product, String group, String etp, String spac, String preferred) {}
    record Snapshot(String hash, List<Row> rows, int kospi, int kosdaq) {}

    static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("(?U)\\s+", "");
    }

    static String initials(String normalized) {
        StringBuilder out = new StringBuilder();
        normalized.codePoints().forEach(c -> out.appendCodePoint(c >= 0xac00 && c <= 0xd7a3
                ? 0x1100 + (c - 0xac00) / 588 : c));
        return out.toString();
    }

    static Snapshot read(Path directory) throws IOException {
        MessageDigest hash;
        try { hash = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
        List<Row> rows = new ArrayList<>();
        Set<String> codes = new HashSet<>(), isins = new HashSet<>();
        int kospi = 0;
        for (Market market : Market.values()) {
            Path file = directory.resolve(market.file());
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > MasterSource.ZIP_LIMIT)
                throw new IOException("MISSING_OR_OVERSIZED_ARCHIVE");
            // Hash and decode the same bounded bytes, even if an operator replaces the input.
            byte[] zipped;
            try (var in = Files.newInputStream(file)) { zipped = in.readNBytes(MasterSource.ZIP_LIMIT + 1); }
            if (zipped.length > MasterSource.ZIP_LIMIT) throw new IOException("ARCHIVE_LIMIT");
            byte[] bytes = unpack(zipped, market);
            hash.update(market.name().getBytes(StandardCharsets.US_ASCII));
            hash.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
            hash.update(bytes);
            int start = 0, before = rows.size();
            for (int i = 0; i <= bytes.length; i++) {
                if (i != bytes.length && bytes[i] != '\n') continue;
                if (i == bytes.length && start == i) break;
                int end = i > start && bytes[i - 1] == '\r' ? i - 1 : i;
                Row row = line(Arrays.copyOfRange(bytes, start, end), market);
                if (!codes.add(row.code()) || !isins.add(row.isin())) throw new IOException("DUPLICATE_ID");
                rows.add(row);
                start = i + 1;
            }
            if (rows.size() == before) throw new IOException("EMPTY_FILE");
            if (market == Market.KOSPI) kospi = rows.size();
        }
        return new Snapshot(HexFormat.of().formatHex(hash.digest()), rows, kospi, rows.size() - kospi);
    }

    private static byte[] unpack(byte[] zipped, Market market) throws IOException {
        // Single-disk ZIP with one central-directory entry. The stream also verifies decompressed length and CRC.
        int end = zipped.length - 22;
        if (end < 0 || zipped[end] != 0x50 || zipped[end+1] != 0x4b || zipped[end+2] != 5
                || zipped[end+3] != 6 || zipped[end+8] != 1 || zipped[end+9] != 0
                || zipped[end+10] != 1 || zipped[end+11] != 0) throw new IOException("ZIP_DIRECTORY");
        var central = ByteBuffer.wrap(zipped).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int offset = central.getInt(end+16), size = central.getInt(end+12);
        if (offset < 0 || size < 46 || (long)offset+size != end || central.getInt(offset) != 0x02014b50)
            throw new IOException("ZIP_DIRECTORY");
        int nameLength=Short.toUnsignedInt(central.getShort(offset+28));
        if (central.getInt(end+4)!=0 || central.getShort(end+20)!=0 || central.getInt(offset+42)!=0
                || nameLength!=market.entry().length() || size!=46+nameLength
                    +Short.toUnsignedInt(central.getShort(offset+30))+Short.toUnsignedInt(central.getShort(offset+32))
                || !market.entry().equals(ascii(zipped,offset+46,nameLength))) throw new IOException("ZIP_DIRECTORY_ENTRY");
        try (var in = new ZipInputStream(new ByteArrayInputStream(zipped))) {
            ZipEntry entry = in.getNextEntry();
            if (entry == null || !market.entry().equals(entry.getName()) || entry.isDirectory())
                throw new IOException("ZIP_ENTRY");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            MasterSource.copy(in, out, MAX_EXPANDED, System.nanoTime() + TimeUnit.SECONDS.toNanos(10));
            if (in.getNextEntry() != null || Integer.toUnsignedLong(central.getInt(offset+16)) != entry.getCrc()
                    || central.getInt(offset+24) != out.size()) throw new IOException("ZIP_CONTENT");
            return out.toByteArray();
        }
    }

    static Row line(byte[] bytes, Market market) throws IOException {
        int tail = bytes.length - market.tail;
        if (tail != 61) throw new IOException("LAYOUT_CHANGED");
        String code = ascii(bytes, 0, 9).stripTrailing(), isin = ascii(bytes, 9, 12);
        String name = CP949.newDecoder().decode(ByteBuffer.wrap(bytes, 21, tail-21)).toString().strip();
        String flags = ascii(bytes, tail, market.tail);
        if (!code.matches("[A-Z0-9]{6,9}") || !isin.matches("[A-Z]{2}[A-Z0-9]{9}[0-9]")
                || name.isBlank() || name.codePoints().anyMatch(Character::isISOControl))
            throw new IOException("INVALID_IDENTITY");
        String group = flags.substring(0,2), etp = field(flags,market.etp).trim(),
                spac = field(flags,market.spac), pref = field(flags,market.preferred);
        String product = switch (group) {
            case "EF" -> "ETF";
            case "EN" -> "ETN";
            case "ST" -> !etp.isEmpty() ? "UNKNOWN" : "Y".equals(spac) ? "SPAC" : !"N".equals(spac) ? "UNKNOWN"
                    : switch (pref) { case "0" -> "COMMON"; case "1","2" -> "PREFERRED"; default -> "UNKNOWN"; };
            default -> "UNKNOWN";
        };
        String normalized = normalize(name);
        return new Row(code,isin,name,normalized,initials(normalized),market,product,group,etp,spac,pref);
    }
    private static String field(String text, int index) { return text.substring(index,index+1); }
    private static String ascii(byte[] bytes, int offset, int length) throws IOException {
        for (int i=offset;i<offset+length;i++) if (bytes[i]<32 || bytes[i]>126) throw new IOException("INVALID_ASCII");
        return new String(bytes,offset,length,StandardCharsets.US_ASCII);
    }
}
