<script setup>
import { computed, onBeforeUnmount, reactive, ref, shallowReactive, watch } from 'vue';
import { api } from '../api.js';
import { CACHE_REFRESH_MILLIS, usePoll } from '../poll.js';
import PageState from '../components/PageState.vue';
import OutcomePill from '../components/OutcomePill.vue';

// What the cache holds, newest first, refreshed live. The filter and the choice of answers are
// applied by Kona, which holds up to its cache size (thousands), and sends the newest LIMIT that
// match. Paused, it doesn't refresh by itself, but a changed filter or choice is still fetched.
const LIMIT = 500;
const FILTER_DELAY_MILLIS = 300;

const paused = ref(false);
const filter = ref('');
const show = ref('all');
let last = null;
let lastAsked = null;

const sameAsked = (a, b) => !!a && !!b && a.filter === b.filter && a.show === b.show;
const current = () => ({ filter: filter.value.trim(), show: show.value });

const load = async () => {
  if (paused.value && last && sameAsked(lastAsked, current())) {
    return last;
  }
  // Asked again if the filter changed while this was loading, so what's shown matches it.
  do {
    lastAsked = current();
    last = await api.cache(lastAsked.filter, lastAsked.show, LIMIT);
  } while (!sameAsked(lastAsked, current()));
  return last;
};
const { data: view, error, reload } = usePoll(load, CACHE_REFRESH_MILLIS);

let typing = null;
watch(filter, () => {
  clearTimeout(typing);
  typing = setTimeout(reload, FILTER_DELAY_MILLIS);
});
watch(show, () => reload());
watch(paused, (now) => {
  if (!now) {
    reload();
  }
});
onBeforeUnmount(() => clearTimeout(typing));

// Refresh: Kona forgets the row's answers (its name and type, however they were asked) and asks
// upstream again now. Keyed by name and type, since a row's id also has its flags. Each refresh
// is followed on its row:
//   asking:  the request is out; the button spins.
//   waiting: Kona has forgotten the answer and asked upstream, so anything cached for the key from
//            then on is the fresh answer. Until there is, it's looked for every FAST_POLL_MILLIS,
//            and the old row stands in as "refreshing…" (it's gone from the cache meanwhile).
//   error:   the request failed, or no fresh answer was cached in time; said on the row.
// Once the fresh answer is cached, its row flashes for FLASH_MILLIS, at the top (newest first).
const FAST_POLL_MILLIS = 500;
const WAIT_MILLIS = 10_000;
const FLASH_MILLIS = 2_000;
const ERROR_MILLIS = 15_000;

// Shallow: actions are replaced, never changed in place, and must come back as themselves, not
// as proxies, for the identity checks below.
const actions = shallowReactive(new Map());
const flashing = reactive(new Set());
const timers = new Set();
let fastPoll = null;

const refreshKey = (e) => `${e.name}/${e.type}`;
const later = (fn, millis) => {
  const timer = setTimeout(() => {
    timers.delete(timer);
    fn();
  }, millis);
  timers.add(timer);
};

const fail = (key, rows, message) => {
  const failed = { state: 'error', rows, message };
  actions.set(key, failed);
  // Cleared after a while, unless a newer refresh of the key has taken its place.
  later(() => {
    if (actions.get(key) === failed) {
      actions.delete(key);
    }
  }, ERROR_MILLIS);
};

const stopFastPoll = () => {
  clearInterval(fastPoll);
  fastPoll = null;
};

// Fetched even while paused, so a refreshed row shows its new answer.
const fetchNow = () => {
  lastAsked = null;
  reload();
};

// Each waiting key is looked for on its own, by name across every kind of answer, since the
// page's own choice may not list the fresh answer (a name blocked upstream, then allowed: its
// fresh answer isn't "blocked"). Found, its row flashes; past WAIT_MILLIS, the row says so.
const LOOK_LIMIT = 50;
let looking = false;

const lookForFresh = async () => {
  if (looking) {
    return;
  }
  looking = true;
  try {
    for (const [key, action] of [...actions]) {
      if (action.state !== 'waiting') {
        continue;
      }
      let found = false;
      try {
        const listing = await api.cache(action.rows[0].name, 'all', LOOK_LIMIT);
        found = listing.entries.some((r) => refreshKey(r) === key);
      } catch (e) {
        // Looked for again on the next tick.
      }
      if (actions.get(key) !== action) {
        continue;
      }
      if (found) {
        actions.delete(key);
        flashing.add(key);
        later(() => flashing.delete(key), FLASH_MILLIS);
        fetchNow();
      } else if (Date.now() - action.since > WAIT_MILLIS) {
        fail(key, action.rows, 'No new answer was cached: upstream may not have answered. The next lookup asks again.');
        fetchNow();
      }
    }
  } finally {
    looking = false;
  }
  if (![...actions.values()].some((a) => a.state === 'waiting')) {
    stopFastPoll();
  }
};

const refresh = async (e) => {
  const key = refreshKey(e);
  const state = actions.get(key)?.state;
  if (state === 'asking' || state === 'waiting') {
    return;
  }
  // Every row of the key (one per way it was asked), to stand in for it while it's away; asked
  // again from a stand-in (after an error, say), the rows it stood in for.
  const listed = view.value.entries.filter((r) => refreshKey(r) === key);
  const rows = listed.length ? listed : (actions.get(key)?.rows ?? [e]);
  actions.set(key, { state: 'asking', rows });
  try {
    await api.refresh(e.name, e.type);
  } catch (err) {
    fail(key, rows, err.status === 404 ? 'It was no longer in the cache.' : `Couldn't refresh: ${err.message}`);
    return;
  }
  actions.set(key, { state: 'waiting', rows, since: Date.now() });
  if (!fastPoll) {
    fastPoll = setInterval(lookForFresh, FAST_POLL_MILLIS);
  }
  // At once: the forgotten row leaves the listing, and its stand-in takes its place.
  fetchNow();
  lookForFresh();
};

