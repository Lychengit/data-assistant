package com.djzy.assistant.common.endpoint;

import com.djzy.assistant.common.api.ApiKind;
import com.djzy.assistant.common.api.ConfirmationPolicy;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 由业务接口维护的模型可见描述；路由从 Spring 映射读取。 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface AgentEndpoint {
    String code();
    String name();
    String summary();
    String[] whenToUse() default {};
    String[] whenNotToUse() default {};
    /** 必须由接口开发者显式声明，不能将未声明的副作用默认为只读。 */
    ApiKind sideEffect();
    /** 允许已获授权的用户将本接口的只读响应送入隔离分析，并生成本人附件。 */
    boolean analysisSource() default false;
    /** 默认按副作用决定是否需要确认，只有接口开发者可在此覆盖。 */
    ConfirmationPolicy confirmation() default ConfirmationPolicy.DEFAULT;
}
