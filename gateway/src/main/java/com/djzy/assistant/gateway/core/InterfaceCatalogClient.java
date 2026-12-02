package com.djzy.assistant.gateway.core;

import com.djzy.assistant.common.api.ApiDescriptor;
import java.util.Map;

/** 读取接口服务的代码元数据，不包含用户授权结论。 */
@FunctionalInterface
public interface InterfaceCatalogClient {
    Map<String, InterfaceMetadata> snapshot(ApiDescriptor serviceRoute);
}
