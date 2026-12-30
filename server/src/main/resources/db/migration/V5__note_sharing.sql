-- Udostępnianie pojedynczych notatek: rekordy noteMember (tabela records, jak notebookMember).
create index records_note_member on records (member_user_id, note_id) where entity = 'noteMember';

-- Czy urządzenie zna udostępnione notatki. Starsze wersje aplikacji nie dostają ich wcale (nie umiałyby ich zapisać),
-- a po aktualizacji serwer wysyła im zaległe udostępnienia jeszcze raz.
alter table sessions add column note_sharing boolean not null default false;
