package com.djzy.assistant.iface.doctor.web;

/** 可由调用方纠正的公开业务错误。消息由代码提供，避免回显未经核验的输入。 */
final class DoctorInputProblem extends RuntimeException {
    final String code;
    final String field;

    DoctorInputProblem(String code, String field, String message) {
        super(message);
        this.code = code;
        this.field = field;
    }
}
