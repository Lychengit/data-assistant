import { request } from "@/api/http";
import type { FeatureCode } from "@/api/personal";
import { toQuery, type AuditWindow } from "@/lib/time";

/**
 * 管理后台接口（§18.4.6 M2–M6）。
 *
 * 平台元数据（角色 / 接口 / 口径 / 技能 / 审计）**不挂在业务对象树上**，
 * 所以它们直连 management-service，不经数据网关；但入口只有 admin（§20.4）。
 */

export interface RoleFeatureGrant {
  roleCode: string;
  featureCode: FeatureCode;
  name: string;
  description: string;
  skillCode: string;
  skillName: string;
  enabled: boolean;
}

export interface RoleApiGrant {
  roleCode: string;
  endpointCode: string;
  configured: true;
  endpointEnabled: boolean;
  httpMethod: string;
  httpPath: string;
  /** 展示用的一行式标识，如 `POST /doctor/performance` */
  route: string;
}

/** 角色（`sys_role`）：授权的**主语**，由 `GET /v1/admin/role` 提供，页面靠它填下拉框而不是让人手敲编码。 */
export interface RoleSummary {
  roleCode: string;
  roleName: string;
  /** 备注：这个角色大概管什么（只读说明） */
  remark: string | null;
}

/** 一条「角色 × 技能」授权（`role_skill`）：回答"这个角色能不能看到并使用这个技能"。 */
export interface RoleSkillGrant {
  roleCode: string;
  /** 技能行 id（`sys_skill.id`） */
  skillId: number;
  skillCode: string;
  skillName: string;
  /**
   * 可见性（`role_skill.can_view`）：不可见的技能不进网关下发的能力集，
   * 也就不会出现在模型的工作区里（§4.7）。
   */
  canView: boolean;
}

export interface ApiRegistration {
  endpointCode: string;
  service: string;
  enabled: boolean;
  requiredSkillCode?: string;
}

export interface MetricDefinition {
  metricKey: string;
  domain?: string | null;
  name?: string | null;
  aliases?: string[] | null;
  definition?: string | null;
  formula?: string | null;
  timeBasis?: string | null;
  unit?: string | null;
  scale?: number | null;
  rounding?: number | null;
  derivedOf?: Record<string, any> | null;
  timezone?: string | null;
  basis?: string | null;
  enabled?: boolean;
  updatedAt?: string;
}

export interface SkillSummary {
  featureCode: FeatureCode | null;
  skillCode: string;
  name: string;
  description: string | null;
  status: string;
  latestVersion: string | null;
  latestStatus: string | null;
  updatedAt: string | null;
  databaseSkill: boolean;
}

/** 系统功能及对应内置技能只授权一次。 */
export function listRoleFeatures(roleCode: string): Promise<RoleFeatureGrant[]> {
  return request(`/v1/admin/role-feature?${new URLSearchParams({ roleCode })}`);
}

export function saveRoleFeature(roleCode: string, featureCode: FeatureCode, enabled: boolean): Promise<RoleFeatureGrant> {
  return request("/v1/admin/role-feature", { method: "PUT", body: { roleCode, featureCode, enabled } });
}

// ---------- M2 角色 / 接口授权 ----------

export function listRoleApi(roleCode: string): Promise<RoleApiGrant[]> {
  return request(`/v1/admin/role-api?${new URLSearchParams({ roleCode })}`);
}

export function upsertRoleApi(roleCode: string, endpointCode: string): Promise<RoleApiGrant> {
  return request("/v1/admin/role-api", { method: "PUT", body: { roleCode, endpointCode } });
}

export function revokeRoleApi(roleCode: string, endpointCode: string): Promise<{ revoked: boolean; configured: false; roleCode: string; endpointCode: string }> {
  return request(`/v1/admin/role-api?${new URLSearchParams({ roleCode, endpointCode })}`, {
    method: "DELETE"
  });
}

// ---------- M2 角色清单 ----------

/** 角色只读清单：管理端两张配置表的主语，只有 admin 能读。 */
export function listRoles(): Promise<RoleSummary[]> {
  return request("/v1/admin/role");
}

// ---------- M2 角色 / 技能授权 ----------

/**
 * 角色已配的技能。给技能是**一件事**，不是两件：这个角色既"看得到这个技能包"，
 * **也顺带获得该技能绑定并审核通过的接口**（`skill_api`），授权结果与 `role_api` 取并集（§4.6 / ADR-19）。
 * 没绑进技能的接口（`role_api`）才需要在 `role_api` 里直配。
 */
