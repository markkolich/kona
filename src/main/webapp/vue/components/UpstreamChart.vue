<script setup>
// Each upstream server's median response time over the last 24 hours, all on one scale, each in
// its own color (server-0, ...), with a dot at the foot for each quarter hour it failed a question
// in. The server draws the lines (View.UpstreamsDay); this only scales them to the page's width.
defineProps({
  upstreams: { type: Object, required: true },
});
</script>

<template>
  <svg class="chart" :viewBox="`0 0 ${upstreams.chart.width} ${upstreams.chart.height}`" preserveAspectRatio="none" role="img" :aria-label="upstreams.summary">
    <title>{{ upstreams.summary }}</title>
    <template v-for="s in upstreams.servers" :key="s.server">
      <path v-if="s.line" :class="['server', s.name]" :d="s.line" />
      <path v-if="s.failures" :class="['failures', s.name]" :d="s.failures" />
    </template>
  </svg>
</template>
