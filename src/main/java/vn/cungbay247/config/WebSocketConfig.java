package vn.cungbay247.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

/**
 * Enable STOMP WebSocket để {@code SimpMessagingTemplate} khả dụng cho DI.
 *
 * Dùng bởi:
 *   - {@code MailSyncService} (vmb) — push "mail mới" cho FE realtime
 *   - (có thể các service khác sau này)
 *
 * Endpoints:
 *   - WebSocket client connect tới ws://host:9010/ws (có SockJS fallback)
 *   - Broker đích "/topic/*" và "/queue/*"
 *   - Client gửi message tới "/app/*"
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    @Override
    public void configureMessageBroker(MessageBrokerRegistry config) {
        config.enableSimpleBroker("/topic", "/queue");
        config.setApplicationDestinationPrefixes("/app");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        // Endpoint với SockJS fallback cho browser cũ
        registry.addEndpoint("/ws")
                .setAllowedOriginPatterns("*")
                .withSockJS();
        // Endpoint plain WebSocket (không SockJS)
        registry.addEndpoint("/ws")
                .setAllowedOriginPatterns("*");
    }
}