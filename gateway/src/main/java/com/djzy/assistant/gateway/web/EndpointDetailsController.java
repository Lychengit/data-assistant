package com.djzy.assistant.gateway.web;

import com.djzy.assistant.common.api.SystemFeature;
import com.djzy.assistant.common.api.EndpointCatalogProtocol;
import com.djzy.assistant.common.api.EndpointCatalogProtocol.FieldOptions;
import com.djzy.assistant.common.error.UnifiedErrors;
import com.djzy.assistant.common.web.auth.CurrentUser;
import com.djzy.assistant.common.web.auth.UserContext;
import com.djzy.assistant.gateway.core.AuthorizedInterfaceCatalog;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 当前用户按 code 获取接口说明；每次都重新计算授权。 */
@RestController
public final class EndpointDetailsController {
    private final AuthorizedInterfaceCatalog catalogs;

    public EndpointDetailsController(AuthorizedInterfaceCatalog catalogs) {
        this.catalogs = catalogs;
    }

    @PostMapping("/v1/permission/endpoint/resolve")
    public ResponseEntity<Object> resolve(@CurrentUser UserContext user, @RequestBody(required = false) Request request) {
        if (request == null || request.endpointCode() == null
                || !request.endpointCode().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
            return ResponseEntity.badRequest().body(Map.of("error", UnifiedErrors.NOT_FOUND_OR_FORBIDDEN));
        }
        try {
            var item = catalogs.findAccessible(user, request.endpointCode());
            if (item == null) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(Map.of("error", UnifiedErrors.NOT_FOUND_OR_FORBIDDEN));
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("endpointCode", item.code());
            body.put("name", item.name());
            body.put("summary", item.summary() == null ? "" : item.summary());
            body.put("whenToUse", item.whenToUse() == null ? List.of() : item.whenToUse());
            body.put("whenNotToUse", item.whenNotToUse() == null ? List.of() : item.whenNotToUse());
            body.put("write", item.write());
            body.put("confirmation", item.confirmation().name());
            if (item.analysisSource()) body.put("analysisSource", true);
            body.put("metadataVersion", item.metadataVersion());
            addRequiredSkill(body, item.code());
            body.put("paramSchema", item.paramSchema());
            if (item.resultSchema() != null) body.put("resultSchema", item.resultSchema());
            // 即使动态选项的字段填错，仍交付已授权的完整契约和可以查选项的字段名。
            var optionFields = EndpointCatalogProtocol.optionFields(item.paramSchema());
            if (!optionFields.isEmpty()) body.put("optionFields", optionFields);
            var options = request.options();
            if (options != null) {
                if (!options.valid() || !optionFields.contains(options.field())) {
                    body.put("optionsError", "字段选项参数不匹配，请使用 optionFields 中的字段名和合法的搜索或分页参数");
                } else {
                    addOptions(body, user, item.code(), options);
                }
            }
            return ResponseEntity.ok(body);
        } catch (DataAccessException e) {
            throw e;
        } catch (RuntimeException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", UnifiedErrors.SERVICE_UNAVAILABLE));
        }
    }

    private void addOptions(Map<String, Object> body, UserContext user, String code, FieldOptions options) {
        Map<String, Object> page;
        try {
            page = catalogs.fieldOptions(user, code, options);
        } catch (IllegalStateException e) {
            // 下游选项读取失败时仍可交付已核对的契约，模型需要区分故障与空结果。
            page = null;
        }
        if (page == null) body.put("optionsError", "字段选项暂无法核实，请勿猜测编码");
        else body.put("options", page);
    }

    /** 按用户返回精简目录，不返回完整 Schema 或内部路由。 */
    @GetMapping("/v1/permission/catalog")
    public ResponseEntity<Object> catalog(@CurrentUser UserContext user) {
        // 目录使用本次登录身份筛选，接口定义由下游服务提供。这里只返回 Agent 选择工具需要的摘要。
        AuthorizedInterfaceCatalog.Catalog catalog;
        try {
            catalog = catalogs.accessible(user);
        } catch (RuntimeException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", UnifiedErrors.AUTHORIZATION_UNAVAILABLE));
        }
        if (catalog.endpoints().isEmpty() && catalog.unavailableEndpoints().stream()
                .anyMatch(item -> SystemFeature.forEndpoint(item.endpointCode()) == null)) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", UnifiedErrors.SERVICE_UNAVAILABLE));
        }
        List<Map<String, Object>> endpoints = new ArrayList<>();
        for (var item : catalog.endpoints()) {
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("endpointCode", item.code());
            summary.put("name", item.name());
            summary.put("summary", item.summary() == null ? "" : item.summary());
            summary.put("whenToUse", item.whenToUse() == null ? List.of() : item.whenToUse());
            summary.put("whenNotToUse", item.whenNotToUse() == null ? List.of() : item.whenNotToUse());
            summary.put("write", item.write());
            summary.put("confirmation", item.confirmation().name());
            if (item.analysisSource()) summary.put("analysisSource", true);
            if (!item.optionFields().isEmpty()) summary.put("optionFields", item.optionFields());
            addRequiredSkill(summary, item.code());
            endpoints.add(summary);
        }
        return ResponseEntity.ok(Map.of("skills", catalog.skills(), "endpoints", endpoints, "features", catalog.features(),
                "skillEndpoints", catalog.skillEndpoints(), "unavailableEndpoints", catalog.unavailableEndpoints()));
    }

    public record Request(String endpointCode, FieldOptions options) {
        public Request(String endpointCode) { this(endpointCode, null); }
    }

    public record MetadataRequest(List<String> codes) {}

    @PostMapping("/v1/permission/admin/endpoint-metadata")
    public ResponseEntity<Object> administrativeMetadata(@CurrentUser UserContext user, @RequestBody MetadataRequest request) {
        if (request == null || request.codes() == null || request.codes().size() > 100
                || request.codes().stream().anyMatch(code -> code == null || !code.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")))
            return ResponseEntity.badRequest().body(Map.of("error", "接口清单无效"));
        var metadata = catalogs.administrativeMetadata(user, request.codes());
        if (metadata == null) return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", UnifiedErrors.FORBIDDEN));
        return ResponseEntity.ok(metadata.values().stream().map(item -> {
            Map<String,Object> row = new LinkedHashMap<>();
            row.put("endpointCode", item.code());
            row.put("name", item.name());
            row.put("summary", item.summary());
            row.put("write", item.write());
            row.put("confirmation", item.confirmation().name());
            if (item.analysisSource()) row.put("analysisSource", true);
            row.put("metadataVersion", item.metadataVersion());
            row.put("paramSchema", item.paramSchema());
            row.put("resultSchema", item.resultSchema());
            row.put("whenToUse", item.whenToUse());
            row.put("whenNotToUse", item.whenNotToUse());
            addRequiredSkill(row, item.code());
            return row;
        }).toList());
    }

    private static void addRequiredSkill(Map<String, Object> entry, String endpointCode) {
        var feature = SystemFeature.forEndpoint(endpointCode);
        if (feature != null) entry.put("requiredSkillCode", feature.skillCode());
    }
}
