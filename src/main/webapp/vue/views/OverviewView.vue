<script setup>
import { api, links } from '../api.js';
import { OVERVIEW_REFRESH_MILLIS, usePoll } from '../poll.js';
import PageState from '../components/PageState.vue';
import LiveRate from '../components/LiveRate.vue';
import QueriesTable from '../components/QueriesTable.vue';

const { data: view, error } = usePoll(api.overview, OVERVIEW_REFRESH_MILLIS);
</script>

<template>
  <h1>Overview</h1>
  <p class="sub">What Kona is answering, and how. JSON: <a :href="links.api('/overview')">api/v1/overview</a></p>
  <PageState :data="view" :error="error">
    <div v-if="view.warnings.length" class="warnings"><p v-for="w in view.warnings" :key="w">⚠️ {{ w }}</p></div>
    <div class="tiles">
      <div v-for="t in view.tiles" :key="t.label" class="tile">
        <div class="tile-label">{{ t.label }}</div>
        <div class="tile-value">{{ t.value }} <span class="tile-unit">{{ t.unit }}</span></div>
        <div class="tile-detail">{{ t.detail }}</div>
      </div>
    </div>
    <LiveRate />
    <h2>Latest queries <router-link class="more" :to="{ name: 'queries' }">All, live →</router-link></h2>
    <QueriesTable :queries="view.recent" />
    <div class="grid tops">
      <div>
        <h3>Names asked most</h3>
        <ol class="top"><li v-for="t in view.topNames" :key="t.name"><span class="top-name">{{ t.name }}</span><span class="muted">{{ t.count }} · {{ t.share }}</span></li></ol>
      </div>
      <div>
        <h3>Blocked most</h3>
        <ol class="top"><li v-for="t in view.topBlocked" :key="t.name"><span class="top-name">{{ t.name }}</span><span class="muted">{{ t.count }} · {{ t.share }}</span></li></ol>
        <p v-if="!view.topBlocked.length" class="muted">Nothing blocked yet.</p>
      </div>
      <div>
        <h3>Clients asking most</h3>
        <ol class="top"><li v-for="t in view.topClients" :key="t.name"><span class="top-name">{{ t.label || t.name }}<span v-if="t.label" class="muted small top-address">{{ t.name }}</span></span><span class="muted">{{ t.count }} · {{ t.share }}</span></li></ol>
      </div>
    </div>
    <p class="note">Top lists cover {{ view.window }}, kept in memory since Kona started.</p>
  </PageState>
</template>
