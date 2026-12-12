import { useLiveQuery } from 'dexie-react-hooks';
import { useEffect, useState } from 'react';
import { db, repo } from '../../container';
import { formatSize } from '../../core/hash';
import type { AttachmentRecord } from '../../data/records';
import { CloseIcon, DownloadIcon, FileIcon } from '../icons';
import type { UnitProps } from './BlockView';
import { DragHandle } from './DragHandle';
import type { EditorBlock, EditorModel } from './editorModel';
import { saveFile, useFileUrl } from './files';

/** Blok zdjęcia albo pliku: miniatura / karta pliku, wysyłanie, usuwanie, podgląd. */
export function AttachmentBlock({ model, block, readOnly = false, unit, handle = true }: {
  model: EditorModel; block: EditorBlock; readOnly?: boolean; unit?: UnitProps; handle?: boolean;
}) {
  const extra = unit?.className ?? '';
  const attachment = useLiveQuery(
    () => (block.attachmentId ? repo.attachment(block.attachmentId).then((a) => a ?? null) : Promise.resolve(null)),
    [block.attachmentId],
  );
  const uploading = useLiveQuery(
    () => (attachment ? db.uploads.get(attachment.sha256).then((u) => !!u) : Promise.resolve(false)),
    [attachment?.sha256],
  );
  const [preview, setPreview] = useState(false);

  const remove = readOnly ? null : (
    <button type="button" className="icon-button attachment-remove" title="Usuń" aria-label="Usuń załącznik"
      onClick={() => model.removeAttachment(block.id)}>
      <CloseIcon size={16} />
    </button>
  );

  if (attachment === undefined) {
    return <div {...unit} className={`block block-attachment ${extra}`} data-block-id={block.id} contentEditable={false} />;
  }
  if (attachment === null) {
    return (
      <div {...unit} className={`block block-attachment missing ${extra}`} data-block-id={block.id} contentEditable={false}>
        <span>Załącznik jest niedostępny (jeszcze się synchronizuje albo został usunięty).</span>
        {remove}
      </div>
    );
  }

  return (
    <div {...unit} className={`block block-attachment block-${block.type} ${extra}`} data-block-id={block.id}
      contentEditable={false}>
      {!readOnly && handle && <DragHandle ids={[block.id]} />}
      {block.type === 'image'
        ? <ImageView attachment={attachment} onOpen={() => setPreview(true)} />
        : <FileCard attachment={attachment} />}
      {uploading && <span className="badge">Wysyłanie…</span>}
      {remove}
      {block.text && <div className="caption">{block.text}</div>}
      {preview && <Lightbox attachment={attachment} onClose={() => setPreview(false)} />}
    </div>
  );
}

function ImageView({ attachment, onOpen }: { attachment: AttachmentRecord; onOpen: () => void }) {
  const { url, error } = useFileUrl(attachment.thumbnailSha256 ?? attachment.sha256);
  const ratio = attachment.width && attachment.height ? attachment.width / attachment.height : 4 / 3;
  return (
    <button type="button" className="image-frame" onClick={onOpen} title="Otwórz w pełnym rozmiarze"
      style={{
        aspectRatio: String(ratio),
        // Najwyżej 640 px szerokości i 70% wysokości okna (pionowe zdjęcia z telefonu nie zajmują całego ekranu)
        maxWidth: `min(${attachment.width ? Math.min(attachment.width, 640) : 640}px, calc(70vh * ${ratio.toFixed(4)}))`,
      }}>
      {url ? <img src={url} alt={attachment.fileName} draggable={false} />
        : <span className="image-placeholder">{error ? 'Nie udało się pobrać zdjęcia' : ''}</span>}
    </button>
  );
}

function FileCard({ attachment }: { attachment: AttachmentRecord }) {
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  const download = async () => {
    setBusy(true);
    setFailed(false);
    try {
      await saveFile(attachment.sha256, attachment.fileName, attachment.mimeType);
    } catch {
      setFailed(true);
    } finally {
      setBusy(false);
    }
  };
  return (
    <button type="button" className="file-card" onClick={download} title="Pobierz">
      <FileIcon size={28} />
      <span className="file-info">
        <span className="file-name">{attachment.fileName}</span>
        <span className="file-meta">
          {formatSize(attachment.size)}{busy ? ' · pobieranie…' : failed ? ' · nie udało się pobrać' : ''}
        </span>
      </span>
      <DownloadIcon size={18} />
    </button>
  );
}

/** Zdjęcie w pełnym rozmiarze (oryginał pobierany dopiero teraz — api/README.md, rozdział 7). */
function Lightbox({ attachment, onClose }: { attachment: AttachmentRecord; onClose: () => void }) {
  const { url, error } = useFileUrl(attachment.sha256, attachment.mimeType);
  const thumb = useFileUrl(attachment.thumbnailSha256);
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && onClose();
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);
  return (
    <div className="lightbox" role="dialog" aria-label={attachment.fileName} onClick={onClose}>
      <div className="lightbox-bar" onClick={(e) => e.stopPropagation()}>
        <span className="lightbox-title">{attachment.fileName}</span>
        <button type="button" className="icon-button" title="Pobierz" aria-label="Pobierz"
          onClick={() => void saveFile(attachment.sha256, attachment.fileName, attachment.mimeType)}>
          <DownloadIcon />
        </button>
        <button type="button" className="icon-button" title="Zamknij (Esc)" aria-label="Zamknij" onClick={onClose}>
          <CloseIcon />
        </button>
      </div>
      {url || thumb.url
        ? <img src={url ?? thumb.url} alt={attachment.fileName} onClick={(e) => e.stopPropagation()} />
        : <p className="lightbox-info">{error ? 'Nie udało się pobrać zdjęcia.' : 'Pobieranie…'}</p>}
    </div>
  );
}