export function listRoleSkill(roleCode: string): Promise<RoleSkillGrant[]> {
  return request(`/v1/admin/role-skill?${new URLSearchParams({ roleCode })}`);
}

export function upsertRoleSkill(
  roleCode: string,
  skillCode: string,
  canView = true
): Promise<RoleSkillGrant> {
  return request("/v1/admin/role-skill", { method: "PUT", body: { roleCode, skillCode, canView } });
}

export function revokeRoleSkill(roleCode: string, skillCode: string): Promise<{ revoked: boolean }> {
  return request(`/v1/admin/role-skill?${new URLSearchParams({ roleCode, skillCode })}`, {
    method: "DELETE"
  });
}

// ---------- M4 接口注册 ----------

export function listApis(): Promise<ApiRegistration[]> {
  return request("/v1/admin/api");
}

export function setApiEnabled(endpointCode: string, enabled: boolean): Promise<ApiRegistration> {
  return request(`/v1/admin/api/${encodeURIComponent(endpointCode)}/enabled?enabled=${enabled}`, { method: "PUT" });
}

// ---------- M5 口径字典 ----------

export function listMetrics(): Promise<MetricDefinition[]> {
  return request("/v1/admin/metric");
}

export function upsertMetric(metric: MetricDefinition, mode?: "create" | "edit", expected?: string): Promise<MetricDefinition> {
  const options = new URLSearchParams();
  if (mode) options.set("mode", mode);
  if (expected) options.set("expected", expected);
  const suffix = options.size ? `?${options}` : "";
  return request(`/v1/admin/metric${suffix}`, { method: "PUT", body: metric });
}

export function setMetricEnabled(metricKey: string, enabled: boolean): Promise<Record<string, any>> {
  return request(`/v1/admin/metric/${encodeURIComponent(metricKey)}/enabled?enabled=${enabled}`, { method: "PUT" });
}

export function deleteMetric(metricKey: string): Promise<{ deleted: boolean }> {
  return request(`/v1/admin/metric/${encodeURIComponent(metricKey)}`, { method: "DELETE" });
}

// ---------- M3 技能包 ----------

export interface SkillScriptParameter { name: string; description: string; required: boolean }

export interface SkillScriptEntry {
  path: string;
  interpreter: string;
  parameters: SkillScriptParameter[] | null;
  outputDescription: string | null;
}

export interface SkillDraftInput {
  name: string;
  description: string;
  content: string;
  whenToUse: string[];
  whenNotToUse: string[];
  examples: string[];
  endpointCodes: string[];
  revision?: number;
  scriptEntries?: SkillScriptEntry[] | null;
}

export interface SkillDraft extends SkillDraftInput {
  skillCode: string;
  revision: number;
  attachmentName?: string | null;
}

export type SkillDraftSummary = Pick<SkillDraft, "skillCode" | "name" | "description" | "revision">;

export function listSkillDrafts(): Promise<SkillDraftSummary[]> {
  return request("/v1/admin/skill-drafts");
}

export function getSkillDraft(code: string): Promise<SkillDraft> {
  return request(`/v1/admin/skill-drafts/${encodeURIComponent(code)}`);
}

export function saveSkillDraft(input: SkillDraftInput, code?: string): Promise<SkillDraft> {
  return request(code ? `/v1/admin/skill-drafts/${encodeURIComponent(code)}` : "/v1/admin/skill-drafts", {
    method: code ? "PUT" : "POST", body: input
  });
}

export function publishSkillDraft(code: string, revision: number): Promise<{ skillCode: string; revision: number }> {
  return request(`/v1/admin/skill-drafts/${encodeURIComponent(code)}/publish`, { method: "POST", body: { revision } });
}

export function uploadSkillAttachment(code: string, revision: number, file: File): Promise<SkillDraft> {
  const body = new FormData();
  body.append("file", file);
  return request(`/v1/admin/skill-drafts/${encodeURIComponent(code)}/attachment?revision=${revision}`, { method: "POST", body });
}

export function removeSkillAttachment(code: string, revision: number): Promise<SkillDraft> {
  return request(`/v1/admin/skill-drafts/${encodeURIComponent(code)}/attachment?revision=${revision}`, { method: "DELETE" });
}

export function listSkills(): Promise<SkillSummary[]> {
  return request("/v1/admin/skill");
}

export function skillDetail(skillCode: string): Promise<{ boundEndpointCodes: string[] }> {
  return request(`/v1/admin/skill/${encodeURIComponent(skillCode)}`);
}

