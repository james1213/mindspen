import { useEffect, useLayoutEffect, useRef, type ReactNode } from 'react';
import { CloseIcon } from './icons';

/** Okno dialogowe: tytuł, treść, zamykanie Esc / kliknięciem obok. */
export function Modal({ title, onClose, children, wide }: {
  title: string;
  onClose: () => void;
  children: ReactNode;
  wide?: boolean;
}) {
  const box = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && onClose();
    window.addEventListener('keydown', onKey);
    // Kursor w pierwszym polu (albo na oknie), żeby od razu dało się pisać
    (box.current?.querySelector<HTMLElement>('input, select, button.primary') ?? box.current)?.focus();
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);
  return (
    <div className="modal-backdrop" onMouseDown={(e) => e.target === e.currentTarget && onClose()}>
      <div className={`modal${wide ? ' wide' : ''}`} role="dialog" aria-modal="true" aria-label={title} ref={box} tabIndex={-1}>
        <header className="modal-head">
          <h2>{title}</h2>
          <button type="button" className="icon-button" aria-label="Zamknij" onClick={onClose}><CloseIcon size={18} /></button>
        </header>
        {children}
      </div>
    </div>
  );
}

/** Menu rozwijane pod przyciskiem; zamyka się po wyborze, Esc albo kliknięciu obok. */
export function Menu({ open, onClose, children, align = 'left' }: {
  open: boolean;
  onClose: () => void;
  children: ReactNode;
  align?: 'left' | 'right';
}) {
  const ref = useRef<HTMLDivElement>(null);
  // Przy prawej krawędzi okna (wąskie okno notatki) menu dosuwa się w lewo, żeby nie było ucięte
  useLayoutEffect(() => {
    const menu = ref.current;
    if (!open || !menu) return;
    const over = menu.getBoundingClientRect().right - (document.documentElement.clientWidth - 8);
    if (over > 0) menu.style.transform = `translateX(${-Math.ceil(over)}px)`;
  }, [open]);
  useEffect(() => {
    if (!open) return;
    const onDown = (e: MouseEvent) => !ref.current?.parentElement?.contains(e.target as Node) && onClose();
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && onClose();
    document.addEventListener('mousedown', onDown);
    window.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('mousedown', onDown);
      window.removeEventListener('keydown', onKey);
    };
  }, [open, onClose]);
  if (!open) return null;
  return <div ref={ref} className={`menu ${align}`} role="menu" onClick={onClose}>{children}</div>;
}
