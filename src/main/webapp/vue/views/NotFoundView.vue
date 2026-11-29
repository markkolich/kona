<script setup>
import { inject, onMounted } from 'vue';

// Nothing here to refresh: clear the footer's refresh note the previous page left.
const refresh = inject('refresh');
onMounted(() => {
  refresh.intervalMillis = 0;
  refresh.updatedAt = null;
});
</script>

<template>
  <h1>Not found</h1>
  <p class="sub">There's no page here. <router-link :to="{ name: 'overview' }">Overview</router-link></p>
</template>
