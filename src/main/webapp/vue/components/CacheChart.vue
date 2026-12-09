<script setup>
// The overview's shares of queries answered from the cache and from the hosts file rather than by
// upstream, over the last 24 hours: 0 at the foot, 100% at the top, with faint lines at 50% and 100%.
// The server draws the lines (View.CacheDay) for the chart size it names; this only scales them to
// the page's width.
defineProps({
  cache: { type: Object, required: true },
});
</script>

<template>
  <svg class="chart" :viewBox="`0 0 ${cache.chart.width} ${cache.chart.height}`" preserveAspectRatio="none" role="img" :aria-label="cache.summary">
    <title>{{ cache.summary }}</title>
    <line class="grid" x1="0" :x2="cache.chart.width" y1="1" y2="1" />
    <line class="grid" x1="0" :x2="cache.chart.width" :y1="cache.chart.height / 2" :y2="cache.chart.height / 2" />
    <path v-if="cache.hostsLine" class="share hosts" :d="cache.hostsLine" />
    <path v-if="cache.line" class="share" :d="cache.line" />
  </svg>
</template>
