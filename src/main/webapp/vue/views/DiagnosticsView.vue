<script setup>
import { api } from '../api.js';
import { PAGE_REFRESH_MILLIS, usePoll } from '../poll.js';
import { computed } from 'vue';
import PageState from '../components/PageState.vue';

const { data: view, error } = usePoll(api.diagnostics, PAGE_REFRESH_MILLIS);
// Over TLS there's no truncation to ask again over TCP, but there are connections.
const tls = computed(() => !!view.value && view.value.upstreams.some((u) => u.connections !== null));
</script>

<template>
  <h1>Diagnostics</h1>
  <p class="sub">Counts since server started.</p>
  <PageState :data="view" :error="error">
    <h2>Upstream servers</h2>
    <div class="scroll">
      <table>
        <thead><tr><th>Server</th><th class="num">Asked</th><th class="num">Answer used</th><th class="num">Errors</th><th class="num">Timeouts</th><th class="num">Rejected</th><th v-if="tls" class="num">TLS connections</th><th v-else class="num">Over TCP</th><th class="num">Round trip</th></tr></thead>
        <tbody>
          <tr v-for="u in view.upstreams" :key="u.server">
            <td><code>{{ u.server }}</code></td><td class="num">{{ u.sent }}</td><td class="num">{{ u.won }}</td><td class="num">{{ u.errors }}</td><td class="num">{{ u.timeouts }}</td><td class="num">{{ u.rejected }}</td><td v-if="tls" class="num">{{ u.connections }}</td><td v-else class="num">{{ u.tcp }}</td><td class="num">{{ u.rtt }}</td>
          </tr>
        </tbody>
      </table>
    </div>
    <p class="note">Every question goes to every server; the first good answer is used, and the others are still waited for, to time them: a timeout is a question a server didn't answer in time, even when another's answer was used. Rejected answers came from the wrong place or didn't match the question.<template v-if="tls"> Every server is asked over TLS, on one connection kept open; a failed connection (a certificate that isn't right, say) fails what was waiting on it.</template></p>
    <div class="grid">
      <div>
        <h3>Server</h3>
        <table><tr v-for="r in view.server" :key="r.label"><td class="label">{{ r.label }}</td><td>{{ r.value }}</td></tr></table>
      </div>
      <div>
        <h3>Queries</h3>
        <table><tr v-for="r in view.counters" :key="r.label"><td class="label">{{ r.label }}</td><td>{{ r.value }}</td></tr></table>
        <h3>Cache</h3>
        <table><tr v-for="r in view.cache" :key="r.label"><td class="label">{{ r.label }}</td><td>{{ r.value }}</td></tr></table>
      </div>
    </div>
  </PageState>
</template>
