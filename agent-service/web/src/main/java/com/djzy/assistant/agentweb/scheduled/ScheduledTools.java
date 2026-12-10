package com.djzy.assistant.agentweb.scheduled;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.djzy.assistant.agentweb.scheduled.ScheduledTasks.Claim;
import com.djzy.assistant.agentweb.web.ApiException;
import com.djzy.assistant.common.storage.ObjectStorage;
import com.djzy.assistant.spi.AgentErrorCode;
import com.djzy.assistant.spi.tool.ToolCatalog;
import com.djzy.assistant.spi.tool.ToolCategory;
import com.djzy.assistant.spi.tool.ToolInvocationResult;
import com.djzy.assistant.spi.tool.ToolInvoker;
import com.djzy.assistant.spi.tool.ToolSpec;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Component
@ConditionalOnProperty(name = "agent-service.scheduled-tasks.enabled", havingValue = "true")
public class ScheduledTools {
    private static final String MANAGE = "manage_scheduled_tasks";
    private static final String REPORT = "save_scheduled_report";
    private static final Map<String, Object> STRING = Map.of("type", "string");
    private static final ToolSpec MANAGE_SPEC = ToolSpec.read(MANAGE,
            "仅在当前用户明确要求安排未来任务或查看、修改、暂停、恢复、删除本人定时任务时使用。"
            + "先用 list 确认修改或删除的任务编号。create 需要名称、独立执行指令和 at 或 cron。"
            + "at 用 HH:mm（程序选最近未来时刻）或 ISO 日期时间；cron 用 Spring 六字段（秒 分 时 日 月 周）。"
            + "默认上海时区。instruction 仅写到期要执行的事，并解析‘刚才那个’一类引用；相对日期以计划时间为基准。"
            + "暂停或恢复用 update 的 paused；update 只提交要改的字段。成功后直接告知已安排的时间和时区，无需再询问确认。"
            + "只有用户明确表示本人已在业务侧核实待核实执行并要求结案时，才用 resolve。传 lastRunId 作为 id，note 写本人核实的结论。禁止自行补写或重放业务操作。",
            schema(Map.of("action", Map.of("type", "string", "enum", List.of("list", "create", "update", "delete", "resolve")),
                    "id", STRING, "name", STRING, "instruction", STRING, "at", STRING, "cron", STRING,
                    "timezone", STRING, "paused", Map.of("type", "boolean"),
                    "catchUp", Map.of("type", "string", "enum", List.of("latest", "all")), "note", STRING), List.of("action")), ToolCategory.PLATFORM);
    private static final ToolSpec REPORT_SPEC = ToolSpec.read(REPORT,
            "用户要求文件时，将本次经实际证据核实的日报、周报或其他文本报告保存为聊天附件。"
            + "支持 .html、.md、.txt、.csv、.json。聊天会自动附上文件卡片，无需编造下载链接。",
            schema(Map.of("filename", STRING, "content", STRING), List.of("filename", "content")), ToolCategory.PLATFORM);

    private final ScheduledTasks tasks;
    private final ObjectStorage storage;
    private final ObjectMapper mapper;

    public ScheduledTools(ScheduledTasks tasks, ObjectStorage storage, ObjectMapper mapper) {
        this.tasks = tasks;
        this.storage = storage;
        this.mapper = mapper;
    }

    public ToolCatalog catalog(ToolCatalog upstream, Claim claim) {
        var tools = new ArrayList<>(upstream.all());
        tools.add(claim == null ? MANAGE_SPEC : REPORT_SPEC);
        return ToolCatalog.of(tools, upstream.unavailableEndpoints());
    }

    public ToolInvoker invoker(ToolInvoker upstream, String owner, String session, Claim claim) {
        return request -> {
            String tool = request.toolName();
            if (!MANAGE.equals(tool) && !REPORT.equals(tool)) return upstream.invoke(request);
            return Mono.fromCallable(() -> {
                if (!owner.equals(request.userId()) || !session.equals(request.sessionId()) || !tasks.active(owner))
                    return ToolInvocationResult.denied("当前会话无权执行此操作", "SCHEDULED_OWNER_MISMATCH");
                try {
                    if (claim == null && MANAGE.equals(tool)) return manage(owner, session, request.arguments());
                    if (claim != null && REPORT.equals(tool)) return report(claim, request.arguments());
                    return ToolInvocationResult.denied("当前轮次无权执行此操作", "SCHEDULED_TOOL_NOT_AVAILABLE");
                } catch (IllegalArgumentException e) {
                    return ToolInvocationResult.denied(e.getMessage(), "SCHEDULED_INVALID_INPUT");
                } catch (RuntimeException e) {
                    return ToolInvocationResult.error(AgentErrorCode.TOOL_FAILED, "定时任务或文件存储暂不可用");
                }
            }).subscribeOn(Schedulers.boundedElastic());
        };
    }

