package com.djzy.assistant.gateway.core;

import com.djzy.assistant.common.api.ConfirmationPolicy;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/** 接口服务代码生成的契约；内部路由不得直接返回给模型。 */
public record InterfaceMetadata(String code, String name, String summary, List<String> whenToUse,
        List<String> whenNotToUse, String service, String httpMethod, String httpPath,
        boolean write, Map<String, Object> paramSchema, Map<String, Object> resultSchema, String metadataVersion,
        @JsonDeserialize(using = ConfirmationValue.class) ConfirmationPolicy confirmation, List<String> optionFields, boolean analysisSource) {
    public InterfaceMetadata {
        if (analysisSource && (write || confirmation == null || confirmation.requiresConfirmation(false)))
            throw new IllegalArgumentException("分析数据源必须为无需确认的只读接口");
        optionFields = optionFields == null ? List.of() : List.copyOf(optionFields);
    }

    public InterfaceMetadata(String code, String name, String summary, List<String> whenToUse,
            List<String> whenNotToUse, String service, String httpMethod, String httpPath,
            boolean write, Map<String, Object> paramSchema, Map<String, Object> resultSchema, String metadataVersion) {
        this(code, name, summary, whenToUse, whenNotToUse, service, httpMethod, httpPath,
                write, paramSchema, resultSchema, metadataVersion, ConfirmationPolicy.DEFAULT,
                com.djzy.assistant.common.api.EndpointCatalogProtocol.optionFields(paramSchema), false);
    }

    public InterfaceMetadata(String code, String name, String summary, List<String> whenToUse,
            List<String> whenNotToUse, String service, String httpMethod, String httpPath,
            boolean write, Map<String, Object> paramSchema, String metadataVersion) {
        this(code, name, summary, whenToUse, whenNotToUse, service, httpMethod, httpPath,
                write, paramSchema, null, metadataVersion);
    }

    /** 旧目录缺少字段时沿用默认策略，显式值必须是枚举名。 */
    public static final class ConfirmationValue extends JsonDeserializer<ConfirmationPolicy> {
        @Override public ConfirmationPolicy deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            return ConfirmationPolicy.valueOf(parser.getText());
        }

        @Override public ConfirmationPolicy getNullValue(DeserializationContext context) throws JsonMappingException {
            return context.reportInputMismatch(ConfirmationPolicy.class, "confirmation 必须为枚举名");
        }

        @Override public Object getAbsentValue(DeserializationContext context) {
            return ConfirmationPolicy.DEFAULT;
        }
    }
}
