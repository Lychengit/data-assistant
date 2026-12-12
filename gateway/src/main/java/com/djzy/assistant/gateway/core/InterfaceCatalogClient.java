package com.djzy.assistant.gateway.core;

import com.djzy.assistant.common.api.ApiDescriptor;
import com.djzy.assistant.common.api.EndpointCatalogProtocol.FieldOptionsRequest;
import java.util.Map;

/** 读取接口服务的代码元数据，不包含用户授权结论。 */
public interface InterfaceCatalogClient {
    Map<String, InterfaceMetadata> summaries(ApiDescriptor serviceRoute);

    InterfaceMetadata detail(ApiDescriptor route);

    default Map<String, Object> fieldOptions(ApiDescriptor serviceRoute, FieldOptionsRequest request) {
        throw new IllegalStateException("字段选项暂不可用");
    }
}
