package com.djzy.assistant.agentweb.gateway;

import com.djzy.assistant.agentweb.web.ApiException;
import com.djzy.assistant.common.skill.SkillScriptArchive;
import com.djzy.assistant.common.storage.ObjectStorage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;

/** 供执行层按当前登录态读取附件；内容和对象定位信息不返回模型。 */
public final class SkillAttachmentReader {
    static final String PATH = "/v1/permission/skill-definitions/attachment/resolve";
    private static final int MAX_BYTES = 5 * 1024 * 1024;
    private final GatewayClient gateway;
    private final ObjectStorage storage;
    private final ObjectMapper mapper = new ObjectMapper();

    public record Attachment(long revision, String filename, byte[] bytes) {}
    public static final class RevisionChanged extends RuntimeException {}

    public SkillAttachmentReader(GatewayClient gateway, ObjectStorage storage) {
        this.gateway = gateway;
        this.storage = storage;
    }

    // 使用调用者凭据向网关换取受授权的附件定位，再到统一对象存储读取内容。
    public Attachment read(String token, String code) {
        return read(token, code, null);
    }

    public Attachment read(String token, String code, Long expectedRevision) {
        if (token == null || token.isBlank() || code == null || !code.matches("skill_[a-f0-9]{32}"))
            throw ApiException.notFound();
        try {
            String request = mapper.writeValueAsString(java.util.Map.of("skillCode", code));
            GatewayClient.Response response = gateway.postJson(PATH, request, token);
            if (response.status() == 401) throw ApiException.unauthorized();
            if (response.status() == 403 || response.status() == 404) throw ApiException.notFound();
            if (!response.ok()) throw ApiException.unavailable();
            JsonNode body = mapper.readTree(response.body());
            if (body == null || !code.equals(body.path("skillCode").asText())
                    || !body.path("revision").canConvertToLong() || body.path("revision").asLong() < 1
                    || !body.path("name").isTextual() || !body.path("objectKey").isTextual())
                throw ApiException.unavailable();
            long revision = body.path("revision").asLong();
            if (expectedRevision != null && revision != expectedRevision) throw new RevisionChanged();
            String name = body.path("name").asText();
            String key = body.path("objectKey").asText();
            if (name.isBlank() || name.length() > 255 || name.contains("/") || name.contains("\\")
                    || !SkillScriptArchive.supportsAttachment(name)
                    || !key.matches("skill-attachments/" + code + "/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
                throw ApiException.unavailable();
            try (InputStream stream = storage.openStream(key).orElseThrow(ApiException::unavailable)) {
                byte[] bytes = stream.readNBytes(MAX_BYTES + 1);
                if (bytes.length == 0 || bytes.length > MAX_BYTES) throw ApiException.unavailable();
                return new Attachment(revision, name, bytes);
            }
        } catch (GatewayClient.GatewayUnavailableException | ObjectStorage.UnavailableException | IOException e) {
            throw ApiException.unavailable();
        }
    }
}
