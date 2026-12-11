package com.djzy.assistant.iface.doctor.web;

import com.djzy.assistant.common.api.ApiEnvelope;
import com.djzy.assistant.common.api.ApiKind;
import com.djzy.assistant.iface.doctor.config.DoctorInterfaceProperties;
import com.djzy.assistant.common.endpoint.AgentEndpoint;
import com.djzy.assistant.common.endpoint.AgentField;
import com.djzy.assistant.iface.doctor.repo.DoctorQueryExecutor;
import com.djzy.assistant.iface.doctor.service.DoctorQueryResult;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 接口：医生名单（{@code POST /doctor/list}）。
 *
 * <p>存在理由不是"查得全"，而是**让模型先拿到真实的科室取值再过滤**：科室字段里存的是中文科室名
 * （心内科 / 呼吸科 …），模型很容易按直觉翻成拼音或英文去过滤 {@code /doctor/performance}，
 * 那样结果是空的且看不出错在哪。接口的 {@code scenario} 说明了这件事，模型据此先调这里。
 *
 * <p>约定同 {@link DoctorPerformanceApi}：由实际路由、接口注解与 DTO 生成目录。
 */
@RestController
public class DoctorListApi {

    public static final String PATH = "/doctor/list";

    private final DoctorQueryExecutor executor;
    private final int maxRows;

    public DoctorListApi(DoctorQueryExecutor executor, DoctorInterfaceProperties properties) {
        this.executor = executor;
        this.maxRows = properties.getMaxRows();
    }

    @PostMapping(path = PATH, produces = MediaType.APPLICATION_JSON_VALUE)
    @AgentEndpoint(code = "doctor.list", name = "医生名单", summary = "查询医生名单和科室。",
            whenToUse = "需要查找医生或获取真实科室编码时", sideEffect = ApiKind.READ)
    public DoctorQueryResult list(@Valid @RequestBody ApiEnvelope<Args> body) {
        Args args = body.args();

        // 结果标注实际服务与请求编号，方便核对这次查询的来源。
        Map<String, Object> provenance = new LinkedHashMap<>();
        provenance.put("service", "interface-doctor");
        provenance.put("httpPath", PATH);
        provenance.put("requestId", body.caller().requestId());

        // 比展示上限多读一条，由结果对象判断是否存在未展示记录。
        return DoctorQueryResult.of(PATH, executor.listDoctors(args.deptCode(), maxRows + 1), maxRows, provenance);
    }

    /** 入参 DTO 与字段说明是生成契约的来源。 */
    public record Args(@AgentField(description = "科室编码，仅用户明确要求过滤时传入", source = "doctor.list")
                       @JsonProperty("dept_code") String deptCode) {}
}