// What the table shows: the listing, and above it the rows of keys being refreshed (or that
// failed to) that aren't listed now, newest first as their fresh answers will be.
const rows = computed(() => {
  if (!view.value) {
    return [];
  }
  const listed = new Set(view.value.entries.map(refreshKey));
  const standIns = [];
  for (const [key, action] of actions) {
    if (!listed.has(key)) {
      standIns.push(...action.rows.map((r) => ({ ...r, standIn: true })));
    }
  }
  return [...standIns, ...view.value.entries];
});

const actionOf = (e) => actions.get(refreshKey(e));
const spinning = (e) => ['asking', 'waiting'].includes(actionOf(e)?.state);

onBeforeUnmount(() => {
  stopFastPoll();
  timers.forEach(clearTimeout);
});

const shows = [
  { id: 'all', label: 'All' },
  { id: 'answers', label: 'Answers' },
  { id: 'blocked', label: 'Blocked upstream' },
  { id: 'negative', label: 'Not found' },
  { id: 'expired', label: 'Expired' },
];
</script>

<template>
  <h1>Cache</h1>
  <p class="sub">Answers from upstream kept for their TTL, newest first.</p>
  <PageState :data="view" :error="error">
    <div class="tiles">
      <div v-for="t in view.tiles" :key="t.label" class="tile">
        <div class="tile-label">{{ t.label }}</div>
        <div class="tile-value">{{ t.value }} <span class="tile-unit">{{ t.unit }}</span></div>
        <div class="tile-detail">{{ t.detail }}</div>
      </div>
    </div>
    <div class="controls">
      <button type="button" class="button" @click="paused = !paused">{{ paused ? '▶ Resume' : '⏸ Pause' }}</button>
      <span v-if="!paused" class="muted"><span class="live-dot"></span>live</span>
      <span v-else class="muted">paused</span>
      <input v-model="filter" class="search" type="search" placeholder="Filter by name or answer" aria-label="Filter" autocapitalize="off" autocorrect="off" spellcheck="false">
      <select v-model="show" aria-label="Show">
        <option v-for="s in shows" :key="s.id" :value="s.id">{{ s.label }}</option>
      </select>
    </div>
    <div class="scroll">
      <table class="queries">
        <thead>
          <tr><th>Added</th><th>Name</th><th>Answer</th><th class="num">Expires</th><th><span class="visually-hidden">Refresh</span></th></tr>
        </thead>
        <tbody>
          <tr v-for="e in rows" :key="(e.standIn ? 'stand-in:' : '') + e.id" :class="{ flash: flashing.has(refreshKey(e)), 'stand-in': e.standIn }">
            <td class="time"><code>{{ e.added }}</code><br><span class="muted small">{{ e.age }}</span></td>
            <td class="qname">
              <strong>{{ e.name }}</strong> <span class="pill type">{{ e.type }}</span><span v-for="f in e.flags" :key="f" class="pill type">{{ f }}</span>
            </td>
            <td class="answer">
              <OutcomePill :outcome="e.kind" :label="e.kindLabel" />
              <span v-if="e.rcode !== 'NOERROR'" class="rcode">{{ e.rcode }}</span>
              <span v-if="e.kind === 'answer' && e.answers.length" class="answers"><code v-for="(a, i) in e.answers" :key="i">{{ a }}</code></span>
              <span v-else-if="e.answers.length" class="muted small"> upstream answered {{ e.answers.join(', ') }}</span>
              <div v-if="actionOf(e)?.state === 'error'" class="warn small" role="alert">⚠️ {{ actionOf(e).message }}</div>
            </td>
            <td class="num">
              <template v-if="actionOf(e)?.state === 'waiting'">
                <span class="pill outcome o-forwarded">refreshing…</span>
                <div class="muted small">asking upstream</div>
              </template>
              <div v-else-if="e.standIn" class="muted small">not in the cache</div>
              <template v-else>
                <span v-if="e.expired" class="pill outcome o-stale" title="Kept to be served if upstream fails">expired</span>
                <span v-else-if="e.refreshing" class="pill outcome o-forwarded" title="Asked for near its expiry, so a fresh answer was asked of upstream">refresh asked</span>
                <div class="muted small">{{ e.expires }}</div>
              </template>
            </td>
            <td class="action">
              <button type="button" class="button small" :disabled="spinning(e)" title="Forget this answer and ask upstream again now" :aria-label="`Refresh ${e.name} ${e.type} from upstream`" :aria-busy="spinning(e)" @click="refresh(e)"><span :class="{ spin: spinning(e) }" aria-hidden="true">↻</span></button>
            </td>
          </tr>
          <tr v-if="!rows.length"><td colspan="5" class="muted">{{ view.held ? 'No answers match.' : 'The cache is empty.' }}</td></tr>
        </tbody>
      </table>
    </div>
    <p class="note">Showing the newest {{ view.entries.length }} of {{ view.matched }} matching; the cache holds {{ view.held }}. An answer blocked upstream is passed on as no records whenever it's served. An expired one is kept only to be served if upstream fails. ↻ forgets an answer and forces a cache refresh.</p>
  </PageState>
</template>
