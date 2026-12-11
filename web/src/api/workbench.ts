import { request } from "@/api/http";
import type { SkillDraftInput } from "@/api/admin";

export interface EndpointMetadata {
  endpointCode: string;
  name: string;
  summary: string | null;
  write: boolean;
  confirmation: string;
  paramSchema?: unknown;
  requiredSkillCode?: string;
}

export type DraftPreview = Omit<SkillDraftInput, "endpointCodes" | "revision"> & { questions: string[] };

export async function endpointMetadata(codes: string[]): Promise<Record<string, EndpointMetadata>> {
  const rows: EndpointMetadata[] = [];
  for (let start = 0; start < codes.length; start += 100) {
    rows.push(...await request<EndpointMetadata[]>("/v1/agent/workbench/endpoint-metadata", {
      method: "POST", body: { codes: codes.slice(start, start + 100) },
    }));
  }
  return Object.fromEntries(rows.map(row => [row.endpointCode, row]));
}

export function previewSkill(input: { requirement: string; endpointCodes: string[]; fields: string[]; existing: Record<string, string> }, signal: AbortSignal): Promise<DraftPreview> {
  return request("/v1/agent/workbench/draft-preview", { method: "POST", body: input, signal });
}

export function testModel(providerId: string): Promise<{ requestId: string; latencyMs: number }> {
  return request(`/v1/agent/workbench/model-probe/${encodeURIComponent(providerId)}`, { method: "POST" });
}

export function testUnsavedModel(input: { adapter: string; baseUrl: string; model: string; apiKey: string }): Promise<{ requestId: string; latencyMs: number }> {
  return request("/v1/agent/workbench/model-probe", { method: "POST", body: input });
}

export function currentCapabilities(): Promise<{ skills: string[]; endpoints: EndpointMetadata[] }> {
  return request("/v1/agent/workbench/capabilities");
}
