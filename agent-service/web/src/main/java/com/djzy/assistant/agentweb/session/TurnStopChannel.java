package com.djzy.assistant.agentweb.session;

import com.djzy.assistant.agentweb.session.bus.SessionEventBus;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.Disposable;

/**
 * 实时推送停止请求，让执行端在等待工具返回期间也能尽快取消。
 * 推送随 agent-service.live-bus 配置走 Redis 或进程内订阅。
 * 如果推送未到，执行端仍会在下一个流事件检查 {@link TurnStopSignalStore} 中的信号。
 */
public final class TurnStopChannel implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(TurnStopChannel.class);

    /** 信封字段。三个都是必填，缺一个就不知道该停谁的哪一轮。 */
    private static final String FIELD_USER = "userId";
    private static final String FIELD_SESSION = "sessionId";
    private static final String FIELD_TURN = "turnId";

    private final SessionEventBus bus;

    /**
     * 收到推送后要做什么。正常部署只有一个（{@code ChatService} 在构造时注册自己那一个）。
     *
     * <p>做成「可以有几个」而不是「只能有一个」：订阅这件事本身不排他——谁关心停止谁就订，
     * 多一个订阅者只是多收到同样一条消息，而收到之后做什么（要不要取消）各自会判断。
     * 好处是不给以后挖坑：万一进程里出现了第二个消费停止的地方，它不会莫名其妙收不到消息。
     */
    private final List<TurnStopHandler> handlers = new CopyOnWriteArrayList<>();

    /** 订阅句柄：只为停机时能干净地退订，业务上不需要它。 */
    private volatile Disposable subscription;

    public TurnStopChannel(SessionEventBus bus) {
        this.bus = bus;
    }

    /**
     * 注册「收到推送后做什么」。装配期调用（{@code ChatService} 构造时注册自己那一个）。
     *
     * <p>多个订阅者之间互不影响：都会收到每一条消息。订阅本身只在**第一次**注册时建立，
     * 后面的注册只是往名单里加一个人。
     */
    public synchronized void subscribe(TurnStopHandler handler) {
        if (handler == null) {
            return;
        }
        handlers.add(handler);
        if (subscription != null) {
            return;
        }
        subscription = bus.stopSignals()
                .subscribe(this::dispatch, error -> log.warn(
                        "停止推送订阅中断（跨实例停止会退回按键轮询）：{}", error.toString()));
    }

    /**
     * 推一条「请停掉这一轮」。
     *
     * <p>**失败不让停止接口失败**：推送只是「更快」的那条路，真正的兜底是带 TTL 的信号键，
     * 它已经在这之前写好了。所以这里只记一条 warn。
     */
    public void publish(String userId, String sessionId, String turnId) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put(FIELD_USER, userId);
        envelope.put(FIELD_SESSION, sessionId);
        envelope.put(FIELD_TURN, turnId);
        try {
            bus.publishStop(envelope);
        } catch (RuntimeException e) {
            log.warn("停止推送失败（将退回按键轮询，停得掉但慢一点）：sessionId={} turnId={}", sessionId, turnId, e);
        }
    }

    /** 停机时退订：连接本来由总线自己管，这里只是不给它留一个还要回调到已关停组件的订阅。 */
    @Override
    public void close() {
        Disposable current = subscription;
        if (current != null) {
            current.dispose();
        }
    }

    /**
     * 把收到的信封交给处理器。
     *
     * <p>**在这里吞掉所有异常**：这条消息是别的实例推来的，处理不了（字段缺了、本实例已经停机）
     * 也只是「这一条推送白推了」，信号键那条路仍然兜得住。让异常冒到订阅线程上没有任何好处。
     */
    private void dispatch(Map<String, Object> envelope) {
        try {
            Object userId = envelope.get(FIELD_USER);
            Object sessionId = envelope.get(FIELD_SESSION);
            Object turnId = envelope.get(FIELD_TURN);
            if (userId == null || sessionId == null || turnId == null) {
                log.warn("收到字段不全的停止推送，忽略：{}", envelope);
                return;
            }
            for (TurnStopHandler handler : handlers) {
                handler.onStop(String.valueOf(userId), String.valueOf(sessionId), String.valueOf(turnId));
            }
        } catch (RuntimeException e) {
            log.warn("处理停止推送失败（那一轮仍会靠信号键在下一个事件上停下来）：{}", e.toString());
        }
    }

    /** 收到停止推送后要做什么：参数依次是「哪个用户、哪个会话、哪一轮」。 */
    @FunctionalInterface
    public interface TurnStopHandler {

        void onStop(String userId, String sessionId, String turnId);
    }
}
