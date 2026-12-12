package com.djzy.assistant.common.endpoint;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 当前请求中彼此互斥的 JSON 字段。业务 DTO 仍须执行相同的校验。 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface AgentFieldChoice {
    String[] fields();
    boolean required() default true;
}
