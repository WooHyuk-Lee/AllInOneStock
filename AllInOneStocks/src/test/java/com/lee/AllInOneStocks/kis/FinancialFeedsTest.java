package com.lee.AllInOneStocks.kis;

import com.lee.AllInOneStocks.global.websocket.KisFrameParser.Event;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class FinancialFeedsTest {
    private final KisReadOnlyConfig config = new KisReadOnlyConfig();
    private FinancialFeeds registry() {
        config.enabled=true; config.multiSymbol=true; config.reviewSymbols="005930,000660";
        return new FinancialFeeds(config,new KisFeed(null,config),"005930,000660");
    }

    @Test void serverOwnsChannelsAcrossBrowserDepartures() {
        var streams=new MarketSubscriptions();
        streams.attachFinancialFeeds(registry());
        streams.reset("first");
        assertThat(streams.commands(1)).hasSize(4);
        streams.join("browser","000660"); streams.leave("browser",2);
        assertThat(streams.commands(4000)).isEmpty();
        assertThat(streams.hasConsumers()).isTrue();
    }

    @Test void authorityRequiresOwnAcknowledgementAndCurrentGeneration() {
        var feeds=registry(); long now=System.currentTimeMillis();
        var tick=new Event("000660",now,101,0,0,500,"OPEN",null,1);
        var lane=feeds.lanes().get("000660");
        feeds.connection("first");
        feeds.acknowledged("first","005930",MarketSubscriptions.TRADE);
        feeds.event("first",MarketSubscriptions.TRADE,tick,now);
        assertThat(lane.snapshot().trade()).isNull();
        feeds.acknowledged("first","000660",MarketSubscriptions.TRADE);
        feeds.event("first",MarketSubscriptions.BOOK,tick,now);
        assertThat(lane.snapshot().trade()).isNull();
        feeds.event("first",MarketSubscriptions.TRADE,tick,now);
        assertThat(lane.snapshot().trade().price()).isEqualTo(101);
        assertThat(feeds.lanes().get("005930").snapshot().trade()).isNull();
        feeds.connection("second");feeds.event("first",MarketSubscriptions.TRADE,tick,now);
        assertThat(lane.snapshot().trade()).isNull();
        assertThat(lane.snapshot().subscriptions()).isEmpty();
        feeds.connection("");
        assertThat(lane.snapshot().connection()).isEqualTo("DISCONNECTED");
    }

    @Test void incompatibleGrantsAndUnreviewedSymbolsAreRejected() {
        registry(); config.gateB=true;
        assertThatIllegalArgumentException().isThrownBy(this::registry);
        config.gateB=false;
        assertThatIllegalArgumentException().isThrownBy(()->new FinancialFeeds(config,new KisFeed(null,config),"700000"));
    }
}
