package com.djzy.assistant.knowledge;

import jakarta.annotation.PreDestroy;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Keeps the ownership record fresh while the current process is doing external work. */
@Component
public class KnowledgeTaskHeartbeat {
    private static final Logger log=LoggerFactory.getLogger(KnowledgeTaskHeartbeat.class);
    private final KnowledgeTasks tasks;
    private final long seconds;
    private final ScheduledExecutorService executor=Executors.newScheduledThreadPool(2, runnable -> {
        Thread thread=new Thread(runnable,"knowledge-task-heartbeat");
        thread.setDaemon(true);
        return thread;
    });

    public KnowledgeTaskHeartbeat(KnowledgeTasks tasks,@Value("${knowledge-service.jobs.heartbeat-seconds:15}") long seconds) {
        if(seconds<1) throw new IllegalArgumentException("任务心跳间隔无效");
        this.tasks=tasks; this.seconds=seconds;
    }

    public interface Handle extends AutoCloseable { @Override void close(); }

    // 外部工作运行时用短事务续心跳。执行编号由更新条件校验，不会替其他领取批次续期。
    public Handle watch(KnowledgeTasks.Claimed task) {
        ScheduledFuture<?> future=executor.scheduleWithFixedDelay(() -> {
            try { tasks.heartbeat(task.id(),task.executionId()); }
            catch(RuntimeException e) { log.warn("任务心跳更新失败 taskId={} type={}",task.id(),e.getClass().getSimpleName()); }
        },seconds,seconds,TimeUnit.SECONDS);
        return () -> future.cancel(false);
    }

    @PreDestroy
    public void stop() { executor.shutdownNow(); }
}
