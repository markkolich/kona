<script setup>
import { ref } from 'vue';
import { api, links } from '../api.js';
import { PAGE_REFRESH_MILLIS, usePoll } from '../poll.js';
import PageState from '../components/PageState.vue';
import OutcomePill from '../components/OutcomePill.vue';

const { data: view, error } = usePoll(api.hosts, PAGE_REFRESH_MILLIS);

// How Kona would answer a name now: from the hosts file, blocked, kept here, cached, or upstream.
const name = ref('');
const type = ref('A');
const result = ref(null);
const lookupError = ref(null);
const types = ['A', 'AAAA', 'HTTPS', 'PTR', 'MX', 'TXT', 'ANY'];

const lookup = async () => {
  lookupError.value = null;
  if (!name.value.trim()) {
    return;
  }
  try {
    result.value = await api.lookup(name.value.trim(), type.value);
  } catch (e) {
    result.value = null;
    lookupError.value = e;
  }
};
</script>

<template>
  <h1>Hosts file</h1>
  <p class="sub">Names in the hosts file are answered from it; a name pointed at 0.0.0.0 or :: is blocked. JSON: <a :href="links.api('/hosts')">api/v1/hosts</a></p>
  <h2>Look up a name</h2>
  <form class="controls" @submit.prevent="lookup">
    <input v-model="name" class="search" type="text" placeholder="example.com, or 10.1.168.192.in-addr.arpa" aria-label="Name" autocapitalize="off" autocorrect="off" spellcheck="false">
    <select v-model="type" aria-label="Record type"><option v-for="t in types" :key="t">{{ t }}</option></select>
    <button type="submit" class="button">Look up</button>
  </form>
  <p class="note">What Kona would answer now, without asking anyone.</p>
  <p v-if="lookupError" class="note warn">{{ lookupError.message }}</p>
  <div v-if="result" class="lookup">
    <p><strong>{{ result.name }}</strong> <span class="pill type">{{ result.type }}</span> <OutcomePill :outcome="result.outcome" :label="result.outcomeLabel" /></p>
    <p v-if="result.answers.length" class="answers"><code v-for="(a, i) in result.answers" :key="i">{{ a }}</code></p>
    <p v-if="result.detail" class="muted">{{ result.detail }}</p>
  </div>
  <PageState :data="view" :error="error">
    <h2><code>{{ view.file }}</code></h2>
    <div v-if="view.error" class="warnings"><p>⚠️ The hosts file {{ view.error }}: every query is forwarded.</p></div>
    <table>
      <tr v-for="r in view.rows" :key="r.label"><td class="label">{{ r.label }}</td><td>{{ r.value }}</td></tr>
      <tr><td class="label">Checked for changes</td><td>{{ view.reload }}</td></tr>
    </table>
  </PageState>
</template>
