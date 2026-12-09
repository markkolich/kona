import { inject, onBeforeUnmount, onMounted, ref } from 'vue';

// Loads a page's record, then again every intervalMillis after each load finishes (0 loads it
// once), skipping loads while the page is hidden and catching up as soon as it's shown again.
// A failed refresh keeps the last record on screen: the next one tries again; a 404 stops it.
//
// Each load reports to the footer (App.vue provides 'refresh'), which says when the page was
// last updated and how often it refreshes.
export function usePoll(load, intervalMillis = 0, { report = true } = {}) {
  const data = ref(null);
  const error = ref(null);
  const refresh = report ? inject('refresh', null) : null;

  let timer = null;
  let stopped = false;
  let running = false;

  const run = async () => {
    if (stopped || running) {
      return;
    }
    clearTimeout(timer);
    if (document.hidden && data.value !== null) {
      schedule();
      return;
    }
    running = true;
    try {
      data.value = await load();
      error.value = null;
      if (refresh) {
        refresh.updatedAt = new Date();
      }
    } catch (e) {
      error.value = e;
      // Nothing there (a device that isn't configured, say) won't appear without a restart.
      if (e.status === 404) {
        stopped = true;
        if (refresh) {
          refresh.intervalMillis = 0;
        }
      }
    } finally {
      running = false;
    }
    schedule();
  };

  const schedule = () => {
    if (!stopped && intervalMillis > 0) {
      timer = setTimeout(run, intervalMillis);
    }
  };

  const onVisible = () => {
    if (!document.hidden) {
      run();
    }
  };

  onMounted(() => {
    if (refresh) {
      refresh.intervalMillis = intervalMillis;
      refresh.updatedAt = null;
    }
    document.addEventListener('visibilitychange', onVisible);
    run();
  });

  onBeforeUnmount(() => {
    stopped = true;
    clearTimeout(timer);
    document.removeEventListener('visibilitychange', onVisible);
  });

  return { data, error, reload: run };
}

// How often the pages that change refresh themselves, the overview (its latest queries), the live
// query tail, the overview's live chart, and the cache.
export const PAGE_REFRESH_MILLIS = 10_000;
export const OVERVIEW_REFRESH_MILLIS = 3_000;
export const LIVE_QUERIES_MILLIS = 1_000;
export const LIVE_RATE_MILLIS = 1_000;
export const CACHE_REFRESH_MILLIS = 3_000;
