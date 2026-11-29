<script setup>
import { computed, ref } from 'vue';
import { api, links } from '../api.js';
import { LIVE_QUERIES_MILLIS, usePoll } from '../poll.js';
import QueriesTable from '../components/QueriesTable.vue';

// Every query as it arrives: each poll asks for those after the newest one seen, and the table
// keeps the latest MAX_ROWS. Paused, nothing new is fetched; resumed, it catches up (up to 200).
const MAX_ROWS = 500;
const BATCH = 200;

const rows = ref([]);
const paused = ref(false);
const loaded = ref(false);
const filter = ref('');
const outcome = ref('all');
let after = 0;

const load = async () => {
  if (paused.value) {
    return true;
  }
  const page = await api.queries(after, BATCH);
  after = page.newest;
  if (page.queries.length) {
    rows.value = [...page.queries.reverse(), ...rows.value].slice(0, MAX_ROWS);
  }
  loaded.value = true;
  return true;
};
const { error } = usePoll(load, LIVE_QUERIES_MILLIS);

const outcomes = [
  { id: 'all', label: 'All' },
  { id: 'forwarded', label: 'Forwarded' },
  { id: 'cached', label: 'Cached' },
  { id: 'hosts', label: 'Hosts file' },
  { id: 'blocked', label: 'Blocked' },
  { id: 'local', label: 'Not sent upstream' },
  { id: 'failed', label: 'Failed or refused' },
];

const matches = (q) => {
  switch (outcome.value) {
    case 'all': return true;
    case 'blocked': return q.outcome === 'blocked' || q.outcome === 'blocked-upstream';
    case 'failed': return q.outcome === 'failed' || q.outcome === 'refused' || q.outcome === 'rebind';
    default: return q.outcome === outcome.value;
  }
};

const shown = computed(() => {
  const text = filter.value.trim().toLowerCase();
  return rows.value.filter((q) => matches(q) && (!text || q.name.includes(text) || q.client.includes(text)
    || (q.clientName && q.clientName.toLowerCase().includes(text)) || q.answers.some((a) => a.toLowerCase().includes(text))));
});
</script>

<template>
  <h1>Queries</h1>
  <p class="sub">Every query, as it arrives, newest first. JSON: <a :href="links.api('/queries')">api/v1/queries</a></p>
  <div class="controls">
    <button type="button" class="button" @click="paused = !paused">{{ paused ? '▶ Resume' : '⏸ Pause' }}</button>
    <span v-if="!paused" class="muted"><span class="live-dot"></span>live</span>
    <span v-else class="muted">paused</span>
    <input v-model="filter" class="search" type="search" placeholder="Filter by name, client or answer" aria-label="Filter">
    <select v-model="outcome" aria-label="Outcome">
      <option v-for="o in outcomes" :key="o.id" :value="o.id">{{ o.label }}</option>
    </select>
  </div>
  <p v-if="error" class="note warn">Couldn't refresh: {{ error.message }}.</p>
  <p v-if="!loaded && !error" class="muted loading">Loading…</p>
  <template v-if="loaded">
    <QueriesTable :queries="shown" :empty="rows.length ? 'No queries match.' : 'No queries yet.'" />
    <p class="note">Showing {{ shown.length }} of the latest {{ rows.length }}; the page keeps at most {{ MAX_ROWS }}.</p>
  </template>
</template>
