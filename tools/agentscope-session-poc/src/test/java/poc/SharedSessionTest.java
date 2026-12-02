package poc;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.agentscope.core.session.SessionInbox;
import io.agentscope.core.session.SessionLogException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class SharedSessionTest {
    @BeforeAll static void configured() {
        assumeTrue(System.getenv("AGENTSCOPE_POC_JDBC_URL") != null, "需显式提供独立的 PoC 数据库");
    }

    @Test void 两个独立进程同一确认命令只持久化一次_重开后可读取() throws Exception {
        String ns = UUID.randomUUID().toString();
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process a = new ProcessBuilder(java, "-cp", cp, ConcurrentWorker.class.getName(), ns).redirectErrorStream(true).start();
        Process b = new ProcessBuilder(java, "-cp", cp, ConcurrentWorker.class.getName(), ns).redirectErrorStream(true).start();
        String outA = new String(a.getInputStream().readAllBytes());
        String outB = new String(b.getInputStream().readAllBytes());
        assertEquals(0, a.waitFor(), outA);
        assertEquals(0, b.waitFor(), outB);
        var inbox = new SessionInbox(SharedStore.open(ns));
        assertEquals(1, inbox.snapshot().commands().size());
        assertThrows(IllegalArgumentException.class, () -> inbox.locked(tx -> tx.accept(
                new SessionInbox.Command("answer-test", "respond", "other-turn", List.of(), List.of("confirm-1")))));
    }

    @Test void 失去租约的旧执行者无法更新日志() throws Exception {
        String ns = UUID.randomUUID().toString();
        var first = SharedStore.open(ns);
        var second = SharedStore.open(ns);
        var old = first.acquire("old", Duration.ofMillis(100));
        Thread.sleep(180);
        var current = second.acquire("new", Duration.ofSeconds(10));
        assertThrows(SessionLogException.class, () -> first.renew(old, Duration.ofSeconds(10)));
        second.release(current);
    }
}
