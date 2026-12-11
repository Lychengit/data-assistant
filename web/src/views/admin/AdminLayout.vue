<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { ArrowLeft, ChartNoAxesCombined, ChevronRight, LogOut, Menu, X } from "lucide-vue-next";
import { adminGroups } from "@/lib/adminNavigation";
import { auth, logout } from "@/stores/auth";
import "./admin.css";

const route = useRoute();
const router = useRouter();
const expanded = ref(false);
const account = computed(() => auth.displayName || auth.userId || "管理员");
const group = computed(() => adminGroups.find(({ pages }) => pages.some((page) => page.name === route.name)));
const page = computed(() => group.value?.pages.find((item) => item.name === route.name));

watch(() => route.name, () => {
  expanded.value = false;
  window.scrollTo(0, 0);
});

async function signOut(): Promise<void> {
  await logout();
  await router.push({ name: "login" });
}
</script>

<template>
  <div class="admin-shell">
    <header class="admin-topbar">
      <button class="admin-mobile-nav" type="button" aria-controls="admin-sidebar" :aria-expanded="expanded"
        :aria-label="expanded ? '关闭管理导航' : '打开管理导航'" @click="expanded = !expanded">
        <X v-if="expanded" :size="19" /><Menu v-else :size="19" />
      </button>
      <div class="admin-location">
        <span class="admin-group-label">{{ group?.label }}</span><ChevronRight :size="14" class="admin-group-label" />
        <strong>{{ page?.label }}</strong>
      </div>
      <RouterLink class="admin-back" :to="{ name: 'chat' }"><ArrowLeft :size="16" /> 返回对话</RouterLink>
    </header>

    <aside id="admin-sidebar" class="admin-sidebar" :class="{ 'is-expanded': expanded }" @keydown.esc="expanded = false">
      <RouterLink class="admin-brand" to="/admin" @click="expanded = false">
        <span class="admin-brand-icon"><ChartNoAxesCombined :size="20" /></span>
        <span><strong>数据助手</strong><small>管理后台</small></span>
      </RouterLink>
      <nav aria-label="管理导航">
        <section v-for="section in adminGroups" :key="section.label" class="admin-nav-group" :aria-label="section.label">
          <div>{{ section.label }}</div>
          <RouterLink v-for="entry in section.pages" :key="entry.name" :to="{ name: entry.name }" @click="expanded = false">
            <component :is="entry.icon" :size="17" aria-hidden="true" /> {{ entry.label }}
          </RouterLink>
        </section>
      </nav>
      <div class="admin-account">
        <span class="admin-avatar" aria-hidden="true">{{ Array.from(account)[0] }}</span>
        <span :title="account">{{ account }}</span>
        <button type="button" title="退出登录" aria-label="退出登录" @click="signOut"><LogOut :size="17" /></button>
      </div>
    </aside>

    <main class="admin-main"><RouterView /></main>
  </div>
</template>
