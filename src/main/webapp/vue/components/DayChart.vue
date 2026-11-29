<script setup>
// The last 24 hours' queries: answered here, by upstream, and blocked, as the live chart counts
// them, and on the overview upstream's median round trip as a dashed line on its own scale. The
// server draws the lines (View.Day) for the chart size it names (View.Chart); this only scales
// them to the page's width, as Espresso's TrafficChart does. size="row" draws a client's row.
defineProps({
  day: { type: Object, required: true },
  size: { type: String, default: '' },
});
</script>

<template>
  <svg :class="['chart', size]" :viewBox="`0 0 ${day.chart.width} ${day.chart.height}`" preserveAspectRatio="none" role="img" :aria-label="day.summary">
    <title>{{ day.summary }}</title>
    <polyline class="blocked" :points="day.blocked" />
    <polyline class="upstream" :points="day.upstream" />
    <polyline class="here" :points="day.here" />
    <path v-if="day.latency" class="latency" :d="day.latency" />
  </svg>
</template>
