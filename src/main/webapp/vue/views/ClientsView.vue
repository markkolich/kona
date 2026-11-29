<script setup>
import { api } from '../api.js';
import { PAGE_REFRESH_MILLIS, usePoll } from '../poll.js';
import ChartAxis from '../components/ChartAxis.vue';
import DayChart from '../components/DayChart.vue';
import PageState from '../components/PageState.vue';

// Every client Kona has answered since it started, busiest first, each with its last 24 hours as
// the overview's chart draws them: answered here, by upstream, and blocked.
const { data: view, error } = usePoll(api.clients, PAGE_REFRESH_MILLIS);
</script>

<template>
  <h1>Clients</h1>
  <p class="sub">Every device asking Kona, busiest in the last 24 hours first: <span class="here-key">answered here</span>, <span class="upstream-key">by upstream</span>, <span class="blocked-key">blocked</span>.</p>
  <PageState :data="view" :error="error">
    <div v-for="c in view.clients" :key="c.address" class="client-row">
      <div class="total-head">
        <router-link class="client-name" :to="{ name: 'client', params: { address: c.address } }">{{ c.name || c.address }}</router-link>
        <span v-if="c.name" class="muted small">{{ c.address }}</span>
        <span class="totals">{{ c.queries }} queries · {{ c.blockedShare }} blocked · <span :title="c.lastSeen">{{ c.ago }}</span></span>
      </div>
      <DayChart :day="c.day" size="row" />
    </div>
    <ChartAxis v-if="view.clients.length" />
    <p v-else class="muted">No queries yet.</p>
    <p class="note">{{ view.note }}</p>
  </PageState>
</template>
