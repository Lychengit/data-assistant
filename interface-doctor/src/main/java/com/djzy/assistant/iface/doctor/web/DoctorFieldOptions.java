package com.djzy.assistant.iface.doctor.web;

import com.djzy.assistant.common.api.EndpointCatalogProtocol;
import com.djzy.assistant.common.api.EndpointCatalogProtocol.FieldOptionsRequest;
import com.djzy.assistant.iface.doctor.repo.MetricDictionary;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 网关核对目标接口权限，医生服务提供该接口实际支持的指标范围。 */
@RestController
public class DoctorFieldOptions {
    private static final int PAGE_SIZE = 20;
    private final MetricDictionary dictionary;
    private final ObjectMapper mapper;

    public DoctorFieldOptions(MetricDictionary dictionary, ObjectMapper mapper) {
        this.dictionary = dictionary;
        this.mapper = mapper;
    }

    @PostMapping(EndpointCatalogProtocol.OPTIONS_PATH)
    public ResponseEntity<?> find(@RequestBody FieldOptionsRequest request) throws com.fasterxml.jackson.core.JsonProcessingException {
        var options = request.options();
        if (request.userId() == null || request.userId().isBlank() || options == null || !options.valid()
                || !"doctor.performance".equals(request.endpointCode()) || !"metric_key".equals(options.field())) {
            return ResponseEntity.badRequest().body(Map.of("error", "无效的指标字段"));
        }
        var rows = dictionary.options(options.query(), options.cursor(), PAGE_SIZE + 1);
        boolean complete = rows.size() <= PAGE_SIZE;
        var items = new ArrayList<Map<String, Object>>();
        for (var row : rows.subList(0, Math.min(rows.size(), PAGE_SIZE))) {
            Map<String, Object> item = new LinkedHashMap<>(row);
            Object aliases = item.get("aliases");
            item.put("aliases", aliases == null ? List.of()
                    : mapper.readValue(aliases.toString(), new TypeReference<List<String>>() {}));
            items.add(item);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("complete", complete);
        result.put("scope", options.query() == null || options.query().isBlank() ? "all" : "matching");
        if (!complete) result.put("nextCursor", items.getLast().get("metric_key"));
        return ResponseEntity.ok(result);
    }
}
