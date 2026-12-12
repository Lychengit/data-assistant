package com.djzy.assistant.agentweb.scheduled;

import com.djzy.assistant.agentweb.scheduled.ScheduledTasks.Claim;
import com.djzy.assistant.agentweb.web.ApiException;
import com.djzy.assistant.common.storage.ObjectStorage;
import com.djzy.assistant.spi.AgentErrorCode;
import com.djzy.assistant.spi.tool.ToolCatalog;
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
public class ScheduledReports {
    private static final String REPORT = "save_scheduled_report";
    private static final Map<String, Object> STRING = Map.of("type", "string");
    private static final ToolSpec REPORT_SPEC = ToolSpec.platformWriteWithoutConfirmation(REPORT,
            "用户要求文件时，将本次经实际证据核实的日报、周报或其他文本报告保存为聊天附件。"
            + "只为本期保存一个附件，无需二次确认。文件名最多 150 字符，支持 .html、.md、.txt、.csv、.json。"
            + "正文为不超过 1 MiB 的 UTF-8 文本。聊天会自动附上文件卡片。",
            schema(Map.of("filename", Map.of("type", "string", "maxLength", 150), "content", STRING),
                    List.of("filename", "content")));

    private final ScheduledTasks tasks;
    private final ObjectStorage storage;

    public ScheduledReports(ScheduledTasks tasks, ObjectStorage storage) {
        this.tasks = tasks;
        this.storage = storage;
    }

    public ToolCatalog catalog(ToolCatalog upstream) {
        var tools = new ArrayList<>(upstream.all());
        tools.add(REPORT_SPEC);
        return ToolCatalog.of(tools, upstream.unavailableEndpoints());
    }

    public ToolInvoker invoker(ToolInvoker upstream, String owner, String session, Claim claim) {
        return request -> {
            String tool = request.toolName();
            if (!REPORT.equals(tool)) return upstream.invoke(request);
            return Mono.fromCallable(() -> {
                if (!owner.equals(request.userId()) || !session.equals(request.sessionId()) || !tasks.active(owner))
                    return ToolInvocationResult.denied("当前会话无权执行此操作", "SCHEDULED_OWNER_MISMATCH");
                try {
                    return report(claim, request.arguments());
                } catch (IllegalArgumentException e) {
                    return ToolInvocationResult.denied(e.getMessage(), "SCHEDULED_INVALID_INPUT");
                } catch (RuntimeException e) {
                    return ToolInvocationResult.error(AgentErrorCode.TOOL_FAILED, "定时任务或文件存储暂不可用");
                }
            }).subscribeOn(Schedulers.boundedElastic());
        };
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
        if (tasks.hasCurrentReport(run)) return ToolInvocationResult.denied("本次执行已经保存附件", "SCHEDULED_REPORT_EXISTS");
        String artifact = UUID.randomUUID().toString();
        String key = "scheduled-reports/" + artifact;
        if (!storage.putIfAbsent(key, content)) throw new IllegalStateException("报告编号冲突");
        // If the database throws with an unknown commit result, keep the object so its reference remains valid.
        if (!tasks.attach(run, artifact, filename)) {
            storage.delete(key);
            if (tasks.hasCurrentReport(run)) return ToolInvocationResult.denied("本次执行已经保存附件", "SCHEDULED_REPORT_EXISTS");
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
