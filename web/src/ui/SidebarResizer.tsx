import { useRef, useState, type KeyboardEvent, type PointerEvent } from 'react';

const KEY = 'mindspen.sidebarWidth';
const MIN = 260;
const DEFAULT = 340;
/** Najwęższe okno notatki, jakie zostaje obok listy (tyle samo w `.main` w styles.css). */
const MIN_EDITOR = 360;

const maximum = () => Math.max(MIN, window.innerWidth - MIN_EDITOR);
const clamp = (width: number) => Math.round(Math.min(Math.max(width, MIN), maximum()));

function apply(width: number) {
  // Zmienna CSS zamiast stanu Reacta: przeciąganie nie przerysowuje listy z tysiącami notatek
  document.documentElement.style.setProperty('--sidebar-width', `${width}px`);
}

function saved(): number {
  const width = Number(localStorage.getItem(KEY));
  return width >= MIN ? width : DEFAULT;
}

/** Granica między listą a notatką: przeciągnięcie zmienia szerokość (zapamiętaną w tej przeglądarce), dwuklik przywraca domyślną. */
export function SidebarResizer() {
  const [width, setWidth] = useState(() => {
    const w = saved();
    apply(w);
    return w;
  });
  const drag = useRef<{ x: number; width: number; current: number } | null>(null);

  const save = (w: number) => {
    apply(w);
    setWidth(w);
    localStorage.setItem(KEY, String(w));
  };
  const down = (e: PointerEvent<HTMLDivElement>) => {
    if (e.button !== 0) return;
    e.preventDefault(); // bez zaznaczania tekstu
    e.currentTarget.setPointerCapture(e.pointerId);
    const start = clamp(width); // w węższym oknie lista jest węższa niż zapamiętana szerokość
    drag.current = { x: e.clientX, width: start, current: start };
  };
  const move = (e: PointerEvent) => {
    const d = drag.current;
    if (!d) return;
    d.current = clamp(d.width + e.clientX - d.x);
    apply(d.current);
  };
  const end = () => {
    const d = drag.current;
    drag.current = null;
    if (d && d.current !== d.width) save(d.current);
  };
  const key = (e: KeyboardEvent) => {
    const step = e.key === 'ArrowLeft' ? -20 : e.key === 'ArrowRight' ? 20 : 0;
    if (!step) return;
    e.preventDefault();
    save(clamp(clamp(width) + step));
  };

  return (
    <div className="resizer only-wide" role="separator" aria-orientation="vertical" aria-label="Szerokość listy notatek"
      aria-valuemin={MIN} aria-valuemax={maximum()} aria-valuenow={clamp(width)} tabIndex={0}
      title="Przeciągnij, aby zmienić szerokość listy. Dwuklik przywraca domyślną."
      onPointerDown={down} onPointerMove={move} onPointerUp={end} onPointerCancel={end}
      onDoubleClick={() => save(DEFAULT)} onKeyDown={key} />
  );
}
