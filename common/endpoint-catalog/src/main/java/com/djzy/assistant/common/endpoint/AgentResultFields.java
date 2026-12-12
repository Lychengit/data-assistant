package com.djzy.assistant.common.endpoint;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 声明请求 DTO 中控制 JSON 响应选列的 List<String> 字段。 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.RECORD_COMPONENT)
public @interface AgentResultFields {

    /** 相对的 JSON 对象路径。空串代表响应根对象，例如 rows 下的医生姓名可简写为 doctor_name。 */
    String relativeTo() default "";

    /** 即使请求显式选列也保留的响应路径。路径以响应根对象为起点。 */
    String[] always() default {};
}
