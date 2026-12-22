package com.lee.AllInOneStocks.insights;

import org.springframework.stereotype.Component;
import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;

/** Fixed official hosts only. Never fetch article links or accept caller-supplied endpoints. */
@Component
public class InsightHttp {
    private static final org.slf4j.Logger DIAGNOSTICS=org.slf4j.LoggerFactory.getLogger("insights.diagnostics");
    private final java.util.concurrent.atomic.AtomicLong attempts=new java.util.concurrent.atomic.AtomicLong();
    static final int MAX_BYTES = 262144;
    private static final Set<String> HOSTS = Set.of("api.bls.gov", "data.bts.gov", "api.stlouisfed.org", "naverapihub.apigw.ntruss.com", "ecos.bok.or.kr");
    public static class Failure extends RuntimeException {
        public final String reason;
        public Failure(String reason) { super(reason); this.reason = reason; }
    }
    static void validate(URI uri) {
        if (!"https".equals(uri.getScheme()) || !HOSTS.contains(uri.getHost()) || uri.getUserInfo()!=null
                || (uri.getPort()!=-1 && uri.getPort()!=443) || uri.getFragment()!=null) throw new Failure("INVALID_ENDPOINT");
    }
    public String get(URI uri, Map<String,String> headers) {
        validate(uri);
        HttpURLConnection c=null;
        try {
            c=open(uri);
            c.setInstanceFollowRedirects(false); c.setConnectTimeout(2000); c.setReadTimeout(4000);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("User-Agent", "AllInOneStock/1.0 public-statistics");
            headers.forEach(c::setRequestProperty);
            // Only the validated public host and counter; never URI, query, headers or response body.
            DIAGNOSTICS.debug("insight-provider host={} attempt={}",uri.getHost(),attempts.incrementAndGet());
            int status=c.getResponseCode();
            DIAGNOSTICS.debug("insight-provider host={} status={}",uri.getHost(),status);
            if(status!=200) throw new Failure(status==401||status==403?"AUTH_FAILED":status==429?"RATE_LIMITED":status>=500?"PROVIDER_ERROR":"HTTP_ERROR");
            int limit="ecos.bok.or.kr".equals(uri.getHost())?524288:MAX_BYTES;
            if(c.getContentLengthLong()>limit) throw new Failure("RESPONSE_TOO_LARGE");
            try(InputStream in=c.getInputStream()) { return bounded(in,limit); }
        } catch(SocketTimeoutException e) { throw new Failure("TIMEOUT"); }
        catch(IOException e) { throw new Failure("CONNECTION_FAILED"); }
        finally { if(c!=null)c.disconnect(); }
    }
    protected HttpURLConnection open(URI uri) throws IOException { return (HttpURLConnection)uri.toURL().openConnection(); }
    static String bounded(InputStream in) throws IOException { return bounded(in,MAX_BYTES); }
    static String bounded(InputStream in,int limit) throws IOException {
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(4);
        ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] chunk=new byte[8192];
        for(int size;(size=in.read(chunk))!=-1;) {
            if(System.nanoTime()>deadline)throw new Failure("TIMEOUT");
            if(out.size()+size>limit)throw new Failure("RESPONSE_TOO_LARGE");
            out.write(chunk,0,size);
        }
        return out.toString(StandardCharsets.UTF_8);
    }
}
