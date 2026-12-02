package com.djzy.assistant.gateway.core;

import java.util.List;
import java.util.Map;

/** 接口服务代码生成的契约；内部路由不得直接返回给模型。 */
public record InterfaceMetadata(String code, String name, String summary, List<String> whenToUse,
        List<String> whenNotToUse, String service, String httpMethod, String httpPath,
        boolean write, Map<String, Object> paramSchema, Map<String, Object> resultSchema, String metadataVersion) {
    public InterfaceMetadata(String code, String name, String summary, List<String> whenToUse,
            List<String> whenNotToUse, String service, String httpMethod, String httpPath,
            boolean write, Map<String, Object> paramSchema, String metadataVersion) {
        this(code, name, summary, whenToUse, whenNotToUse, service, httpMethod, httpPath,
                write, paramSchema, null, metadataVersion);
    }
}
