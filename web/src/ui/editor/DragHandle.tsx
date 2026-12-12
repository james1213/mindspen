/** Uchwyt do przeciągania linii albo całego bloku (widoczny po najechaniu); upuszczanie obsługuje Editor. */
export function DragHandle({ ids }: { ids: string[] }) {
  return (
    <span className="drag-handle" contentEditable={false} draggable title="Przeciągnij, aby przenieść (albo Alt+Shift+↑/↓)"
      aria-hidden="true" onDragStart={(e) => {
        e.dataTransfer.setData('application/x-mindspen-block', ids.join(','));
        e.dataTransfer.effectAllowed = 'move';
        const unit = (e.currentTarget as HTMLElement).closest('[data-unit]');
        if (unit) e.dataTransfer.setDragImage(unit, 0, 12);
      }}>⋮⋮</span>
  );
}
