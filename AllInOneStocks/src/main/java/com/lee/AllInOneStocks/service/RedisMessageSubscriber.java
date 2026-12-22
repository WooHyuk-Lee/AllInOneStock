package com.lee.AllInOneStocks.service;

import com.lee.AllInOneStocks.domain.stock.dto.RealTimeStockDto;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class RedisMessageSubscriber implements MessageListener {

    private final ObjectMapper objectMapper;
    private final SimpMessagingTemplate messagingTemplate; // STOMP로 메시지 쏘는 도구

    @Override
    public void onMessage(Message message, byte[] pattern) {
        try {
            // 1. Redis에서 온 메시지(JSON String)를 DTO로 변환
            String body = new String(message.getBody());
            RealTimeStockDto stockDto = objectMapper.readValue(body, RealTimeStockDto.class);

            // 2. STOMP 토픽으로 전송
            // Redis Key: "STOCK:005930" -> STOMP Destination: "/sub/stock/005930"
            String stockCode = stockDto.getCode();
            String destination = "/sub/stock/" + stockCode;

            messagingTemplate.convertAndSend(destination, stockDto);

            log.debug("STOMP 전송 완료: {} -> {}", stockCode, destination);

        } catch (Exception e) {
            log.error("Redis 메시지 처리 실패", e);
        }
    }
}
