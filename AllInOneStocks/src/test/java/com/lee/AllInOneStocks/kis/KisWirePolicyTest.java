package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.assertj.core.api.Assertions.*;

class KisWirePolicyTest {
    @Test void rejectsPlaintextBeforeConnect() {
        try (var wire = new KisHttpsWire()) {
            assertThatThrownBy(() -> wire.exchange(URI.create("http://127.0.0.1"), "GET", Map.of(), new byte[0]))
                    .hasMessage("HTTPS_REQUIRED");
        }
    }

    @ParameterizedTest
    @CsvSource({"'',ABSENT_OR_BLANK","E,E","D,D","M,M","unexpected,OTHER"})
    void onlyKnownContinuationLabelsReachDiagnostics(String header, String label, @TempDir Path dir) {
        var c = new KisReadOnlyConfig();
        c.enabled = true;
        c.gateA = true;
        c.key = c.secret = "fixture";
        c.gateDate = LocalDate.now(KisBars.SEOUL).toString();
        c.gateSessionId = UUID.randomUUID().toString();
        c.controlDir = dir.toString();
        var t = new KisTransport(c,new ObjectMapper(),(u,m,h,b) ->
                new KisTransport.Reply(200,"{\"rt_cd\":\"0\"}".getBytes(),header), Clock.systemUTC());
        var op = KisTransport.Operation.HOLIDAY;
        Runnable invoke = () -> t.call(op,KisTransport.statusQuery(op,c.gateDate.replace("-","")),Map.of(),"fixture");
        if (label.equals("M") || label.equals("OTHER")) assertThatThrownBy(invoke::run).hasMessage("INCOMPLETE_PAGE");
        else invoke.run();
        assertThat(t.diagnostics().get("continuation")).isEqualTo(Map.of(op,label));
    }
}
