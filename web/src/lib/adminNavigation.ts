import { BookOpen, Boxes, ChartNoAxesCombined, ClipboardList, Cpu, Plug, ShieldCheck } from "lucide-vue-next";

export const adminGroups = [
  { label: "资料与口径", pages: [
    { name: "admin-knowledge", label: "知识库", icon: BookOpen },
    { name: "admin-metric", label: "口径字典", icon: ChartNoAxesCombined }
  ] },
  { label: "Agent 与权限", pages: [
    { name: "admin-skill", label: "技能管理", icon: Boxes },
    { name: "admin-role-grant", label: "角色授权", icon: ShieldCheck },
    { name: "admin-api", label: "业务接口", icon: Plug }
  ] },
  { label: "系统运维", pages: [
    { name: "admin-llm", label: "模型供应商", icon: Cpu },
    { name: "admin-audit", label: "审计与监控", icon: ClipboardList }
  ] }
];
