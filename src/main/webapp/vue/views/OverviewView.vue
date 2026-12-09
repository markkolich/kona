<script setup>
import { api } from '../api.js';
import { OVERVIEW_REFRESH_MILLIS, usePoll } from '../poll.js';
import PageState from '../components/PageState.vue';
import LiveRate from '../components/LiveRate.vue';
import DayChart from '../components/DayChart.vue';
import CacheChart from '../components/CacheChart.vue';
import UpstreamChart from '../components/UpstreamChart.vue';
import ChartAxis from '../components/ChartAxis.vue';
import QueriesTable from '../components/QueriesTable.vue';

const { data: view, error } = usePoll(api.overview, OVERVIEW_REFRESH_MILLIS);
</script>

<template>
  <h1>Overview</h1>
  <PageState :data="view" :error="error">
    <p class="sub">Up {{ view.uptime }} &middot; build {{ view.build }}</p>
    <div v-if="view.warnings.length" class="warnings"><p v-for="w in view.warnings" :key="w">⚠️ {{ w }}</p></div>
    <div class="tiles">
      <div v-for="t in view.tiles" :key="t.label" class="tile">
        <div class="tile-label">{{ t.label }}</div>
        <div class="tile-value">{{ t.value }} <span class="tile-unit">{{ t.unit }}</span></div>
        <div class="tile-detail">{{ t.detail }}</div>
      </div>
    </div>
    <LiveRate />
    <div class="day">
      <div class="total-head">
        <strong>All queries</strong><span class="muted">last 24 hours</span>
        <span class="totals"><span class="here-key">{{ view.day.totalHere }} here</span> · <span class="upstream-key">{{ view.day.totalUpstream }} upstream</span> · <span class="blocked-key">{{ view.day.totalBlocked }} blocked</span><template v-if="view.day.typicalLatency"> · <span class="latency-key" title="Upstream's median round trip, the dashed line">upstream {{ view.day.typicalLatency }}</span></template></span>
      </div>
      <DayChart :day="view.day" />
      <ChartAxis />
    </div>
    <div class="day">
      <div class="total-head">
        <strong>Answered here</strong>
        <span class="totals"><span class="cached-key">cache {{ view.cache.day }}</span> · <span class="hosts-key">hosts file {{ view.cache.hostsDay }}</span> over 24 hours (<span class="cached-key">{{ view.cache.lastHour }}</span> · <span class="hosts-key">{{ view.cache.hostsLastHour }}</span> last hour)</span>
      </div>
      <CacheChart :cache="view.cache" />
      <ChartAxis />
    </div>
    <div class="day">
      <div class="total-head">
        <strong>Upstream median response time</strong>
        <span class="totals"><template v-for="(s, i) in view.upstreams.servers" :key="s.server"><template v-if="i"> · </template><span :class="`${s.name}-key`" :title="`${s.answered} answered, ${s.failed} failed in 24 hours`">{{ s.server }} {{ s.typical }}<template v-if="s.failed !== '0'">, {{ s.failed }} failed</template></span></template></span>
      </div>
      <UpstreamChart :upstreams="view.upstreams" />
      <ChartAxis />
    </div>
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
        <ol class="top"><li v-for="t in view.topClients" :key="t.name"><span class="top-name"><router-link :to="{ name: 'client', params: { address: t.name } }">{{ t.label || t.name }}</router-link><span v-if="t.label" class="muted small top-address">{{ t.name }}</span></span><span class="muted">{{ t.count }} · {{ t.share }}</span></li></ol>
      </div>
    </div>
    <p class="note">Top lists cover {{ view.window }}.</p>
  </PageState>
</template>
