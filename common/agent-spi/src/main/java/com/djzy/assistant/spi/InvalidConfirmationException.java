package com.djzy.assistant.spi;

/** 确认编号与当前待确认操作不匹配，或待确认状态不可恢复。 */
public final class InvalidConfirmationException extends RuntimeException {
    public InvalidConfirmationException() {
        super("确认已失效或不存在");
    }
}
