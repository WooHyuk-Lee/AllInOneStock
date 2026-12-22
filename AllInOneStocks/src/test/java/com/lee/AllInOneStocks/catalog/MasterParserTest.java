package com.lee.AllInOneStocks.catalog;

import static org.junit.jupiter.api.Assertions.*;
import static com.lee.AllInOneStocks.catalog.MasterSource.Market.*;
import java.io.*;
import java.nio.charset.Charset;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class MasterParserTest {
    @TempDir Path dir;
    static byte[] record(MasterSource.Market market,String code,String name,String group,char preferred,char spac) {
        byte[] data=new byte[61+market.tail];Arrays.fill(data,(byte)' ');
        byte[] id=String.format("%-9s",code).concat("KR7000000001").getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        System.arraycopy(id,0,data,0,21);
        byte[] text=name.getBytes(Charset.forName("MS949")); System.arraycopy(text,0,data,21,text.length);
        data[61]=(byte)group.charAt(0);data[62]=(byte)group.charAt(1);
        data[61+market.spac]=(byte)spac;data[61+market.preferred]=(byte)preferred;
        return data;
    }
    void zip(MasterSource.Market market,String entry,byte[] bytes) throws IOException {
        try(var z=new ZipOutputStream(Files.newOutputStream(dir.resolve(market.file())))) {
            z.putNextEntry(new ZipEntry(entry));z.write(bytes);z.closeEntry();
        }
    }
    @ParameterizedTest @EnumSource(MasterSource.Market.class)
    void koreanNameAndLeadingZeros(MasterSource.Market m) throws IOException {
        var row=MasterParser.line(record(m,"001234","가상 Alpha","ST",'0','N'),m);
        assertEquals("001234",row.code());assertEquals("가상alpha",row.normalized());
        assertEquals(MasterParser.normalize("ㄱㅅALPHA"),row.initials());assertEquals("COMMON",row.product());
    }
    @Test void productFlagsPreserved() throws IOException {
        for(String[] fields:new String[][]{{"EF","0","N","ETF"},{"EN","0","N","ETN"},{"ST","2","N","PREFERRED"},
                {"ST","0","Y","SPAC"},{"ZZ","0","N","UNKNOWN"},{"ST","9","N","UNKNOWN"}}) {
            var row=MasterParser.line(record(KOSPI,"Q000001","Test",fields[0],fields[1].charAt(0),fields[2].charAt(0)),KOSPI);
            assertEquals(fields[3],row.product()); assertEquals(fields[0],row.group());
        }
    }
    @Test void rejectsMalformedEncodingAndUnexpectedWidth() {
        byte[] b=record(KOSDAQ,"001234","test","ST",'0','N');b[21]=(byte)0xff;
        assertThrows(IOException.class,()->MasterParser.line(b,KOSDAQ));
        assertThrows(IOException.class,()->MasterParser.line(Arrays.copyOf(b,b.length-1),KOSDAQ));
    }
    @Test void rejectsCrossMarketDuplicates() throws IOException {
        for(var m:MasterSource.Market.values()) zip(m,m.entry(),record(m,"000001","A","ST",'0','N'));
        assertThrows(IOException.class,()->MasterParser.read(dir));
    }
    @Test void rejectsWrongEntryAndPartialDownload() throws IOException {
        byte[] r=record(KOSPI,"000001","A","ST",'0','N');
        zip(KOSPI,"elsewhere.mst",r);assertThrows(IOException.class,()->MasterParser.read(dir));
        zip(KOSPI,KOSPI.entry(),r);
        Path p=dir.resolve(KOSPI.file());byte[] z=Files.readAllBytes(p);Files.write(p,Arrays.copyOf(z,z.length-1));
        assertThrows(IOException.class,()->MasterParser.read(dir));
    }
    @Test void unsuccessfulDownloadStopsBeforeWriting() throws IOException {
        var conn=org.mockito.Mockito.mock(javax.net.ssl.HttpsURLConnection.class);
        var file=dir.resolve("failed.zip");
        org.mockito.Mockito.when(conn.getResponseCode()).thenReturn(503);
        assertThrows(IOException.class,()->MasterSource.receive(conn,file));
        assertFalse(Files.exists(file));
        org.mockito.Mockito.verify(conn).setInstanceFollowRedirects(false);
        org.mockito.Mockito.verify(conn).disconnect();
    }
    @Test void connectTimeoutIsPropagatedWithoutRetry() throws IOException {
        var conn=org.mockito.Mockito.mock(javax.net.ssl.HttpsURLConnection.class);
        org.mockito.Mockito.when(conn.getResponseCode()).thenThrow(new java.net.SocketTimeoutException());
        assertThrows(java.net.SocketTimeoutException.class,()->MasterSource.receive(conn,dir.resolve("timeout.zip")));
        org.mockito.Mockito.verify(conn).getResponseCode();
        org.mockito.Mockito.verify(conn).setConnectTimeout(7000);
        org.mockito.Mockito.verify(conn).setReadTimeout(7000);
        org.mockito.Mockito.verify(conn).disconnect();
    }
    @Test void anUnknownEtpFlagCannotBecomeOrdinaryStock() throws IOException {
        byte[] bytes=record(KOSPI,"000001","ABC","ST",'0','N');
        bytes[61+KOSPI.etp]='Z';
        assertEquals("UNKNOWN",MasterParser.line(bytes,KOSPI).product());
    }
    @Test void transferBudgetAndDeadline() {
        assertThrows(IOException.class,()->MasterSource.copy(new ByteArrayInputStream(new byte[9]),new ByteArrayOutputStream(),8,Long.MAX_VALUE));
        assertThrows(IOException.class,()->MasterSource.copy(new ByteArrayInputStream(new byte[1]),new ByteArrayOutputStream(),8,System.nanoTime()-1));
    }
}
