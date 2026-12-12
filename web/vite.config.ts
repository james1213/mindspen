/// <reference types="vitest/config" />
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import { VitePWA } from 'vite-plugin-pwa';
import pkg from './package.json' with { type: 'json' };

// Serwer deweloperski Javy (server/: ./gradlew bootTestRun) — inny adres: MINDSPEN_API=http://localhost:18080 npm run dev
const api = process.env.MINDSPEN_API ?? 'http://localhost:8080';

export default defineConfig({
  // Numer wersji z package.json — widoczny w aplikacji (stopka listy, ekran logowania)
  define: { __APP_VERSION__: JSON.stringify(pkg.version) },
  plugins: [
    react(),
    VitePWA({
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
  server: {
    port: 5173,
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
});
