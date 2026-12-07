package com.casino.core.event;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

/**
 * Configures periodic outbox polling on a dedicated executor so it never registers
 * a competing {@code TaskScheduler} bean alongside {@code webSocketHeartbeatScheduler}.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(
        name = "casino.events.outbox.scheduler-enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class OutboxSchedulingConfig implements SchedulingConfigurer, DisposableBean {

    private final OutboxRelayService outboxRelayService;
    private final ScheduledExecutorService executorService;

    public OutboxSchedulingConfig(OutboxRelayService outboxRelayService) {
        this.outboxRelayService = outboxRelayService;
        this.executorService = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "outbox-relay-1");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar taskRegistrar) {
        taskRegistrar.setScheduler(executorService);
        taskRegistrar.addFixedDelayTask(outboxRelayService::relayPendingEvents, Duration.ofMillis(5000));
    }

    @Override
    public void destroy() {
        executorService.shutdownNow();
    }
}
