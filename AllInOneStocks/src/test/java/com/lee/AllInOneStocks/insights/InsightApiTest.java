package com.lee.AllInOneStocks.insights;
import org.junit.jupiter.api.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.mockito.Mockito.*;

class InsightApiTest {
    InsightService service;MockMvc mvc;
    @BeforeEach void setup(){service=new InsightService(new InsightProviders(mock(InsightHttp.class),false,false,"",false,"",""));mvc=MockMvcBuilders.standaloneSetup(new InsightController(service)).build();}
    @AfterEach void close(){service.close();}
    @Test void validReadOnlyCatalog()throws Exception{mvc.perform(get("/api/market/insights/indicators")).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andExpect(jsonPath("$.length()").value(6)).andExpect(jsonPath("$[0].value").isEmpty());}
    @Test void queryBounded()throws Exception{mvc.perform(get("/api/market/insights/indicators?months=99999")).andExpect(status().isBadRequest());mvc.perform(get("/api/market/insights/indicators?country=evil")).andExpect(status().isBadRequest());mvc.perform(get("/api/market/insights/news?topic=%3Cscript%3E")).andExpect(status().isBadRequest());}
    @Test void emptyCountryAndUnsupportedProvider()throws Exception{mvc.perform(get("/api/market/insights/indicators?group=risk&country=JP")).andExpect(jsonPath("$.length()").value(0));mvc.perform(get("/api/market/insights/news?provider=GOOGLE")).andExpect(jsonPath("$.status").value("UNSUPPORTED"));}
    @Test void noNewsCredentialNoFakeArticles()throws Exception{mvc.perform(get("/api/market/insights/news")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NOT_CONFIGURED")).andExpect(jsonPath("$.items.length()").value(0));}
}
