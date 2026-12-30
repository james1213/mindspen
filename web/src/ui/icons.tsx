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
export const ArrowUpIcon = icon(<path d="M12 19V5M6 11l6-6 6 6" />);
export const FolderIcon = icon(<path d="M3 6.5A1.5 1.5 0 0 1 4.5 5H9l2 2.5h8.5A1.5 1.5 0 0 1 21 9v8.5a1.5 1.5 0 0 1-1.5 1.5h-15A1.5 1.5 0 0 1 3 17.5z" />);
export const CheckIcon = icon(<path d="M5 12.5l4.5 4.5L19 7" />);
export const CloseIcon = icon(<path d="M6 6l12 12M18 6L6 18" />);
export const DownloadIcon = icon(<path d="M12 4v11M7 10l5 5 5-5M5 20h14" />);
export const NotebookIcon = icon(<><path d="M5 4h12a2 2 0 012 2v14H7a2 2 0 01-2-2z" /><path d="M5 18a2 2 0 012-2h12M9 8h6" /></>);
export const InboxIcon = icon(<><path d="M4 13l2-8h12l2 8v6H4z" /><path d="M4 13h5l1 2h4l1-2h5" /></>);
export const UsersIcon = icon(<><circle cx="9" cy="8" r="3" /><path d="M3 20a6 6 0 0112 0M16 5a3 3 0 010 6M21 20a6 6 0 00-4-5.6" /></>);
export const ChevronDownIcon = icon(<path d="M6 9l6 6 6-6" />);
export const KeyIcon = icon(<><circle cx="8" cy="15" r="4" /><path d="M11 12l9-9M16 7l3 3M13 10l2 2" /></>);
export const MoreIcon = icon(<><circle cx="5" cy="12" r="1" /><circle cx="12" cy="12" r="1" /><circle cx="19" cy="12" r="1" /></>);
export const RestoreIcon = icon(<path d="M4 12a8 8 0 108-8 8 8 0 00-6 2.7M4 4v5h5" />);
export const MailIcon = icon(<><rect x="3" y="5" width="18" height="14" rx="2" /><path d="M3 7l9 6 9-6" /></>);
export const ExportIcon = icon(<path d="M12 15V3M7 8l5-5 5 5M4 17v3h16v-3" />);
export const ImportIcon = icon(<path d="M12 3v12M7 10l5 5 5-5M4 17v3h16v-3" />);
export const PaletteIcon = icon(<><path d="M12 3a9 9 0 000 18c1 0 1.5-.8 1.5-1.6 0-.5-.2-.9-.5-1.2a1.6 1.6 0 011.2-2.7H16a5 5 0 005-5c0-4.2-4-7.5-9-7.5z" /><circle cx="7.5" cy="11" r="1" /><circle cx="10" cy="7" r="1" /><circle cx="15" cy="7.5" r="1" /></>);
export const KeyboardIcon = icon(<path d="M4 6h16a1 1 0 011 1v10a1 1 0 01-1 1H4a1 1 0 01-1-1V7a1 1 0 011-1zM7 10h.01M10.3 10h.01M13.7 10h.01M17 10h.01M8 14h8" />);
export const LinkIcon = icon(<path d="M10 14a4 4 0 005.7 0l3-3a4 4 0 00-5.7-5.7l-1 1M14 10a4 4 0 00-5.7 0l-3 3a4 4 0 005.7 5.7l1-1" />);
export const IndentIcon = icon(<path d="M3 5h18M11 10h10M11 14h10M3 19h18M3 9l4 3-4 3z" />);
export const OutdentIcon = icon(<path d="M3 5h18M11 10h10M11 14h10M3 19h18M7 9l-4 3 4 3z" />);
export const UndoIcon = icon(<path d="M9 14L4 9l5-5M4 9h10a6 6 0 010 12h-3" />);
export const RedoIcon = icon(<path d="M15 14l5-5-5-5M20 9H10a6 6 0 000 12h3" />);
export const UnderlineIcon = icon(<path d="M7 4v7a5 5 0 0010 0V4M5 20h14" />);
export const StrikeIcon = icon(<path d="M4 12h16M16 6.5A4 4 0 0012 5c-2.5 0-4 1.3-4 3 0 1.5 1 2.4 3 3M8 17.5A4 4 0 0012 19c2.5 0 4-1.3 4-3 0-.7-.2-1.3-.6-1.8" />);
export const ColorIcon = icon(<><path d="M6 16L12 4l6 12M8.5 11h7" /><path d="M4 20h16" strokeWidth="3" stroke="#d14b3c" /></>);
export const FontIcon = icon(<path d="M3 18l5-12 5 12M5 14h6M15 18v-5a2.5 2.5 0 015 0v5M20 15.5h-5" />);
export const SizeIcon = icon(<path d="M4 7V5h10v2M9 5v14M7 19h4M14 12v-1h7v1M17.5 11v8M16 19h3" />);
export const GroupIcon = icon(<><rect x="4" y="5" width="16" height="14" rx="2" /><path d="M8 10h8M8 14h5" /></>);
export const LinesIcon = icon(<path d="M9 6h11M9 12h11M9 18h11M4 5v2M4 11v2M4 17v2" />);
