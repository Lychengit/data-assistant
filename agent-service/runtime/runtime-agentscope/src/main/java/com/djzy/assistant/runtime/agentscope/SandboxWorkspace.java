package com.djzy.assistant.runtime.agentscope;

import io.agentscope.harness.agent.sandbox.snapshot.SandboxSnapshotSpec;

/** 由平台按可信会话归属绑定本轮快照，不把账号或存储凭据交给脚本。 */
public interface SandboxWorkspace {
    Save open(String login, String sessionId, String turnId, String scheduledRunId);

    /** 共享 Agent 构建 Docker 客户端时还没有当前轮次。 */
    long maxBytes();

    /** SDK 负责归档和还原。平台在 SDK 释放容器后核实本轮归档是否已经保存。 */
    interface Save extends SandboxSnapshotSpec {
        void verifySaved();

        /** 归档前限制工作区大小，避免过大的归档进入 Java 堆。 */
        long maxBytes();
    }
}
