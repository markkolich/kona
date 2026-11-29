import { defineConfig } from 'vite';
import vue from '@vitejs/plugin-vue';

// Vite "backend integration": Kona's FreeMarker index page loads the entry module itself
// (see kona.components.vite.ViteManifest), so there's no index.html here.
//
// - `vite build` writes content-hashed bundles and a manifest.json into the web-app's static
//   directory (static/app here), served by Jetty at /kona/static/app/.
// - `vite` (npm run dev) serves the same paths from http://localhost:5173 with hot module
//   replacement, for a FreeMarker page rendered with kona.vite.dev-server set.
export default defineConfig({
  plugins: [vue()],
  base: '/kona/static/app/',
  build: {
    outDir: 'static/app',
    emptyOutDir: true,
    manifest: 'manifest.json',
    rollupOptions: {
      input: 'vue/main.js',
    },
  },
  server: {
    port: 5173,
    strictPort: true,
    origin: 'http://localhost:5173',
  },
});
