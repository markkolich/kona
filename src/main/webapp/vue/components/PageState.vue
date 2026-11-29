<script setup>
// What a page shows before its first load, or when loading it failed; once a page has its record,
// a failed refresh only shows a note, above the last record it had.
defineProps({
  data: { type: Object, default: null },
  error: { type: Object, default: null },
});
</script>

<template>
  <p v-if="error && data" class="note warn">Couldn't refresh: {{ error.message }}. Showing what was last loaded.</p>
  <slot v-if="data" />
  <div v-else-if="error" class="warnings"><p>⚠️ {{ error.message }}</p></div>
  <p v-else class="muted loading">Loading…</p>
</template>
