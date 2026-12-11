package com.djzy.assistant.iface.doctor.web;

import com.djzy.assistant.common.api.ApiEnvelope;
import com.djzy.assistant.common.api.ApiKind;
import com.djzy.assistant.iface.doctor.config.DoctorInterfaceProperties;
import com.djzy.assistant.common.endpoint.AgentEndpoint;
import com.djzy.assistant.common.endpoint.AgentField;
import com.djzy.assistant.iface.doctor.repo.DoctorQueryExecutor;
import com.djzy.assistant.iface.doctor.repo.MetricDictionary;
import com.djzy.assistant.iface.doctor.repo.MetricInfo;
import com.djzy.assistant.iface.doctor.service.DoctorQueryResult;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 接口：医生绩效明细（{@code POST /doctor/performance}）。
 *
 * <p>接口声明参数与业务校验，医生查询的 XML Mapper 负责筛选和排序。
 *
 * <p>启动时根据实际 Spring 路由、接口注解和入参 DTO 生成目录，业务编码自动登记但不自动授予权限。
 */
@RestController
public class DoctorPerformanceApi {

    public static final String PATH = "/doctor/performance";

    private final MetricDictionary metricDictionary;
    private final DoctorQueryExecutor executor;
    private final int maxRows;

    public DoctorPerformanceApi(
            MetricDictionary metricDictionary, DoctorQueryExecutor executor, DoctorInterfaceProperties properties) {
        this.metricDictionary = metricDictionary;
        this.executor = executor;
        this.maxRows = properties.getMaxRows();
    }

    @PostMapping(path = PATH, produces = MediaType.APPLICATION_JSON_VALUE)
    @AgentEndpoint(code = "doctor.performance", name = "医生绩效明细", summary = "查询指定月份的医生绩效指标。",
            whenToUse = "查询医生或科室的绩效指标时", whenNotToUse = "尚需确定医生或科室编码时先查询医生名单",
            sideEffect = ApiKind.READ)
    public DoctorQueryResult performance(@Valid @RequestBody ApiEnvelope<Args> body) {
        Args args = body.args();

        // I3：指标必须命中口径字典（§4.3 L2）——查不到就是不可溯源，直接拒绝而不是悄悄少标注
        MetricInfo metric = metricDictionary
                .find(args.metricKey())
                .orElseThrow(() -> new IllegalArgumentException("未知指标：" + args.metricKey()));

        // 当前查询使用演示数据的筛选条件。接入真实数据时，接口服务在此处按可信身份推导科室范围并记录审计。
        // XML 负责应用可选筛选条件。多取一行即可判断结果是否超过约定的展示上限。
        var rows = executor.performance(args.month(), metric.metricKey(), args.doctorId(), args.deptCode(), maxRows + 1);
        return DoctorQueryResult.of(PATH, rows, maxRows, provenance(args, metric, body));
    }

    private static Map<String, Object> provenance(Args args, MetricInfo metric, ApiEnvelope<Args> body) {
        Map<String, Object> provenance = new LinkedHashMap<>();
        provenance.put("service", "interface-doctor");
        provenance.put("httpPath", PATH);
        provenance.put("requestId", body.caller().requestId());
        provenance.put("month", args.month());
        provenance.put("metricKey", metric.metricKey());
        putIfPresent(provenance, "metricName", metric.name());
        putIfPresent(provenance, "unit", metric.unit());
        putIfPresent(provenance, "basis", metric.basis());
        return provenance;
    }

    private static void putIfPresent(Map<String, Object> target, String key, Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    /** 入参 DTO 与字段说明是生成契约的来源。 */
    public record Args(
            @AgentField(description = "统计月份", example = "2026-08") @NotBlank(message = "month 必填")
                    @Pattern(regexp = "\\d{4}-(0[1-9]|1[0-2])", message = "month 格式应为 YYYY-MM，月份 01-12")
                    String month,
            @AgentField(description = "指标编码", example = "outpatient_visits")
            @NotBlank(message = "metric_key 必填") @JsonProperty("metric_key") String metricKey,
            @AgentField(description = "医生 ID，必须来自可信查询结果", source = "doctor.list")
            @JsonProperty("doctor_id") String doctorId,
            @AgentField(description = "科室编码，必须来自可信查询结果", source = "doctor.list")
            @JsonProperty("dept_code") String deptCode) {}
}
