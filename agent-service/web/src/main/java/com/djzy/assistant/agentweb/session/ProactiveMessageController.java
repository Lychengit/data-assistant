package com.djzy.assistant.agentweb.session;

import com.djzy.assistant.agentweb.web.ApiException;
import com.djzy.assistant.common.web.RequestAttributes;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 服务间入口；消息来源只能取自验签结果，不接受请求体指定。 */
@RestController
@RequestMapping(ProactiveMessageController.PATH)
public class ProactiveMessageController {
    public static final String PATH = "/internal/agent/proactive-messages";
    private final ProactiveMessages messages;

    public ProactiveMessageController(ProactiveMessages messages) { this.messages = messages; }

    public record SendRequest(String requestId, String userId, String sessionId, String content) {}

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ProactiveMessages.Receipt send(HttpServletRequest request, @RequestBody SendRequest body) {
        String caller = caller(request);
        try {
            if (body.sessionId() == null) return messages.sendToUser(caller, body.requestId(), body.userId(), body.content());
            return messages.sendToSession(caller, body.requestId(), body.userId(), body.sessionId(), body.content());
        } catch (ProactiveMessages.RequestConflictException e) {
            throw ApiException.conflict(e.getMessage());
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest(e.getMessage());
        }
    }

    @GetMapping("/status")
    public ProactiveMessages.Receipt status(HttpServletRequest request, @RequestParam String requestId) {
        String caller = caller(request);
        if (requestId.isBlank() || requestId.length() > 128) throw ApiException.badRequest("请求编号不能为空且最多 128 字");
        var receipt = messages.status(caller, requestId);
        if (receipt == null) throw ApiException.notFound();
        return receipt;
    }

    private static String caller(HttpServletRequest request) {
        Object value = request.getAttribute(RequestAttributes.CALLER_KEY_ID);
        if (!(value instanceof String keyId) || keyId.isBlank()) throw ApiException.unauthorized();
        return keyId;
    }
}
