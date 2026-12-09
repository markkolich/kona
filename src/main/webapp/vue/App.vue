<script setup>
import { computed, provide, reactive } from 'vue';
import { useRoute } from 'vue-router';

const props = defineProps({ settings: { type: Object, required: true } });
provide('settings', props.settings);

// Each page's poller (poll.js) says when it last loaded, and how often it reloads.
const refresh = reactive({ updatedAt: null, intervalMillis: 0 });
provide('refresh', refresh);

const route = useRoute();

const sections = [
  { section: 'overview', label: 'Overview', to: { name: 'overview' } },
  { section: 'queries', label: 'Queries', to: { name: 'queries' } },
  { section: 'clients', label: 'Clients', to: { name: 'clients' } },
  { section: 'cache', label: 'Cache', to: { name: 'cache' } },
  { section: 'hosts', label: 'Hosts file', to: { name: 'hosts' } },
  { section: 'config', label: 'Configuration', to: { name: 'config' } },
  { section: 'diagnostics', label: 'Diagnostics', to: { name: 'diagnostics' } },
];

const updated = computed(() => refresh.updatedAt && refresh.updatedAt.toLocaleTimeString([], { hour12: false }));
</script>

<template>
  <header>
    <div class="bar">
      <router-link class="brand" :to="{ name: 'overview' }">🌺 Kona DNS</router-link>
      <nav>
        <router-link v-for="s in sections" :key="s.section" :to="s.to" :class="{ active: route.meta.section === s.section }">{{ s.label }}</router-link>
      </nav>
    </div>
  </header>
  <main>
    <router-view :key="route.fullPath" />
  </main>
  <footer>
    <p>Kona {{ settings.version }} ({{ settings.buildNumber }})<template v-if="updated"> &middot; {{ updated }}</template><template v-if="refresh.intervalMillis > 0">, refreshes every {{ refresh.intervalMillis / 1000 }}s</template></p>
    <p>Crafted with ❤️ by <a href="https://mark.koli.ch/" target="_blank" rel="noopener noreferrer">Mark S. Kolich</a>.</p>
    <p>Kona is free &amp; open-source on <a href="https://github.com/markkolich/kona" target="_blank" rel="noopener noreferrer">GitHub</a>.</p>
  </footer>
</template>
