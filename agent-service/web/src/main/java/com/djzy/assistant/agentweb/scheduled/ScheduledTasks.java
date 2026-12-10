package com.djzy.assistant.agentweb.scheduled;

import com.djzy.assistant.agentweb.scheduled.ScheduledTaskMapper.Run;
import com.djzy.assistant.agentweb.scheduled.ScheduledTaskMapper.Task;
import com.djzy.assistant.common.security.Hmac;
import com.djzy.assistant.common.identity.UserStatusPort;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@ConditionalOnProperty(name = "agent-service.scheduled-tasks.enabled", havingValue = "true")
public class ScheduledTasks {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final ScheduledTaskMapper mapper;
    private final TransactionTemplate transaction;
    private final UserStatusPort users;
    private final long budgetMs;

    public ScheduledTasks(ScheduledTaskMapper mapper, TransactionTemplate transaction, UserStatusPort users,
                          @Value("${agent-service.scheduled-tasks.run-budget:15m}") Duration budget) {
        if (budget.isNegative() || budget.isZero()) throw new IllegalArgumentException("定时任务执行时限必须大于零");
        this.mapper = mapper;
        this.transaction = transaction;
        this.users = users;
        this.budgetMs = budget.toMillis();
    }

    public record Claim(Run run, String proof) {
        public String credential() { return "scheduled." + run.id() + "." + run.attempt() + "." + proof; }
        @Override public String toString() { return "Claim[runId=" + run.id() + ", attempt=" + run.attempt() + "]"; }
    }

    public long budgetMs() { return budgetMs; }

    List<Map<String, Object>> list(String owner) { return mapper.list(owner); }

    Task create(String owner, String session, Map<String, Object> arguments) {
        Task task = configuration(UUID.randomUUID().toString(), owner, session, arguments, null);
        mapper.insertTask(task);
        return task;
    }

    Task modify(String owner, String id, Map<String, Object> arguments) {
        return transaction.execute(status -> {
            Task old = owned(id, owner);
            if (old.next() == null) throw new IllegalArgumentException("这次任务已经到期，请另建计划");
            Task changed = configuration(id, owner, old.session(), arguments, old);
            mapper.modifyTask(changed);
            return changed;
        });
    }

    void delete(String owner, String id) {
        transaction.executeWithoutResult(status -> {
            owned(id, owner);
            mapper.deleteTask(id, owner);
            mapper.cancelQueued(id);
        });
    }

    void acknowledgeOutcome(String owner, String id, String note) {
        if (note.isBlank() || note.length() > 500) throw new IllegalArgumentException("请写明本人核实后的结果，最多 500 字");
        UUID.fromString(id);
        transaction.executeWithoutResult(status -> {
            Run run = mapper.unresolved(id, owner);
            if (run == null) throw new IllegalArgumentException("找不到本人待核实的执行记录");
            if (run.once()) mapper.lockTask(run.taskId(), owner);
            if (mapper.resolve(run, "用户已核实：" + note) != 1) throw new IllegalArgumentException("此记录已经处理");
            if (run.once()) mapper.deleteTask(run.taskId(), owner);
        });
    }

    private Task owned(String id, String owner) {
        try { UUID.fromString(id); } catch (IllegalArgumentException e) { throw new IllegalArgumentException("找不到该任务"); }
        Task task = mapper.lockTask(id, owner);
        if (task == null) throw new IllegalArgumentException("找不到该任务");
        return task;
    }

    private Task configuration(String id, String owner, String session, Map<String, Object> args, Task old) {
        String name = value(args, "name", old == null ? "" : old.name());
        String instruction = value(args, "instruction", old == null ? "" : old.instruction());
        if (name.isBlank() || name.length() > 120 || instruction.isBlank() || instruction.length() > 8000)
            throw new IllegalArgumentException("请填写任务名称和执行内容，名称最多 120 字，执行内容最多 8000 字");
        String timezone = value(args, "timezone", old == null ? "Asia/Shanghai" : old.timezone());
        String catchUp = value(args, "catchUp", old == null ? "latest" : old.catchUp());
        if (!List.of("latest", "all").contains(catchUp)) throw new IllegalArgumentException("补跑规则必须为 latest 或 all");
        boolean paused = args.get("paused") instanceof Boolean flag ? flag : old != null && old.paused();
        boolean reschedule = old == null || args.containsKey("cron") || args.containsKey("at") || args.containsKey("timezone");
        String cron = args.containsKey("at") ? "" : value(args, "cron", old == null || old.cron() == null ? "" : old.cron());
        String at = value(args, "at", "");
        if (args.containsKey("cron") && args.containsKey("at")) throw new IllegalArgumentException("一次性时间和 Cron 只需填写一项");
        try {
            ZoneId zone = ZoneId.of(timezone);
            OffsetDateTime now = mapper.now();
            OffsetDateTime next = reschedule ? schedule(cron, at, zone, now) : old.next();
            return new Task(id, owner, session, name, instruction, zone.getId(),
                    cron.isBlank() ? null : CronExpression.parse(cron).toString(), catchUp, next, paused);
        } catch (DateTimeException e) {
            throw new IllegalArgumentException("时间或时区格式无效，请提供 HH:mm 或 ISO 日期时间");
        }
    }

