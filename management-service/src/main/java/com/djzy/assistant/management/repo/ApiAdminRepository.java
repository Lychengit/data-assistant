package com.djzy.assistant.management.repo;

import java.util.List;
import java.util.Optional;

/** 接口授权主体和启停状态；接口契约来自业务服务代码。 */
public interface ApiAdminRepository {
    List<EndpointStatus> list();
    Optional<EndpointStatus> lockByCode(String endpointCode);
    boolean setEnabled(String endpointCode, boolean enabled);

    record EndpointStatus(String endpointCode, String service, boolean enabled) {}
}
