import { request } from "@/api/http";

/** 功能权限由服务端按当前有效角色计算，每次会话切换都重新核实。 */
export type FeatureCode = "USER_MEMORY" | "PERSONAL_SKILL" | "SCHEDULED_TASK";
export interface PersonalState {
  features: FeatureCode[];
  memoryEnabled: boolean;
  autoLearn: boolean;
  temporary: boolean;
  usedSkill?: { skillCode: string; name: string } | null;
}

export type PersonalKind = "preference" | "work" | "suggestion" | "skill";
export interface PersonalSource { sessionId: string; turnId: string }
export interface PersonalItem {
  id: string;
  kind: PersonalKind;
  title: string;
  content: string;
  scope: string;
  enabled: boolean;
  pinned: boolean;
  revision: number;
  updatedAt: string;
  sources: PersonalSource[];
  skillCode?: string;
  description?: string;
  whenToUse?: string[];
  whenNotToUse?: string[];
  examples?: string[];
  endpointCodes?: string[];
}

const base = "/v1/agent/personal";

export function personalState(sessionId: string | null, signal?: AbortSignal): Promise<PersonalState> {
  const query = sessionId ? `?${new URLSearchParams({ sessionId })}` : "";
  return request(`${base}/state${query}`, { signal });
}

export function updateMemorySettings(memoryEnabled: boolean, autoLearn: boolean): Promise<void> {
  return request(`${base}/settings`, { method: "PUT", body: { memoryEnabled, autoLearn } });
}

export function setTemporary(sessionId: string, temporary: boolean): Promise<void> {
  return request(`${base}/temporary`, { method: "PUT", body: { sessionId, temporary } });
}

export function personalItems(kind: PersonalKind, q: string, offset: number, signal: AbortSignal) {
  const query = new URLSearchParams({ kind, offset: String(offset), limit: "30" });
  if (q.trim()) query.set("q", q.trim());
  return request<{ items: PersonalItem[]; hasMore: boolean }>(`${base}/items?${query}`, { signal });
}

/** 使用读到的修订号提交。并发变化时交给用户重新读取，禁止用过期内容重试覆盖。 */
export function updateItem(item: PersonalItem): Promise<void> {
  return request(`${base}/items/${encodeURIComponent(item.id)}`, { method: "PUT", body: item });
}

export function removeItem(item: PersonalItem): Promise<void> {
  return request(`${base}/items/${encodeURIComponent(item.id)}?revision=${item.revision}`, { method: "DELETE" });
}

export function acceptPreference(item: PersonalItem): Promise<void> {
  return request(`${base}/items/${encodeURIComponent(item.id)}/accept?revision=${item.revision}`, { method: "POST" });
}

export function clearPersonalData(kind: "memories" | "skills"): Promise<void> {
  return request(`${base}/${kind}`, { method: "DELETE" });
}
