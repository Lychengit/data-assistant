package com.djzy.assistant.management.repo;

import com.djzy.assistant.common.api.SystemFeature;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Optional;

/** 接口授权主体和启停状态；接口契约来自业务服务代码。 */
public interface ApiAdminRepository {
    List<EndpointStatus> list();
    Optional<EndpointStatus> lockByCode(String endpointCode);
    boolean setEnabled(String endpointCode, boolean enabled);

    record EndpointStatus(String endpointCode, String service, boolean enabled) {
        @JsonProperty("requiredSkillCode")
        @JsonInclude(JsonInclude.Include.NON_NULL)
        public String requiredSkillCode() {
            var feature = SystemFeature.forEndpoint(endpointCode);
            return feature == null ? null : feature.skillCode();
        }
    }
}
