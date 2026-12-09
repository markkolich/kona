import { createApp } from 'vue';
import { createRouter, createWebHistory } from 'vue-router';

import App from './App.vue';
import OverviewView from './views/OverviewView.vue';
import QueriesView from './views/QueriesView.vue';
import ClientsView from './views/ClientsView.vue';
import ClientView from './views/ClientView.vue';
import CacheView from './views/CacheView.vue';
import HostsView from './views/HostsView.vue';
import ConfigView from './views/ConfigView.vue';
import DiagnosticsView from './views/DiagnosticsView.vue';
import NotFoundView from './views/NotFoundView.vue';
import { configure } from './api.js';
import './style.css';

// The FreeMarker index page puts the server's settings on #app as data attributes.
const mount = document.getElementById('app');
const settings = {
  contextPath: mount.dataset.contextPath || '',
  version: mount.dataset.version,
  buildNumber: mount.dataset.buildNumber,
};
configure(settings.contextPath);

// meta.section is the navigation entry each page sits under; meta.title its window title.
const router = createRouter({
  history: createWebHistory(`${settings.contextPath}/`),
  routes: [
    { path: '/', name: 'overview', component: OverviewView, meta: { section: 'overview' } },
    { path: '/queries', name: 'queries', component: QueriesView, meta: { section: 'queries', title: 'Queries' } },
    { path: '/clients', name: 'clients', component: ClientsView, meta: { section: 'clients', title: 'Clients' } },
    {
      path: '/clients/:address',
      name: 'client',
      component: ClientView,
      meta: { section: 'clients', title: (to) => to.params.address },
    },
    { path: '/cache', name: 'cache', component: CacheView, meta: { section: 'cache', title: 'Cache' } },
    { path: '/hosts', name: 'hosts', component: HostsView, meta: { section: 'hosts', title: 'Hosts file' } },
    { path: '/config', name: 'config', component: ConfigView, meta: { section: 'config', title: 'Configuration' } },
    {
      path: '/diagnostics',
      name: 'diagnostics',
      component: DiagnosticsView,
      meta: { section: 'diagnostics', title: 'Diagnostics' },
    },
    { path: '/:pathMatch(.*)*', name: 'not-found', component: NotFoundView, meta: { title: 'Not found' } },
  ],
  scrollBehavior: (to, from, saved) => saved || { top: 0 },
});
router.afterEach((to) => {
  const title = typeof to.meta.title === 'function' ? to.meta.title(to) : to.meta.title;
  document.title = title ? `${title} · Kona DNS` : 'Kona DNS';
});

createApp(App, { settings }).use(router).mount(mount);