    private ToolInvocationResult manage(String owner, String session, Map<String, Object> args)
            throws com.fasterxml.jackson.core.JsonProcessingException {
        String id = string(args, "id");
        return switch (string(args, "action")) {
            case "list" -> result(Map.of("tasks", tasks.list(owner)));
            case "create" -> taskResult("已创建", tasks.create(owner, session, args));
            case "update" -> taskResult("已更新", tasks.modify(owner, id, args));
            case "delete" -> {
                tasks.delete(owner, id);
                yield ToolInvocationResult.ok("已删除计划，已有聊天结果保留", Map.of("id", id));
            }
            case "resolve" -> {
                tasks.acknowledgeOutcome(owner, id, string(args, "note"));
                yield ToolInvocationResult.ok("已记录本人核实结论并关闭本次执行", Map.of("id", id));
            }
            default -> throw new IllegalArgumentException("不支持的定时任务操作");
        };
    }

    private ToolInvocationResult taskResult(String message, ScheduledTaskMapper.Task task)
            throws com.fasterxml.jackson.core.JsonProcessingException {
        return result(Map.of("message", message, "id", task.id(), "name", task.name(), "timezone", task.timezone(),
                "nextRunAt", task.next().atZoneSameInstant(java.time.ZoneId.of(task.timezone())).toString(),
                "paused", task.paused(), "catchUp", task.catchUp(), "instruction", task.instruction()));
    }

    private ToolInvocationResult result(Map<String, Object> data) throws com.fasterxml.jackson.core.JsonProcessingException {
        return ToolInvocationResult.ok(mapper.writeValueAsString(data), data);
    }

    private ToolInvocationResult report(Claim claim, Map<String, Object> arguments) {
        String filename = string(arguments, "filename");
        if (filename.length() > 150 || !filename.matches("[\\p{L}\\p{N}][\\p{L}\\p{N} ._-]*\\.(html|md|txt|csv|json)"))
            throw new IllegalArgumentException("请使用有效的 HTML、Markdown、文本、CSV 或 JSON 文件名");
        byte[] content = string(arguments, "content").getBytes(StandardCharsets.UTF_8);
        if (content.length == 0 || content.length > 1024 * 1024)
            throw new IllegalArgumentException("报告正文应为 1 MiB 以内的文本");
        var run = claim.run();
        if (!tasks.authorized(run)) return ToolInvocationResult.denied("本次执行已失效", "SCHEDULED_RUN_EXPIRED");
        String artifact = UUID.randomUUID().toString();
        String key = "scheduled-reports/" + artifact;
        if (!storage.putIfAbsent(key, content)) throw new IllegalStateException("报告编号冲突");
        // If the database throws with an unknown commit result, keep the object so its reference remains valid.
        if (!tasks.attach(run, artifact, filename)) {
            storage.delete(key);
            return ToolInvocationResult.denied("本次执行已失效", "SCHEDULED_RUN_EXPIRED");
        }
        return ToolInvocationResult.ok("报告已保存，聊天将提供下载", Map.of("filename", filename));
    }

    public Download download(String owner, String id) {
        try { UUID.fromString(id); } catch (IllegalArgumentException e) { throw ApiException.notFound(); }
        String filename = tasks.artifactName(owner, id);
        if (filename == null) throw ApiException.notFound();
        try {
            return new Download(filename, storage.get("scheduled-reports/" + id).orElseThrow(ApiException::notFound));
        } catch (ObjectStorage.UnavailableException e) { throw ApiException.unavailable(); }
    }

    public record Download(String filename, byte[] bytes) {}

    private static Map<String, Object> schema(Map<String, Object> properties, List<String> required) {
        return Map.of("type", "object", "properties", properties, "required", required, "additionalProperties", false);
    }

    private static String string(Map<String, Object> args, String key) {
        return args.get(key) instanceof String value ? value.strip() : "";
    }
}
