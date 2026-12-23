package com.djzy.assistant.spi.tool;

import java.time.Duration;

/** 一次运行独占，既不放入共享 Agent，也不保存到会话。只允许一个可修正和继续分析的任务。 */
public final class AnalysisScope implements AutoCloseable {
    public static final String TOOL = "analyze_data";
    public static final String KEY = "platform.analysis.scope";
    public static final Duration CALL_LIMIT = Duration.ofMinutes(10);
    public static final Duration TASK_LIMIT = Duration.ofMinutes(15);
    // 外层工具等待给容器停止、回收和错误返回预留一分钟。
    public static final Duration TOOL_WAIT = CALL_LIMIT.plusMinutes(1);

    private boolean closed;
    private Runnable release;
    private Thread worker;

    public synchronized boolean enter(Runnable cleanup) {
        if (closed || worker != null) return false;
        worker = Thread.currentThread();
        release = cleanup;
        return true;
    }

    public synchronized void leave() {
        if (closed && release != null) {
            release.run();
            release = null;
        }
        worker = null;
    }

    public synchronized boolean active() { return !closed && worker == Thread.currentThread(); }

    @Override
    public synchronized void close() {
        closed = true;
        if (worker != null) {
            worker.interrupt(); // 工作线程确认容器退出后在 leave 中释放文件。
        } else if (release != null) {
            release.run();
            release = null;
        }
    }
}
