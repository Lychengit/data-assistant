package com.djzy.assistant.iface.doctor.service;

/** 网关选择的接口 code 与当前实例的代码元数据不一致，拒绝执行。 */
public final class EndpointIdentityMismatchException extends RuntimeException {
    public EndpointIdentityMismatchException() {
        super("接口标识与当前实例不一致");
    }
}
