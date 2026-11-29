<script setup>
// How a query was answered, as a pill coloured by outcome (style.css: .o-hosts, .o-blocked, ...).
defineProps({
  outcome: { type: String, required: true },
  label: { type: String, required: true },
  detail: { type: String, default: null },
});
</script>

<template>
  <span class="pill outcome" :class="`o-${outcome}`" :title="detail || null">{{ label }}</span>
</template>
