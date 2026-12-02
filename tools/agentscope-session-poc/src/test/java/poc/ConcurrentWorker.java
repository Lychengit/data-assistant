package poc;

import io.agentscope.core.session.SessionInbox;
import java.util.List;

/** 在独立 JVM 中模拟同时提交同一条持久化确认命令。 */
public final class ConcurrentWorker {
    public static void main(String[] args) {
        var inbox = new SessionInbox(SharedStore.open(args[0]));
        var command = new SessionInbox.Command("answer-test", "respond", "turn-1", List.of(), List.of("confirm-1"));
        inbox.locked(tx -> tx.accept(command));
        System.out.println("ACCEPTED");
    }
}