    private static OffsetDateTime schedule(String cron, String at, ZoneId zone, OffsetDateTime now) {
        if (!cron.isBlank()) return next(CronExpression.parse(cron), zone, now.toInstant());
        if (at.isBlank()) throw new IllegalArgumentException("请指定一次性时间或 Cron");
        OffsetDateTime result;
        if (at.matches("\\d{1,2}:\\d{2}")) {
            String time = at.length() == 4 ? "0" + at : at;
            var local = now.atZoneSameInstant(zone).toLocalDate().atTime(LocalTime.parse(time)).atZone(zone);
            if (!local.toInstant().isAfter(now.toInstant())) local = local.plusDays(1);
            result = local.toOffsetDateTime();
        } else {
            try { result = OffsetDateTime.parse(at); }
            catch (DateTimeException e) { result = LocalDateTime.parse(at).atZone(zone).toOffsetDateTime(); }
        }
        if (!result.isAfter(now)) throw new IllegalArgumentException("指定日期已经过去");
        return result;
    }

    private static OffsetDateTime next(CronExpression cron, ZoneId zone, Instant base) {
        var result = cron.next(base.atZone(zone));
        if (result == null) throw new IllegalArgumentException("Cron 没有下一次有效时间");
        return result.toOffsetDateTime();
    }

    /** The queued row is the dispatch intent. It is committed together with the schedule cursor. */
    public boolean enqueue() {
        return Boolean.TRUE.equals(transaction.execute(status -> {
            Task task = mapper.due();
            if (task == null) return false;
            OffsetDateTime scheduled = task.next();
            OffsetDateTime following = null;
            if (task.cron() != null) {
                CronExpression cron = CronExpression.parse(task.cron());
                ZoneId zone = ZoneId.of(task.timezone());
                OffsetDateTime now = mapper.now();
                following = next(cron, zone, scheduled.toInstant());
                if ("latest".equals(task.catchUp()) && !following.isAfter(now)) {
                    scheduled = latest(cron, zone, scheduled, now);
                    following = next(cron, zone, scheduled.toInstant());
                }
            }
            String id = UUID.randomUUID().toString();
            if (mapper.insertRun(id, task, scheduled) == 1 && scheduled.isAfter(task.next())) mapper.skipped(id, task.next());
            mapper.advance(task.id(), following);
            return true;
        }));
    }

    private static OffsetDateTime latest(CronExpression cron, ZoneId zone, OffsetDateTime first, OffsetDateTime now) {
        long low = first.toEpochSecond() - 1;
        long high = now.toEpochSecond();
        while (high - low > 1) {
            long middle = low + (high - low) / 2;
            if (next(cron, zone, Instant.ofEpochSecond(middle)).isAfter(now)) high = middle;
            else low = middle;
        }
        return next(cron, zone, Instant.ofEpochSecond(low));
    }

    public Claim claim() {
        String proof = proof();
        Run run = mapper.take(digest(proof), budgetMs);
        return run == null ? null : new Claim(run, proof);
    }

    public Claim confirm(String owner, String session, String confirmId, boolean approved) {
        String proof = proof();
        Run run = mapper.takeConfirmation(owner, session, confirmId, digest(proof), approved);
        return run == null ? null : new Claim(run, proof);
    }

    public Run pending(String owner, String session) { return mapper.pending(owner, session); }
    public String targetSession(Run run) {
        return java.util.Objects.requireNonNullElse(mapper.targetSession(run), run.session());
    }
    public boolean bind(Run run, String turn, String session) {
        if (mapper.bindTurn(run, turn, session) != 1) return false;
        if (!session.equals(run.session())) mapper.rebind(run.taskId(), run.owner(), run.session(), session);
        return true;
    }
    public boolean running(Run run) { return mapper.running(run) == 1; }
    public void observedCompletion(Run run) { mapper.observedCompletion(run); }
    public OffsetDateTime renew(Claim claim) { return mapper.renew(claim.run(), digest(claim.proof())); }
    public boolean authorized(Run run) { return mapper.authorized(run); }
    public boolean active(String owner) { return users.isActive(owner); }
    public List<Run> expired() { return mapper.expired(); }
    public void defer(Run run, String reason) {
        transaction.executeWithoutResult(status -> {
            if (mapper.lockTask(run.taskId(), run.owner()) == null)
                mapper.settle(run, "cancelled", "计划已删除", null, null);
            else mapper.defer(run, reason);
        });
    }
    public boolean retryExpired(Run run) { return mapper.retryExpired(run) == 1; }
    public List<Map<String, Object>> chat(String owner, String session) { return mapper.chat(owner, session); }
    public String revision(String owner, String session) { return mapper.revision(owner, session); }
    public boolean attach(Run run, String id, String name) { return mapper.attach(run, id, name) == 1; }
    public String artifactName(String owner, String id) { return mapper.artifactName(id, owner); }

    public void settle(Run run, String state, String reason, String confirmId, String summary) {
        transaction.executeWithoutResult(status -> {
            // Every path that touches both tables takes the task row first.
            Task task = run.once() ? mapper.lockTask(run.taskId(), run.owner()) : null;
            String persisted = mapper.settle(run, state, reason, confirmId, summary);
            if (persisted != null && task != null && !List.of("awaiting_confirmation", "outcome_unknown").contains(persisted))
                mapper.deleteTask(run.taskId(), run.owner());
        });
    }

    private static String value(Map<String, Object> args, String key, String fallback) {
        return args.get(key) instanceof String value ? value.strip() : fallback;
    }

    private static String proof() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String digest(String value) { return Hmac.sha256Hex(value.getBytes(StandardCharsets.UTF_8)); }
}
