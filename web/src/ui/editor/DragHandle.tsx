/** Uchwyt do przeciągania bloku (widoczny po najechaniu); upuszczanie obsługuje Editor. */
export function DragHandle({ id }: { id: string }) {
  return (
    <span className="drag-handle" contentEditable={false} draggable title="Przeciągnij, aby przenieść (albo Alt+Shift+↑/↓)"
      aria-hidden="true" onDragStart={(e) => {
        e.dataTransfer.setData('application/x-mindspen-block', id);
        e.dataTransfer.effectAllowed = 'move';
        const row = (e.currentTarget as HTMLElement).closest('[data-block-id]');
        if (row) e.dataTransfer.setDragImage(row, 0, 12);
      }}>⋮⋮</span>
  );
}
