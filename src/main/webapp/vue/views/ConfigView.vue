<script setup>
import { api } from '../api.js';
import { usePoll } from '../poll.js';
import PageState from '../components/PageState.vue';

// The configuration only changes with a restart, so this loads it once.
const { data: view, error } = usePoll(api.config);
</script>

<template>
  <h1>Configuration</h1>
  <p class="sub">Settings set outside Kona's defaults show where. Changes need a restart, except edits to the hosts file.</p>
  <PageState :data="view" :error="error">
    <div class="grid">
      <div v-for="section in view.sections" :key="section.name">
        <h3>{{ section.name }}</h3>
        <table>
          <tr v-for="setting in section.settings" :key="setting.key" :class="{ set: setting.source !== 'default' }">
            <td class="name">{{ setting.label }}<br><code class="key">{{ setting.key }}</code></td>
            <td><code>{{ setting.value }}</code><template v-if="setting.source !== 'default'"> <span class="pill src">{{ setting.source }}</span></template></td>
          </tr>
        </table>
      </div>
    </div>
  </PageState>
</template>
