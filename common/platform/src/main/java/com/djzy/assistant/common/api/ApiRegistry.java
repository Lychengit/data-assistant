package com.djzy.assistant.common.api;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 接口注册表读取端口（{@code sys_api}）。
 *
 * <p>调用按 {@link #findByCode} 解析稳定业务身份并基于主键校验授权。
 * 接口服务不使用该端口判定权限，迁移期间仍单独读取注册表做启动对账。
 */
public interface ApiRegistry {

    /** 按代码声明的稳定业务编码查询；未迁移的记录不应按路径推测编码。 */
    default Optional<ApiDescriptor> findByCode(String endpointCode) {
        return Optional.empty();
    }

    /**
     * 按注册行 id 批量取元数据（能力清单用）。
     *
     * <p>存在的理由：授权算出来的是 id 集合，而模型需要的是契约明细。分两步走比在权限库里
     * 重写一遍 {@code sys_api} 的列清单更不容易漂移。
     */
    List<ApiDescriptor> findByIds(Collection<Long> ids);
}
