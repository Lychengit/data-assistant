<script setup lang="ts">
import { useRoute, useRouter } from "vue-router";
import { adminLinks } from "@/lib/adminNavigation";
import { auth, isAdmin, isLoggedIn, logout } from "@/stores/auth";

const route = useRoute();
const router = useRouter();

async function signOut(): Promise<void> {
  await logout();
  await router.push({ name: "login" });
}
</script>

<template>
  <header v-if="isLoggedIn && route.name !== 'chat'" class="topbar">
    <div class="row">
      <strong>数据助手</strong>
      <nav class="row">
        <RouterLink to="/">对话</RouterLink>
        <template v-if="isAdmin">
          <RouterLink v-for="link in adminLinks" :key="link.to" :to="link.to">{{ link.label }}</RouterLink>
        </template>
      </nav>
    </div>
    <div class="row">
      <span class="muted">{{ auth.displayName }}（{{ auth.roles.join(" / ") || "无角色" }}）</span>
      <button @click="signOut">登出</button>
    </div>
  </header>
  <main :class="route.name === 'chat' ? 'chat-page' : route.meta.public ? '' : 'page'">
    <RouterView />
  </main>
</template>

<style scoped>
.chat-page {
  height: 100%;
}

.topbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  padding: 10px 20px;
  background: #fff;
  border-bottom: 1px solid var(--line);
  position: sticky;
  top: 0;
  z-index: 10;
}

nav a {
  padding: 4px 8px;
  border-radius: 6px;
  color: var(--muted);
}

nav a.router-link-active {
  background: var(--brand-soft);
  color: var(--brand);
}
</style>
