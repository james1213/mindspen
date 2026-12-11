import { describe, expect, it } from 'vitest';
import { fileNameFor } from './attachments';

describe('nazwy plików', () => {
  it('zdjęcie przekodowane do JPEG dostaje rozszerzenie .jpg', () => {
    expect(fileNameFor('IMG_0001.HEIC', 'image/jpeg', true)).toBe('IMG_0001.jpg');
    expect(fileNameFor('foto.jpeg', 'image/jpeg', true)).toBe('foto.jpeg');
    expect(fileNameFor('', 'image/png', true)).toBe('zdjecie');
    expect(fileNameFor('raport.pdf', 'application/pdf', false)).toBe('raport.pdf');
  });

  it('za długa nazwa jest skracana do 255 znaków z zachowaniem rozszerzenia', () => {
    const n = fileNameFor('a'.repeat(300) + '.pdf', 'application/pdf', false);
    expect(n).toHaveLength(255);
    expect(n.endsWith('.pdf')).toBe(true);
  });
});
