package com.lee.AllInOneStocks.global.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import com.lee.AllInOneStocks.service.RedisMessageSubscriber;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.listener.adapter.MessageListenerAdapter;

@Configuration
public class RedisConfig {

    @Bean
    public RedisTemplate<String, Object> redisTemplate(RedisConnectionFactory connectionFactory) {
        RedisTemplate<String, Object> template = new RedisTemplate<>();
        template.setConnectionFactory(connectionFactory);

        // Key는 문자열로 저장 (예: "STOCK:005930")
        template.setKeySerializer(new StringRedisSerializer());

        // Value는 JSON 형태로 저장 (객체를 그대로 저장 가능하게 함)
        template.setValueSerializer(new GenericJackson2JsonRedisSerializer());

        return template;
    }

    // 리스너 컨테이너 설정 (Redis 메시지를 비동기로 수신)
    @Bean
    public RedisMessageListenerContainer redisMessageListenerContainer(
            RedisConnectionFactory connectionFactory,
            RedisMessageSubscriber subscriber // 주입
    ) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);

        // "STOCK:*" 패턴의 채널을 구독하도록 설정
        // 즉, STOCK:005930, STOCK:000660 등 모든 종목 메시지를 다 듣는다.
        // MarketDataService is the single STOMP publisher; no legacy STOCK:* subscription.

        return container;
    }
}
