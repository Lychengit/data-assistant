package com.djzy.assistant.iface.doctor.web;

import com.djzy.assistant.common.api.ApiEnvelope;
import com.djzy.assistant.common.api.ApiKind;
import com.djzy.assistant.common.api.ApiResult;
import com.djzy.assistant.iface.doctor.config.DoctorInterfaceProperties;
import com.djzy.assistant.common.endpoint.AgentEndpoint;
import com.djzy.assistant.common.endpoint.AgentField;
import com.djzy.assistant.iface.doctor.repo.DoctorQueryExecutor;
import com.djzy.assistant.iface.doctor.repo.MetricDictionary;
import com.djzy.assistant.iface.doctor.repo.MetricInfo;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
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
            sideEffect = ApiKind.READ, requestType = Args.class, responseType = PerformanceResult.class)
    public PerformanceResult performance(@Valid @RequestBody ApiEnvelope<Args> body) {
        Args args = body.args();
        if (args.fields() != null && args.fields().stream().anyMatch(field -> field == null || !AVAILABLE_FIELDS.contains(field))) {
            throw new DoctorInputProblem("INVALID_RESULT_FIELD", "fields", "请输入接口详情中声明的结果字段");
        }
        Set<String> selected = args.fields() == null ? AVAILABLE_FIELDS : Set.copyOf(args.fields());

        // I3：指标必须命中口径字典（§4.3 L2）——查不到就是不可溯源，直接拒绝而不是悄悄少标注
        MetricInfo metric = metricDictionary
                .find(args.metricKey())
                .orElseThrow(() -> new DoctorInputProblem("INVALID_METRIC", "metric_key", "指标不可用，请在接口详情中刷新可用指标"));

        // 当前查询使用演示数据的筛选条件。接入真实数据时，接口服务在此处按可信身份推导科室范围并记录审计。
        // XML 负责应用可选筛选条件。多取一行即可判断结果是否超过约定的展示上限。
        int limit = Math.max(1, maxRows);
        var rows = executor.performance(args.month(), metric.metricKey(), args.doctorId(), args.deptCode(), limit + 1);
        return new PerformanceResult(PATH, rows.stream().limit(limit).map(row -> PerformanceRow.from(row, selected)).toList(),
                rows.size() > limit, new Provenance("interface-doctor", PATH, body.caller().requestId(),
                    args.month(), metric.metricKey(), metric.name(), metric.unit(), metric.basis(), metric.definition(), metric.timeBasis(),
                    "%".equals(metric.unit()) ? "当前值为业务表原始值，已登记百分比单位。原始量纲无明确依据时保留原值，勿直接附百分号或换算。" : "当前值为业务表原始值。"));
    }

    private static final Set<String> AVAILABLE_FIELDS = Arrays.stream(PerformanceRow.class.getRecordComponents())
            .map(component -> component.getAccessor().getAnnotation(JsonProperty.class).value())
            .collect(Collectors.toUnmodifiableSet());

    public record PerformanceResult(String httpPath,
            @AgentField(description = "每行是一名医生的一项月度指标明细。选择列不会进行分组或汇总。")
            List<PerformanceRow> rows, boolean truncated, Provenance provenance) implements ApiResult {}

    public record PerformanceRow(
            @JsonInclude(JsonInclude.Include.NON_NULL) @JsonProperty("doctor_id") @AgentField(description = "医生编号") String doctorId,
            @JsonInclude(JsonInclude.Include.NON_NULL) @JsonProperty("doctor_name") @AgentField(description = "医生姓名") String doctorName,
            @JsonInclude(JsonInclude.Include.NON_NULL) @JsonProperty("dept_code") @AgentField(description = "科室编码") String deptCode,
            @JsonInclude(JsonInclude.Include.NON_NULL) @JsonProperty("stat_month") @AgentField(description = "统计月份") String statMonth,
            @JsonInclude(JsonInclude.Include.NON_NULL) @JsonProperty("metric_key") @AgentField(description = "本次采用的指标编码") String metricKey,
            @JsonInclude(JsonInclude.Include.NON_NULL) @JsonProperty("metric_value") @AgentField(description = "指标原始值，解释时依据本次口径") BigDecimal metricValue) {
        static PerformanceRow from(Map<String, Object> row, Set<String> fields) {
            return new PerformanceRow((String) value(row, fields, "doctor_id"), (String) value(row, fields, "doctor_name"),
                    (String) value(row, fields, "dept_code"), (String) value(row, fields, "stat_month"),
                    (String) value(row, fields, "metric_key"), (BigDecimal) value(row, fields, "metric_value"));
        }

        private static Object value(Map<String, Object> row, Set<String> fields, String name) {
            return fields.contains(name) ? row.get(name) : null;
        }
    }

    public record Provenance(String service, String httpPath, String requestId, String month, String metricKey,
            @JsonInclude(JsonInclude.Include.NON_NULL) String metricName, @JsonInclude(JsonInclude.Include.NON_NULL) String unit,
            @JsonInclude(JsonInclude.Include.NON_NULL) String basis, @JsonInclude(JsonInclude.Include.NON_NULL) String definition,
            @JsonInclude(JsonInclude.Include.NON_NULL) String timeBasis,
            @AgentField(description = "原始数值的解释及换算边界") String valueRepresentation) {}

    /** 入参 DTO 与字段说明是生成契约的来源。 */
    public record Args(
            @AgentField(description = "统计月份", example = "2026-08") @NotBlank(message = "month 必填")
                    @Pattern(regexp = "\\d{4}-(0[1-9]|1[0-2])", message = "month 格式应为 YYYY-MM，月份 01-12")
                    String month,
            @AgentField(description = "当前绩效查询支持的指标编码。按需查询名称、别名和定义，再按用户原意选择。", options = true)
            @NotBlank(message = "metric_key 必填") @JsonProperty("metric_key") String metricKey,
            @AgentField(description = "医生 ID，必须来自可信查询结果", source = "doctor.list")
            @JsonProperty("doctor_id") String doctorId,
            @AgentField(description = "科室编码，必须来自可信查询结果", source = "doctor.list")
            @JsonProperty("dept_code") String deptCode,
            @Size(min = 1, max = 6) @AgentField(description = "填写本接口 resultSchema.rows 中的字段名；省略时返回默认六列",
                    source = "resultSchema.properties.rows.items.properties")
            List<String> fields) {
        public Args(String month, String metricKey, String doctorId, String deptCode) {
            this(month, metricKey, doctorId, deptCode, null);
        }
    }
}
