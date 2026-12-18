import { useEffect, useState, type RefObject } from 'react';
import { ArrowUpIcon } from './icons';

/** Od tylu pikseli przewinięcia przycisk się pojawia (kilka notatek — wcześniej łatwiej po prostu przewinąć). */
const SHOW_AFTER = 400;
/** Z daleka od razu na początek: płynne przewijanie tysięcy notatek tylko by mrugało. */
const SMOOTH_UP_TO = 6_000;

/** „Na górę” — pojawia się nad przewijaną listą, gdy jej początek jest daleko. */
export function ScrollTopButton({ target }: { target: RefObject<HTMLElement | null> }) {
  const [visible, setVisible] = useState(false);
  useEffect(() => {
    const el = target.current;
    if (!el) return;
    const update = () => setVisible(el.scrollTop > SHOW_AFTER);
    update();
    el.addEventListener('scroll', update, { passive: true });
    return () => el.removeEventListener('scroll', update);
  }, [target]);
  if (!visible) return null;
  const up = () => {
    const el = target.current;
    if (!el) return;
    const calm = matchMedia('(prefers-reduced-motion: reduce)').matches || el.scrollTop > SMOOTH_UP_TO;
    el.scrollTo({ top: 0, behavior: calm ? 'auto' : 'smooth' });
  };
  return (
    <button type="button" className="scroll-top" onClick={up}><ArrowUpIcon size={16} /> Na górę</button>
  );
}
