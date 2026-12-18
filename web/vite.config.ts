/// <reference types="vitest/config" />
import { readFileSync } from 'node:fs';
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import { VitePWA } from 'vite-plugin-pwa';
import pkg from './package.json' with { type: 'json' };

// Serwer deweloperski Javy (server/: ./gradlew bootTestRun) — inny adres: MINDSPEN_API=http://localhost:18080 npm run dev
const api = process.env.MINDSPEN_API ?? 'http://localhost:8080';

// `--mode desktop` — wersja do aplikacji Windows (desktop/): adres serwera i token jak w src/platform.ts, bez service workera
export default defineConfig(({ mode }) => ({
  // Numer wersji z package.json — widoczny w aplikacji (stopka listy, ekran logowania)
  define: {
    __APP_VERSION__: JSON.stringify(pkg.version),
    'import.meta.env.VITE_DESKTOP': JSON.stringify(String(mode === 'desktop')),
  },
  plugins: [
    react(),
    // Okienko z postępem przenoszenia danych (desktop/src-tauri/src/lib.rs) — osobna strona, bo aplikacja jest wtedy zamknięta
    mode === 'desktop' && {
      name: 'moving-page',
      generateBundle(this: { emitFile(f: { type: 'asset'; fileName: string; source: string }): void }) {
        this.emitFile({ type: 'asset', fileName: 'moving.html', source: readFileSync('../desktop/moving.html', 'utf8') });
      },
    },
    mode !== 'desktop' && VitePWA({
      registerType: 'autoUpdate',
      injectRegister: 'script',
      includeAssets: ['icon.svg', 'apple-touch-icon.png'],
      manifest: {
        name: "Mind's Pen",
        short_name: "Mind's Pen",
        description: 'Szybkie notatki dla Ciebie i rodziny',
        lang: 'pl',
        start_url: '/',
        scope: '/',
        display: 'standalone',
        background_color: '#f7faf9',
        theme_color: '#2e6b5e',
        icons: [
          { src: '/icon-192.png', sizes: '192x192', type: 'image/png' },
          { src: '/icon-512.png', sizes: '512x512', type: 'image/png' },
          { src: '/icon-maskable-512.png', sizes: '512x512', type: 'image/png', purpose: 'maskable' },
        ],
        shortcuts: [{ name: 'Nowa notatka', url: '/new', icons: [{ src: '/icon-192.png', sizes: '192x192' }] }],
        // „Udostępnij” z innych aplikacji na telefonie (po zainstalowaniu PWA) → nowa notatka
        share_target: { action: '/new', method: 'GET', params: { title: 'title', text: 'text', url: 'url' } },
      },
      workbox: {
        // Aplikacja działa offline; API i pliki zawsze idą do sieci
        navigateFallback: '/index.html',
        navigateFallbackDenylist: [/^\/api\//],
        globPatterns: ['**/*.{js,css,html,svg,png,woff2}'],
      },
    }),
  ],
  build: mode === 'desktop' ? { outDir: '../desktop/dist', emptyOutDir: true } : {},
  server: {
    port: mode === 'desktop' ? 5174 : 5173,
    strictPort: mode === 'desktop',
    proxy: { '/api': { target: api, changeOrigin: false, ws: true } },
  },
  // `npm run build && npm run preview` — wersja produkcyjna (z service workerem) lokalnie
  preview: {
    port: 4173,
    proxy: { '/api': { target: api, changeOrigin: false, ws: true } },
  },
  test: {
    environment: 'node',
    setupFiles: ['src/test/setup.ts'],
  },
}));
