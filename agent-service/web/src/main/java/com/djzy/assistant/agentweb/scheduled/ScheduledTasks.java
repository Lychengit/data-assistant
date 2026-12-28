package com.djzy.assistant.agentweb.scheduled;

import com.djzy.assistant.agentweb.scheduled.ScheduledTaskMapper.Run;
import com.djzy.assistant.agentweb.scheduled.ScheduledTaskMapper.Task;
import com.djzy.assistant.agentweb.scheduled.ScheduledTaskMapper.RejectedConfirmation;
import com.djzy.assistant.agentweb.web.ApiException;
import com.djzy.assistant.common.api.CallerInfo;
import com.djzy.assistant.common.api.ScheduledTaskCapability;
import com.djzy.assistant.common.security.Hmac;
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
    private final long budgetMs;

    public ScheduledTasks(ScheduledTaskMapper mapper, TransactionTemplate transaction,
                          @Value("${agent-service.scheduled-tasks.run-budget:15m}") Duration budget) {
        if (budget.isNegative() || budget.isZero()) throw new IllegalArgumentException("定时任务执行时限必须大于零");
        this.mapper = mapper;
        this.transaction = transaction;
        this.budgetMs = budget.toMillis();
    }

    public record Claim(Run run, String proof) {
        public String credential() { return "scheduled." + run.id() + "." + run.attempt() + "." + proof; }
        @Override public String toString() { return "Claim[runId=" + run.id() + ", attempt=" + run.attempt() + "]"; }
    }

    public long budgetMs() { return budgetMs; }

    // 只在可信登录入口解析账号。来自网关的计划管理调用还必须属于当前聊天。
    long ownerId(String login, String session) {
        Long id = mapper.ownerId(login, session);
        if (id == null) throw ApiException.forbidden();
        return id;
    }

    List<Map<String, Object>> list(long ownerId) { return mapper.list(ownerId); }

    ScheduledTaskMapper.OperationReceipt receipt(long ownerId, String operationId) {
        return mapper.receipt(ownerId, operationId);
    }

    /** 计划变更和对应回执在同一个 PostgreSQL 事务提交。 */
    <T> T withReceipt(CallerInfo caller, java.util.function.LongFunction<T> operation,
                      java.util.function.Function<T, String> target) {
        return transaction.execute(status -> {
            long ownerId = ownerId(caller.userId(), caller.interactiveSessionId());
            T result = operation.apply(ownerId);
            if (ScheduledTaskCapability.isOperationId(caller.requestId())
                    && mapper.insertReceipt(ownerId, caller.requestId(), caller.endpointCode(), target.apply(result)) != 1)
                throw new IllegalStateException("计划操作回执登记失败");
            return result;
        });
    }

    ScheduledTaskEndpoints.History history(long ownerId, ScheduledTaskEndpoints.HistoryArgs args) {
        int limit = args.limit() == null ? 20 : args.limit();
        var before = args.beforeRunId() == null ? null : mapper.historyCursor(ownerId, args.beforeRunId(), args.planId());
        if (args.beforeRunId() != null && before == null) throw new InvalidPlan("请沿用上一页返回的 nextBeforeRunId");
        var entries = mapper.historyPage(ownerId, args.planId(), before, limit + 1);
        var page = entries.size() <= limit ? entries : List.copyOf(entries.subList(0, limit));
        return new ScheduledTaskEndpoints.History(page.stream().map(ScheduledTaskEndpoints.ExecutionSummary::from).toList(),
                entries.size() > limit ? page.getLast().runId() : null);
    }

    /** The two management commands share scheduling fields; null leaves an existing value intact. */
    interface PlanFields {
        String name();
        String instruction();
        String timezone();
        String catchUp();
        String cron();
        String at();
        Boolean paused();
    }

    /** Messages from this exception are safe, actionable input feedback for the current user. */
    static final class InvalidPlan extends IllegalArgumentException {
        InvalidPlan(String message) { super(message); }
    }

    Task create(long ownerId, String session, PlanFields arguments) {
        // 创建仅登记计划。到期执行记录由调度扫描在另一事务写入。
        return transaction.execute(status -> {
            requireWriteAccess(ownerId);
            Task task = configuration(UUID.randomUUID().toString(), ownerId, session, arguments, null);
            mapper.insertTask(task);
            return task;
        });
    }

    /** 与撤权事务按相同顺序锁定账号再复核授权，避免在暂停已有计划之后写入新计划。 */
    private void requireWriteAccess(long ownerId) {
        if (mapper.lockOwner(ownerId) == null || !mapper.allowed(ownerId)) throw ApiException.forbidden();
    }

    Task modify(long ownerId, String id, PlanFields arguments) {
        return transaction.execute(status -> {
            requireWriteAccess(ownerId);
            // 修改前锁定本人计划，避免调度推进下次时间时被旧配置覆盖。
            Task old = owned(id, ownerId);
            if (old.next() == null) throw new InvalidPlan("这次任务已经到期，请另建计划");
            Task changed = configuration(id, ownerId, old.session(), arguments, old);
            mapper.modifyTask(changed);
            return changed;
        });
    }

    Task preview(long ownerId, String id, PlanFields arguments) {
        return transaction.execute(status -> {
            Task old = owned(id, ownerId);
            if (old.next() == null) throw new InvalidPlan("这次任务已经到期，请另建计划");
            return configuration(id, ownerId, old.session(), arguments, old);
        });
    }

    void delete(long ownerId, String id) {
        transaction.executeWithoutResult(status -> {
            requireWriteAccess(ownerId);
            owned(id, ownerId);
            mapper.deleteTask(id, ownerId);
            // 取消还在排队的期次。已经提交的业务写操作留在执行记录里供核实。
            mapper.cancelQueued(id, ownerId);
        });
    }

    void acknowledgeOutcome(long ownerId, String id, String note) {
        transaction.executeWithoutResult(status -> {
            requireWriteAccess(ownerId);
            // 只允许对本人结果未知的执行登记人工核实结论。
            Run run = mapper.unresolved(id, ownerId);
            if (run == null) throw new InvalidPlan("找不到本人待核实的执行记录");
            if (run.once()) mapper.lockTask(run.taskId(), ownerId);
            if (mapper.resolve(run, "用户已核实：" + note) != 1) throw new InvalidPlan("此记录已经处理");
            if (run.once()) mapper.deleteTask(run.taskId(), ownerId);
        });
    }

    private Task owned(String id, long ownerId) {
        Task task = mapper.lockTask(id, ownerId);
        if (task == null) throw new InvalidPlan("找不到该任务");
        return task;
    }

    private Task configuration(String id, long ownerId, String session, PlanFields args, Task old) {
        String name = value(args.name(), old == null ? "" : old.name());
        String instruction = value(args.instruction(), old == null ? "" : old.instruction());
        if (name.isBlank()) throw new InvalidPlan("请填写任务名称 name");
        if (instruction.isBlank()) throw new InvalidPlan("请填写到期时要执行的指令 instruction");
        String timezone = value(args.timezone(), old == null ? "Asia/Shanghai" : old.timezone());
        String catchUp = value(args.catchUp(), old == null ? "latest" : old.catchUp());
        boolean paused = args.paused() == null ? old != null && old.paused() : args.paused();
        // 只改时区时，一次性计划保留原执行时刻，周期计划按新时区重新计算。
        boolean resuming = old != null && old.paused() && !paused;
        boolean reschedule = old == null || args.cron() != null || args.at() != null
                || ((resuming || args.timezone() != null) && old.cron() != null);
        String cron = args.at() != null ? "" : value(args.cron(), old == null || old.cron() == null ? "" : old.cron());
        String at = value(args.at(), "");
        if (args.cron() != null && args.at() != null) throw new InvalidPlan("一次性时间 at 和周期规则 cron 只需填写一项");
        CronExpression expression = null;
        if (!cron.isBlank()) {
            try { expression = CronExpression.parse(cron); }
            catch (IllegalArgumentException e) { throw new InvalidPlan("请填写有效的六字段 cron（秒 分 时 日 月 周）"); }
        }
        ZoneId zone;
        try { zone = ZoneId.of(timezone); }
        catch (DateTimeException e) { throw new InvalidPlan("请填写有效的 timezone 时区名称，例如 Asia/Shanghai"); }
        // 恢复以数据库当前时间为起点，不能把撤权期间错过的执行当作停机补跑。
        OffsetDateTime now = mapper.now();
        OffsetDateTime next = reschedule ? schedule(expression, at, zone, now) : old.next();
        if (resuming && !next.isAfter(now)) throw new InvalidPlan("一次性计划时间已过，请选择新的未来时间再恢复");
        return new Task(id, ownerId, session, name, instruction, zone.getId(),
                expression == null ? null : expression.toString(), catchUp, next, paused,
                old == null ? 1 : old.configRevision() + 1);
    }

    private static OffsetDateTime schedule(CronExpression cron, String at, ZoneId zone, OffsetDateTime now) {
        if (cron != null) return next(cron, zone, now.toInstant());
        if (at.isBlank()) throw new InvalidPlan("请指定一次性时间 at 或周期规则 cron");
        OffsetDateTime result;
        try {
            if (at.matches("\\d{1,2}:\\d{2}")) {
                String time = at.length() == 4 ? "0" + at : at;
                var local = now.atZoneSameInstant(zone).toLocalDate().atTime(LocalTime.parse(time)).atZone(zone);
                // 只提供时分且今天已过时，安排到指定时区的次日。
                if (!local.toInstant().isAfter(now.toInstant())) local = local.plusDays(1);
                result = local.toOffsetDateTime();
            } else {
                try { result = OffsetDateTime.parse(at); }
                catch (DateTimeException e) { result = LocalDateTime.parse(at).atZone(zone).toOffsetDateTime(); }
            }
        } catch (DateTimeException e) { throw new InvalidPlan("请将一次性时间 at 写为 HH:mm 或 ISO 日期时间"); }
        if (!result.isAfter(now)) throw new InvalidPlan("指定日期已经过去，请提供未来的时间");
        return result;
    }

    private static OffsetDateTime next(CronExpression cron, ZoneId zone, Instant base) {
        var result = cron.next(base.atZone(zone));
        if (result == null) throw new InvalidPlan("cron 没有下一次有效时间");
        return result.toOffsetDateTime();
    }

    /** The queued row is the dispatch intent. It is committed together with the schedule cursor. */
    public boolean enqueue() {
        return Boolean.TRUE.equals(transaction.execute(status -> {
            // 任务表锁负责分派同一期次。多节点扫描时，其余节点会跳过占用中的计划。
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
            // 插入期次和推进计划游标在同一事务，重启后不会把同一期再登记一遍。
            if (mapper.insertRun(id, task, scheduled) == 1 && scheduled.isAfter(task.next())) mapper.skipped(id, task.ownerId(), task.next());
            mapper.advance(task, following);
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
        // 持久层只存随机凭据摘要，原值仅由领取者用于本次调用。
        Run run = mapper.take(digest(proof), budgetMs);
        return run == null ? null : new Claim(run, proof);
    }

    public Claim confirm(Run pending, boolean approved) {
        String proof = proof();
        Run run = mapper.takeConfirmation(pending, digest(proof), approved);
        return run == null ? null : new Claim(run, proof);
    }

    public Run pending(String login, String session) { return mapper.pending(login, session); }
    public boolean scheduledConfirmation(String login, String session, String confirmId) {
        return mapper.scheduledConfirmation(login, session, confirmId);
    }
    public List<RejectedConfirmation> rejections(String login, String session) {
        return mapper.rejections(login, session);
    }
    public void released(RejectedConfirmation card) { mapper.released(card); }
    public String targetSession(Run run) {
        return java.util.Objects.requireNonNullElse(mapper.targetSession(run), run.session());
    }
    public boolean bind(Run run, String turn, String session) {
        if (mapper.bindTurn(run, turn, session) != 1) return false;
        if (!session.equals(run.session())) mapper.rebind(run.taskId(), run.ownerId(), run.session(), session);
        return true;
    }
    public boolean running(Run run) { return mapper.running(run) == 1; }
    public void observedCompletion(Run run) { mapper.observedCompletion(run); }
    public OffsetDateTime renew(Claim claim) { return mapper.renew(claim.run(), digest(claim.proof())); }
    public boolean authorized(Run run) { return mapper.authorized(run); }
    public boolean active(long ownerId) { return mapper.allowed(ownerId); }
    public List<Run> expired() { return mapper.expired(); }
    public void defer(Run run, String reason) {
        transaction.executeWithoutResult(status -> {
            if (mapper.lockTask(run.taskId(), run.ownerId()) == null)
                mapper.settle(run, "cancelled", "计划已删除", null, null);
            else mapper.defer(run, reason);
        });
    }
    public boolean retryExpired(Run run) { return mapper.retryExpired(run) == 1; }
    public List<Map<String, Object>> chat(String login, String session) { return mapper.chat(login, session); }
    public String revision(String login, String session) { return mapper.revision(login, session); }
    public void recordAnalysis(Run run, String session, String turn, String sources) {
        if (mapper.recordAnalysis(run, session, turn, sources) != 1) throw new SecurityException();
    }
    public void recordDelivery(Run run, String session, String turn, String delivery) {
        if (mapper.recordDelivery(run, session, turn, delivery) != 1) throw new SecurityException();
    }
    public String analysisSources(Run run) { return mapper.analysisSources(run); }
    public boolean executing(Run run, String session, String turn) { return mapper.executing(run, session, turn); }
    public boolean attach(Run run, String session, String turn) {
        return mapper.attach(run, session, turn) == 1;
    }


    public void settle(Run run, String state, String reason, String confirmId, String summary) {
        transaction.executeWithoutResult(status -> {
            // Every path that touches both tables takes the task row first.
            Task task = run.once() ? mapper.lockTask(run.taskId(), run.ownerId()) : null;
            String persisted = mapper.settle(run, state, reason, confirmId, summary);
            if (persisted != null && task != null && task.next() == null
                    && !List.of("awaiting_confirmation", "outcome_unknown").contains(persisted))
                mapper.deleteTask(run.taskId(), run.ownerId());
        });
    }

    private static String value(String supplied, String fallback) {
        return supplied == null ? fallback : supplied.strip();
    }

    private static String proof() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String digest(String value) { return Hmac.sha256Hex(value.getBytes(StandardCharsets.UTF_8)); }
}
