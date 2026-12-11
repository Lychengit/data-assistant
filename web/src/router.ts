import { createRouter, createWebHistory } from "vue-router";
import { isAdmin, isLoggedIn } from "@/stores/auth";

/**
 * 路由（§14-11 / §18.4.6）：登录页 + 对话页 + 管理页（M2–M6）。
 *
 * 这里的角色判断**只是界面收敛**（不显示进不去的入口），真正的准入一律由服务端判定（§20.4）——
 * 前端守卫被绕过也不影响安全。
 */
export const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: "/login",
      name: "login",
      component: () => import("@/views/LoginView.vue"),
      meta: { public: true, title: "登录" }
    },
    { path: "/", name: "chat", component: () => import("@/views/ChatView.vue"), meta: { title: "对话" } },
    { path: "/my-plans", name: "my-plans", component: () => import("@/views/MyPlansView.vue"), meta: { title: "我的定时任务" } },
    { path: "/sources/:id", name: "knowledge-source", component: () => import("@/views/KnowledgeSourceView.vue"), meta: { title: "原文件" } },
    {
      path: "/admin",
      component: () => import("@/views/admin/AdminLayout.vue"),
      meta: { admin: true },
      children: [
        { path: "", redirect: { name: "admin-knowledge" } },
        { path: "knowledge", name: "admin-knowledge", component: () => import("@/views/admin/KnowledgeView.vue") },
        { path: "role-grant", name: "admin-role-grant", component: () => import("@/views/admin/RoleGrantView.vue") },
        { path: "role-api", redirect: { name: "admin-role-grant" } },
        { path: "skill", name: "admin-skill", component: () => import("@/views/admin/SkillView.vue") },
        { path: "api", name: "admin-api", component: () => import("@/views/admin/ApiView.vue") },
        { path: "metric", name: "admin-metric", component: () => import("@/views/admin/MetricView.vue") },
        { path: "audit", name: "admin-audit", component: () => import("@/views/admin/AuditView.vue") },
        { path: "llm", name: "admin-llm", component: () => import("@/views/admin/LlmView.vue") }
      ]
    },
    { path: "/:pathMatch(.*)*", redirect: "/" }
  ]
});

router.beforeEach((to) => {
  if (to.meta.public) {
    return true;
  }
  if (!isLoggedIn.value) {
    return { name: "login", query: { next: to.fullPath } };
  }
  if (to.meta.admin && !isAdmin.value) {
    return { name: "chat" };
  }
  return true;
});
