package com.djzy.assistant.agentweb.scheduled;

import com.djzy.assistant.agentweb.scheduled.ScheduledTasks.Claim;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Sinks;

@Component
@ConditionalOnProperty(name = "agent-service.scheduled-tasks.enabled", havingValue = "true")
public class ScheduledTurnWatchdog {
    private static final Logger log = LoggerFactory.getLogger(ScheduledTurnWatchdog.class);
    private final ScheduledTasks tasks;
    private final ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(2, work -> {
        Thread thread = new Thread(work, "scheduled-turn-watchdog");
        thread.setDaemon(true);
        return thread;
    });

    public ScheduledTurnWatchdog(ScheduledTasks tasks) {
        this.tasks = tasks;
        executor.setRemoveOnCancelPolicy(true);
    }

    public Watch watch(Claim claim) { return new Watch(claim); }

    @PreDestroy
    void stop() { executor.shutdownNow(); }

    public final class Watch implements AutoCloseable {
        private final Claim claim;
        private final Sinks.One<String> stop = Sinks.one();
        private final AtomicBoolean closed = new AtomicBoolean();
        private volatile Instant expires;
        private volatile String stopReason;
        private final ScheduledFuture<?> pulse;
        private final ScheduledFuture<?> deadline;

        private Watch(Claim claim) {
            this.claim = claim;
            expires = claim.run().expires().toInstant();
            // 续期和运行截止时间用独立定时器，模型是否正在等待工具不影响这两项检查。
            pulse = executor.scheduleWithFixedDelay(this::heartbeat, 10, 10, TimeUnit.SECONDS);
            long remaining = Math.max(0, Duration.between(Instant.now(), claim.run().deadline().toInstant()).toMillis());
            deadline = executor.schedule(() -> abort("达到任务运行上限"), remaining, TimeUnit.MILLISECONDS);
        }

        public reactor.core.publisher.Mono<String> stopSignal() { return stop.asMono(); }
        public String stopReason() { return stopReason; }

        private void heartbeat() {
            if (closed.get()) return;
            Instant now = Instant.now();
            // A delayed heartbeat must still validate against the authoritative database clock.
            if (!now.isBefore(expires)) {
                abort("无法确认后台凭据仍然有效");
                return;
            }
            try {
                if (now.plusSeconds(60).isBefore(expires)) {
                    // 跨节点撤权时立即停用旧凭据。无需等到五分钟续期窗口才结束本轮。
                    if (!tasks.authorized(claim.run())) abort("本次定时执行已失去授权");
                    return;
                }
                var renewed = tasks.renew(claim);
                if (renewed == null) abort("本次执行已失去续期资格");
                else expires = renewed.toInstant();
            } catch (RuntimeException e) {
                log.warn("定时任务凭据续期未确认 runId={} error={}", claim.run().id(), e.getClass().getSimpleName());
            }
        }

        private void abort(String reason) {
            if (closed.get()) return;
            stopReason = reason;
            stop.tryEmitValue(reason);
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                pulse.cancel(false);
                deadline.cancel(false);
            }
        }
    }
}
