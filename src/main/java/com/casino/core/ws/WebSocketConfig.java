package com.casino.core.ws;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

/**
 * Configures STOMP over WebSocket messaging with session-authenticated handshake handling,
 * heartbeat scheduling, and user/topic destination prefixes.
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final SessionHandshakeInterceptor sessionHandshakeInterceptor;
    private final AccountPrincipalHandshakeHandler accountPrincipalHandshakeHandler;

    @Value("${casino.ws.allowed-origins:*}")
    private String[] allowedOrigins = new String[]{"*"};

    public WebSocketConfig(
            SessionHandshakeInterceptor sessionHandshakeInterceptor,
            AccountPrincipalHandshakeHandler accountPrincipalHandshakeHandler
    ) {
        this.sessionHandshakeInterceptor = sessionHandshakeInterceptor;
        this.accountPrincipalHandshakeHandler = accountPrincipalHandshakeHandler;
    }

    @Bean(name = "webSocketHeartbeatScheduler")
    public ThreadPoolTaskScheduler webSocketHeartbeatScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("ws-heartbeat-");
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic", "/queue")
                .setHeartbeatValue(new long[]{10000, 10000})
                .setTaskScheduler(webSocketHeartbeatScheduler());
        registry.setApplicationDestinationPrefixes("/app");
        registry.setUserDestinationPrefix("/user");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        String[] originPatterns = (allowedOrigins == null || allowedOrigins.length == 0)
                ? new String[]{"*"}
                : allowedOrigins;
        registry.addEndpoint("/ws/casino")
                .addInterceptors(sessionHandshakeInterceptor)
                .setHandshakeHandler(accountPrincipalHandshakeHandler)
                .setAllowedOriginPatterns(originPatterns);
    }
}
