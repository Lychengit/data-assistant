package com.djzy.assistant.common.endpoint;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 给模型的字段语义；真正的约束仍由业务 DTO 的校验注解执行。 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.RECORD_COMPONENT, ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER})
public @interface AgentField {
    String description();
    String example() default "";
    String source() default "";
    /** 字段值来自此业务接口自身提供的动态选项。 */
    boolean options() default false;
    /** 响应字段允许被 fields 选中。标在对象上表示整个对象可作为一个字段返回。 */
    boolean selectable() default false;
}
