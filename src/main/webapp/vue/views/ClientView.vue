<script setup>
import { computed } from 'vue';
import { useRoute } from 'vue-router';
import { api } from '../api.js';
import { PAGE_REFRESH_MILLIS, usePoll } from '../poll.js';
import ChartAxis from '../components/ChartAxis.vue';
import DayChart from '../components/DayChart.vue';
import PageState from '../components/PageState.vue';
import QueriesTable from '../components/QueriesTable.vue';

// One client: its numbers, its last 24 hours, its latest queries and the names it asks most. The
// router remounts this view for each client (App.vue keys it by path), so the address is fixed.
const address = useRoute().params.address;

const { data: view, error } = usePoll(() => api.client(address), PAGE_REFRESH_MILLIS);
const missing = computed(() => error.value && error.value.status === 404);
</script>

<template>
  <p class="crumbs"><router-link :to="{ name: 'clients' }">← Clients</router-link></p>
  <h1>{{ (view && view.name) || address }}</h1>
  <p v-if="view && view.name" class="sub">{{ address }}</p>
  <p v-if="missing" class="muted">Kona hasn't had a query from {{ address }} since it started.</p>
  <PageState v-else :data="view" :error="error">
    <div class="tiles">
      <div v-for="t in view.tiles" :key="t.label" class="tile">
        <div class="tile-label">{{ t.label }}</div>
        <div class="tile-value">{{ t.value }} <span class="tile-unit">{{ t.unit }}</span></div>
        <div class="tile-detail">{{ t.detail }}</div>
      </div>
    </div>
    <div class="day">
      <div class="total-head">
        <strong>Its queries</strong><span class="muted">last 24 hours</span>
        <span class="totals"><span class="here-key">{{ view.day.totalHere }} here</span> · <span class="upstream-key">{{ view.day.totalUpstream }} upstream</span> · <span class="blocked-key">{{ view.day.totalBlocked }} blocked</span></span>
      </div>
      <DayChart :day="view.day" />
      <ChartAxis />
    </div>
    <h2>Latest queries</h2>
    <QueriesTable :queries="view.recent" :client="false" empty="None left in the query log." />
    <div class="grid tops">
      <div>
        <h3>Names asked most</h3>
        <ol class="top"><li v-for="t in view.topNames" :key="t.name"><span class="top-name">{{ t.name }}</span><span class="muted">{{ t.count }} · {{ t.share }}</span></li></ol>
      </div>
      <div>
        <h3>Blocked most</h3>
        <ol class="top"><li v-for="t in view.topBlocked" :key="t.name"><span class="top-name">{{ t.name }}</span><span class="muted">{{ t.count }} · {{ t.share }}</span></li></ol>
        <p v-if="!view.topBlocked.length" class="muted">Nothing blocked.</p>
      </div>
    </div>
    <p class="note">The latest queries and top lists cover {{ view.window }}.</p>
  </PageState>
</template>
