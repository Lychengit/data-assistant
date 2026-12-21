package com.djzy.assistant.spi.tool;

/** 一次运行独占，既不放入共享 Agent，也不保存到会话。只允许一个待修正的任务。 */
public final class AnalysisScope implements AutoCloseable {
    public static final String TOOL = "analyze_data";
    public static final String KEY = "platform.analysis.scope";
    public static final String FILE_PREFIX = "analysis:";
    private boolean closed;
    private Runnable release;
    private Thread worker;
    private String reference;
    private java.util.function.Consumer<String> stage;

    public synchronized void offer(String ref, java.util.function.Consumer<String> save) {
        if (!active()) throw new IllegalStateException();
        reference = ref;
        stage = save;
    }

    /** 只在本轮实际产生对应的写确认卡时，才把候选文件交给共享存储。 */
    public synchronized void pending(Object ref, String promptId) {
        if (closed || stage == null || !reference.equals(ref)) throw new IllegalStateException("分析文件已失效");
        stage.accept(promptId);
        stage = null;
    }

    public synchronized boolean enter(Runnable cleanup) {
        if (closed || worker != null) return false;
        stage = null;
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
        stage = null;
        if (worker != null) worker.interrupt();
        if (release != null) release.run();
        if (worker == null) release = null;
    }
}
