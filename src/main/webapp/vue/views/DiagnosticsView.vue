<script setup>
import { api, links } from '../api.js';
import { PAGE_REFRESH_MILLIS, usePoll } from '../poll.js';
import PageState from '../components/PageState.vue';

const { data: view, error } = usePoll(api.diagnostics, PAGE_REFRESH_MILLIS);
</script>

<template>
  <h1>Diagnostics</h1>
  <p class="sub">Counts since Kona started, in memory only. JSON: <a :href="links.api('/diagnostics')">api/v1/diagnostics</a></p>
  <PageState :data="view" :error="error">
    <h2>Upstream servers</h2>
    <div class="scroll">
      <table>
        <thead><tr><th>Server</th><th class="num">Asked</th><th class="num">Answer used</th><th class="num">Errors</th><th class="num">Timeouts</th><th class="num">Rejected</th><th class="num">Over TCP</th><th class="num">Round trip</th></tr></thead>
        <tbody>
          <tr v-for="u in view.upstreams" :key="u.server">
            <td><code>{{ u.server }}</code></td><td class="num">{{ u.sent }}</td><td class="num">{{ u.won }}</td><td class="num">{{ u.errors }}</td><td class="num">{{ u.timeouts }}</td><td class="num">{{ u.rejected }}</td><td class="num">{{ u.tcp }}</td><td class="num">{{ u.rtt }}</td>
          </tr>
        </tbody>
      </table>
    </div>
    <p class="note">Every question goes to every server; the first good answer is used. Rejected answers came from the wrong place or didn't match the question.</p>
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
