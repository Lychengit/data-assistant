package com.djzy.assistant.iface.doctor.repo;

import java.util.List;
import java.util.Map;

/** 医生业务查询入口。调用方传入筛选值，Mapper 决定执行的查询。 */
public interface DoctorQueryExecutor {

    List<Map<String, Object>> listDoctors(String deptCode, int limit);

    List<Map<String, Object>> performance(String month, String metricKey, String doctorId, String deptCode, int limit);
}
