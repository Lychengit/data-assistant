package com.djzy.assistant.agentstate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.djzy.assistant.spi.Snapshot;
import io.agentscope.core.state.InMemoryAgentStateStore;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;

class PlatformTurnStoreConfirmationTest {
    @Test
    void 多个实例领取同一确认时只有一个成功() throws Exception {
        var shared = new InMemoryAgentStateStore();
        var first = new PlatformTurnStore(shared);
        var second = new PlatformTurnStore(shared);
        first.save("u", "s", new Snapshot("runtime", "1", "s", 1L,
                Map.of("confirmPrompt", Map.of("id", "c"))));
        assertFalse(first.claimConfirmation("u", "s", "wrong"));
        assertFalse(first.claimConfirmation("other", "s", "c"));
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var a = executor.submit(() -> { start.await(); return first.claimConfirmation("u", "s", "c"); });
            var b = executor.submit(() -> { start.await(); return second.claimConfirmation("u", "s", "c"); });
            start.countDown();
            assertEquals(1, (a.get() ? 1 : 0) + (b.get() ? 1 : 0));
        }
        assertFalse(first.claimConfirmation("u", "s", "c"));
    }
}
