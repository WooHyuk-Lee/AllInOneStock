package com.lee.AllInOneStocks.global.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {
    private final ServiceSurface surface;
    public WebSocketConfig(ServiceSurface surface) { this.surface = surface; }

    @org.springframework.beans.factory.annotation.Value("${market.allowed-origins:http://localhost:5173,http://127.0.0.1:5173}")
    private String[] origins;
    @Override public void configureClientInboundChannel(org.springframework.messaging.simp.config.ChannelRegistration registration) {
        registration.interceptors(new org.springframework.messaging.support.ChannelInterceptor() {
            @Override public org.springframework.messaging.Message<?> preSend(org.springframework.messaging.Message<?> message, org.springframework.messaging.MessageChannel channel) {
                var h=org.springframework.messaging.support.MessageHeaderAccessor.getAccessor(message, org.springframework.messaging.simp.stomp.StompHeaderAccessor.class);
                if(h!=null && h.getCommand()!=null) {
                    String d=h.getDestination();
                    if (!surface.demo() && (h.getCommand() == org.springframework.messaging.simp.stomp.StompCommand.SEND ||
                            (h.getCommand() == org.springframework.messaging.simp.stomp.StompCommand.SUBSCRIBE &&
                                    !"/topic/kis/005930".equals(d) && !"/topic/kis/orderbook/005930".equals(d))))
                        throw new org.springframework.messaging.MessagingException("Unsupported service destination");
                    if(h.getCommand()==org.springframework.messaging.simp.stomp.StompCommand.SEND && (d==null || !d.matches("/app/(un)?subscribe/[0-9A-Z]{6}")))
                        throw new org.springframework.messaging.MessagingException("Public market channel only");
                    if(h.getCommand()==org.springframework.messaging.simp.stomp.StompCommand.SUBSCRIBE && (d==null || !d.matches("/topic/(stock|kis)/(orderbook/)?[0-9A-Z]{6}")))
                        throw new org.springframework.messaging.MessagingException("Public market channel only");
                }
                return message;
            }
        });
    }


    @Override
    public void configureMessageBroker(MessageBrokerRegistry config) {
        config.setPreservePublishOrder(true);
        // 1. 구독(Subscribe) 경로 설정: Redis에서 나가는 메시지 경로 prefix
        config.enableSimpleBroker("/topic");

        // 2. 발행(Publish) 경로 설정: 프론트에서 @MessageMapping으로 보내는 경로 prefix
        // [핵심] 이게 있어야 "/app/subscribe/{code}" 요청이 컨트롤러로 들어갑니다.
        config.setApplicationDestinationPrefixes("/app");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.setPreserveReceiveOrder(true);
        // 프론트엔드에서 접속할 엔드포인트
        // CORS 설정 필수 (React 포트 5173 허용)
        registry.addEndpoint("/ws-stomp")
                .setAllowedOrigins(origins) // 보안상 도메인 지정 권장 (localhost:5173 등)
                .withSockJS(); // SockJS 지원 (구형 브라우저 호환)
    }

    @Override public void configureWebSocketTransport(org.springframework.web.socket.config.annotation.WebSocketTransportRegistration registration) {
        registration.setSendTimeLimit(5000).setSendBufferSizeLimit(262144).setMessageSizeLimit(65536);
    }

    @Override public void configureClientOutboundChannel(org.springframework.messaging.simp.config.ChannelRegistration registration) {
        // KIS already has a bounded serial publisher. Avoid another asynchronous per-session
        // ordering queue growing behind a slow socket. Socket buffers/time remain bounded.
        registration.executor(new org.springframework.core.task.SyncTaskExecutor());
    }
}
