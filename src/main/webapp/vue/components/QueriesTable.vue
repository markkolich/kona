<script setup>
import OutcomePill from './OutcomePill.vue';

// Queries, newest first: when, who asked, what, how Kona answered, with what, and how fast. A
// client with a name in the hosts file shows it, its address underneath.
defineProps({
  queries: { type: Array, required: true },
  empty: { type: String, default: 'No queries yet.' },
});
</script>

<template>
  <div class="scroll">
    <table class="queries">
      <thead>
        <tr><th>Time</th><th>Client</th><th>Name</th><th>Answer</th><th class="num">Took</th></tr>
      </thead>
      <tbody>
        <tr v-for="q in queries" :key="q.seq">
          <td class="time"><code>{{ q.time }}</code></td>
          <td class="client">
            <template v-if="q.clientName">{{ q.clientName }}<br><span class="muted small">{{ q.client }}</span></template>
            <template v-else>{{ q.client }}</template>
          </td>
          <td class="qname">
            <strong>{{ q.name }}</strong> <span class="pill type">{{ q.type }}</span><span v-if="q.transport === 'TCP'" class="pill type">TCP</span>
          </td>
          <td class="answer">
            <OutcomePill :outcome="q.outcome" :label="q.outcomeLabel" :detail="q.detail" />
            <span v-if="q.rcode !== 'NOERROR' && q.rcode" class="rcode">{{ q.rcode }}</span>
            <span v-if="q.answers.length" class="answers"><code v-for="(a, i) in q.answers" :key="i">{{ a }}</code></span>
            <span v-else-if="q.rcode === 'NOERROR' && q.outcome !== 'refused'" class="muted small">no records</span>
            <span v-if="q.upstream" class="muted small"> via {{ q.upstream }}</span>
            <div v-if="q.detail" class="muted small">{{ q.detail }}</div>
          </td>
          <td class="num"><code>{{ q.latency }}</code></td>
        </tr>
        <tr v-if="!queries.length"><td colspan="5" class="muted">{{ empty }}</td></tr>
      </tbody>
    </table>
  </div>
</template>
