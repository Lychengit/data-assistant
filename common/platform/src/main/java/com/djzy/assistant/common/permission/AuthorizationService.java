package com.djzy.assistant.common.permission;

import com.djzy.assistant.common.api.SystemFeature;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 权限判定函数唯一实现（§4.6 / §4.9 / §19.1）：任何入口都调这里，不得各写一份。
 *
 * <pre>
 * rolesOf(user)            → 角色集（多角色并存）
 * viewableSkills(user)     → 角色普通技能 + 已获功能授权的系统内置技能
 * canTrigger(user, skill)  → 节点 B / E 的技能触发校验
 * runtimeApis(skill)       → skill_api(approved=true)
 * apiSet(user)             → Σ(可用技能 → skill_api) ∪ role_api，专属管理接口还需匹配内置技能
 * decideApiCall(user, api) → 节点 E 单点判定（授权）
 * </pre>
 *
 * <p>口径要点（§19.1）：**授权取并集**；技能不携带范围，范围也不再由平台配置——
 * 数据可见范围由接口服务基于登录人自行推导，所以这里只有"有没有这把钥匙"，没有"能看多少数据"。
 * 无授权来源即拒绝，绝不退化成"放行但空数据"。
 */
public final class AuthorizationService {

    private final PermissionRepository repository;

    public AuthorizationService(PermissionRepository repository) {
        this.repository = repository;
    }

    public List<String> rolesOf(String userId) {
        return List.copyOf(repository.roleIdsOf(userId));
    }

    public Set<SystemFeature> features(String userId) {
        var features = EnumSet.noneOf(SystemFeature.class);
        for (var code : repository.featureCodesOfUser(userId)) features.add(SystemFeature.valueOf(code));
        return Set.copyOf(features);
    }

    public boolean hasFeature(String userId, SystemFeature feature) {
        return features(userId).contains(feature);
    }

    /** 普通授权不能引入系统技能。历史残留或错误写入 role_skill 的记录同样无效。 */
    private Set<String> grantedSkills(List<String> roles, Set<SystemFeature> features) {
        Set<String> codes = new LinkedHashSet<>(repository.skillCodesOfRoles(roles));
        codes.removeIf(code -> SystemFeature.forSkill(code) != null);
        for (var feature : features) codes.add(feature.skillCode());
        return Set.copyOf(codes);
    }

    /** 节点 A：该用户可见（即可执行）的技能。 */
    public Set<String> viewableSkills(String userId) {
        return grantedSkills(repository.roleIdsOf(userId), features(userId));
    }

    /** 节点 B / E：技能触发校验。 */
    public boolean canTrigger(String userId, String skillCode) {
        if (skillCode == null || skillCode.isBlank()) {
            return false;
        }
        return viewableSkills(userId).contains(skillCode);
    }

    /** 节点 C：技能执行器白名单（只暴露该技能自己声明且审核通过的接口）。 */
    public Set<Long> runtimeApis(String skillCode) {
        return Set.copyOf(repository.approvedApiIdsOfSkill(skillCode));
    }

    /** 授权并集公式唯一实现（§4.6）：Σ(角色配置技能 → skill_api) ∪ 角色直配接口。 */
    public Set<Long> apiSet(String userId) {
        return interfaceGrants(userId).apiIds();
    }

    /** 一次读取目录所需的接口授权并集及技能绑定。 */
    public InterfaceGrants interfaceGrants(String userId) {
        // 角色是权限来源。先查直配接口，再合并当前角色可用技能绑定的已批准接口。
        List<String> roles = repository.roleIdsOf(userId);
        Set<Long> apis = new LinkedHashSet<>(repository.directApiIdsOfRoles(roles));
        Map<String, Set<Long>> skillApis = new LinkedHashMap<>();
        var features = features(userId);
        for (String skillCode : grantedSkills(roles, features)) {
            Set<Long> ids = runtimeApis(skillCode);
            skillApis.put(skillCode, ids);
            apis.addAll(ids);
        }
        return new InterfaceGrants(Set.copyOf(apis), Map.copyOf(skillApis), features);
    }

    /** 节点 E：网关单点判定（授权）。 */
    public ApiCallDecision decideApiCall(String userId, long apiId, String skillCode) {
        if (skillCode != null && !skillCode.isBlank()) {
            // 传了技能编码时，既要有使用这个技能的权限，也要核对该技能包含所请求的接口。
            if (!canTrigger(userId, skillCode)) {
                return ApiCallDecision.deny("SKILL_NOT_TRIGGERABLE");
            }
            if (!repository.approvedApiIdsOfSkill(skillCode).contains(apiId)) {
                return ApiCallDecision.deny("API_NOT_IN_SKILL_WHITELIST");
            }
            return ApiCallDecision.allow();
        }
        // 普通接口直调按用户授权并集判断，专属技能的附加规则由网关调用入口执行。
        if (!apiSet(userId).contains(apiId)) {
            return ApiCallDecision.deny("API_NOT_IN_USER_UNION");
        }
        return ApiCallDecision.allow();
    }

    /** 该技能是否声明了这个接口（技能执行器侧用，避免它自己去查接口编码）。 */
    public boolean skillDeclaresApi(String skillCode, long apiId) {
        return skillCode != null && !skillCode.isBlank() && runtimeApis(skillCode).contains(apiId);
    }

    public record InterfaceGrants(Set<Long> apiIds, Map<String, Set<Long>> skillApiIds, Set<SystemFeature> features) {}
}
