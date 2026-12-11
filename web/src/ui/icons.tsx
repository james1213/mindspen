/* Ikony (SVG w linii, kolor z `currentColor`). */
import type { ReactElement } from 'react';

const icon = (d: ReactElement) =>
  function Icon({ size = 20 }: { size?: number }) {
    return (
      <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2"
        strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
        {d}
      </svg>
    );
  };

export const PlusIcon = icon(<path d="M12 5v14M5 12h14" />);
export const BackIcon = icon(<path d="M15 18l-6-6 6-6" />);
export const SearchIcon = icon(<><circle cx="11" cy="11" r="7" /><path d="M20 20l-3.5-3.5" /></>);
export const PinIcon = icon(<path d="M9 4h6l-1 6 3 3H7l3-3zM12 13v7" />);
export const TrashIcon = icon(<path d="M4 7h16M10 11v6M14 11v6M6 7l1 13h10l1-13M9 7V4h6v3" />);
export const CheckListIcon = icon(<><rect x="3" y="5" width="6" height="6" rx="1" /><path d="M4.5 8l1.2 1.2L8 6.8M13 8h8M3 17h6M13 17h8" /></>);
export const ListIcon = icon(<><circle cx="5" cy="7" r="1" /><circle cx="5" cy="17" r="1" /><path d="M10 7h11M10 17h11" /></>);
export const NumberedIcon = icon(<path d="M4 5h1v5M4 10h2M4 15c1.5-1.2 3 0 1.5 1.5L4 18h3M10 7h11M10 17h11" />);
export const HeadingIcon = icon(<path d="M6 4v16M18 4v16M6 12h12" />);
export const BoldIcon = icon(<path d="M7 5h6a3.5 3.5 0 010 7H7zM7 12h7a3.5 3.5 0 010 7H7z" />);
export const ItalicIcon = icon(<path d="M10 5h8M6 19h8M14 5l-4 14" />);
export const CloudOffIcon = icon(<path d="M3 3l18 18M7 18h10a4 4 0 001.6-.3M21 14.5A4 4 0 0017 9h-1A6 6 0 006.2 8.2M5 10.5A4 4 0 007 18" />);
export const SyncIcon = icon(<path d="M20 11a8 8 0 00-14.6-4M4 4v4h4M4 13a8 8 0 0014.6 4M20 20v-4h-4" />);
export const LogoutIcon = icon(<path d="M9 21H5a2 2 0 01-2-2V5a2 2 0 012-2h4M16 17l5-5-5-5M21 12H9" />);
export const PaperclipIcon = icon(<path d="M21 11.5l-8.5 8.5a5 5 0 01-7-7L14 4.5a3.5 3.5 0 015 5L10.5 18a2 2 0 01-3-3L15 7.5" />);
export const FileIcon = icon(<><path d="M14 3H7a2 2 0 00-2 2v14a2 2 0 002 2h10a2 2 0 002-2V8z" /><path d="M14 3v5h5" /></>);
export const CloseIcon = icon(<path d="M6 6l12 12M18 6L6 18" />);
export const DownloadIcon = icon(<path d="M12 4v11M7 10l5 5 5-5M5 20h14" />);
