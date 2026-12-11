package com.djzy.assistant.spi.tool;

/**
 * 副作用等级用于默认确认策略、重试、审计及超时。业务接口可单独声明确认策略。
 *
 * <p>权限由「是否授予该接口」决定；要禁止某角色写，就不给它写接口的授权。
 */
public enum SideEffect {
    READ,
    WRITE;

    public boolean isWrite() {
        return this == WRITE;
    }
}
