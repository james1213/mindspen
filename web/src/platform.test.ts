import { describe, expect, it } from 'vitest';
import { normalizeServerUrl } from './platform';

describe('adres serwera w aplikacji Windows', () => {
  it('uzupełnia https i obcina ścieżkę', () => {
    expect(normalizeServerUrl(' mindspen.com/ ')).toBe('https://mindspen.com');
    expect(normalizeServerUrl('https://notatki.example.pl:8443/n/1')).toBe('https://notatki.example.pl:8443');
  });

  it('HTTP tylko dla serwera na tym komputerze', () => {
    expect(normalizeServerUrl('http://localhost:18080')).toBe('http://localhost:18080');
    expect(normalizeServerUrl('http://mindspen.com')).toBeNull();
  });

  it('odrzuca to, co nie jest adresem', () => {
    for (const bad of ['', '   ', 'mindspen', 'ftp://mindspen.com', 'https://']) expect(normalizeServerUrl(bad)).toBeNull();
  });
});
