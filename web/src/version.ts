declare const __APP_VERSION__: string;

/** Wersja aplikacji (z package.json, wstawiana przy budowaniu przez Vite). */
export const APP_VERSION: string = typeof __APP_VERSION__ === 'string' ? __APP_VERSION__ : 'dev';