export interface SkillWorkspace {
  code: string;
  status: string;
  revision: number;
  roles: string[];
  endpoints: string[];
  versions: { revision: number; name: string; attachment: string | null; publishedAt: string }[];
  protectedSkill: boolean;
  publishedText: Pick<SkillDraftInput, "name" | "description" | "content"> | null;
}

export function skillWorkspace(code: string): Promise<SkillWorkspace> {
  return request(`/v1/admin/skill/${encodeURIComponent(code)}/workspace`);
}

export function changeSkillLifecycle(code: string, revision: number, action: "archive" | "restore" | "delete"): Promise<void> {
  return request(`/v1/admin/skill/${encodeURIComponent(code)}/lifecycle`, { method: "PUT", body: { revision, action } });
}

export function discardSkillDraft(code: string, revision: number): Promise<void> {
  return request(`/v1/admin/skill-drafts/${encodeURIComponent(code)}?revision=${revision}`, { method: "DELETE" });
}

export function setSkillEnabled(skillCode: string, enabled: boolean): Promise<Record<string, any>> {
  return request(`/v1/admin/skill/${encodeURIComponent(skillCode)}/enabled`, {
    method: "PUT",
    body: { enabled }
  });
}

// ---------- M6 审计 / 回放 / 监控 ----------

export function auditDataAccess(window: AuditWindow, filter: Record<string, string | undefined> = {}) {
  return request<Record<string, any>[]>(`/v1/admin/audit/data-access?${toQuery(window, filter)}`);
}

export function auditPermission(window: AuditWindow, filter: Record<string, string | undefined> = {}) {
  return request<Record<string, any>[]>(`/v1/admin/audit/permission?${toQuery(window, filter)}`);
}

export function auditConfig(window: AuditWindow, filter: Record<string, string | undefined> = {}) {
  return request<Record<string, any>[]>(`/v1/admin/audit/config?${toQuery(window, filter)}`);
}

/** 「谁在何时查了审计」——审计读本身也留痕（§20.4）。 */
export function auditReads(window: AuditWindow, filter: Record<string, string | undefined> = {}) {
  return request<Record<string, any>[]>(`/v1/admin/audit/reads?${toQuery(window, filter)}`);
}

export function auditTrace(window: AuditWindow, filter: Record<string, string | undefined> = {}) {
  return request<Record<string, any>>(`/v1/admin/audit/trace?${toQuery(window, filter)}`);
}

export function auditOverview(window: AuditWindow) {
  return request<Record<string, any>>(`/v1/admin/audit/overview?${toQuery(window)}`);
}

// ---------- 模型供应商（ADR-14） ----------

/**
 * 供应商配置的**对外视图**：注意这里**没有 apiKey 字段**——
 * 服务端任何一条路径都不回文明文，只给 `keyHint`（§20.1.6）。
 * 前端因此拿不到「能拿去调模型」的字符串，也就不可能把它漏进浏览器存储或前端日志。
 */
export interface LlmProvider {
  providerId: string;
  adapter: string;
  baseUrl: string;
  model: string;
  keyHint: string;
  enabled: boolean;
}

/** 适配器目录：界面用它填下拉框与默认端点（含 DeepSeek 的默认值）。 */
export interface LlmAdapterInfo {
  id: string;
  defaultBaseUrl: string | null;
  defaultModel: string | null;
}

/** 写入体：`apiKey` 留空（null/undefined）= **密钥不变**，只改端点、模型或开关。 */
export interface LlmProviderInput {
  providerId: string;
  adapter: string;
  baseUrl: string;
  model: string;
  apiKey?: string | null;
  enabled: boolean;
}

export function listLlmProviders(): Promise<LlmProvider[]> {
  return request("/v1/admin/llm-provider");
}

export function listLlmAdapters(): Promise<LlmAdapterInfo[]> {
  return request("/v1/admin/llm-provider/adapters");
}

export function upsertLlmProvider(provider: LlmProviderInput): Promise<LlmProvider> {
  return request("/v1/admin/llm-provider", { method: "PUT", body: provider });
}

export function setLlmProviderEnabled(providerId: string, enabled: boolean): Promise<LlmProvider> {
  return request(`/v1/admin/llm-provider/${encodeURIComponent(providerId)}/enabled?enabled=${enabled}`, {
    method: "PUT"
  });
}

export function deleteLlmProvider(providerId: string): Promise<{ deleted: boolean }> {
  return request(`/v1/admin/llm-provider/${encodeURIComponent(providerId)}`, { method: "DELETE" });
}
