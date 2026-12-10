-- Użytkownicy i logowanie ----------------------------------------------------------

create table users (
    id                uuid primary key,
    email             text        not null unique,   -- zawsze małymi literami
    display_name      text        not null,
    password_hash     text        not null,
    role              text        not null check (role in ('admin', 'member')),
    inbox_notebook_id uuid        not null,
    created_at        timestamptz not null
);

create table sessions (
    id                    uuid primary key,
    user_id               uuid        not null references users (id) on delete cascade,
    client                text        not null check (client in ('web', 'android', 'desktop')),
    device_name           text        not null,
    refresh_hash          bytea       not null unique,  -- SHA-256 aktualnego refresh tokenu
    previous_refresh_hash bytea,                        -- poprzedni token: ponowne użycie = kradzież
    created_at            timestamptz not null,
    last_used_at          timestamptz not null,
    expires_at            timestamptz not null,
    revoked_at            timestamptz
);
create index sessions_user on sessions (user_id);
create index sessions_previous_refresh on sessions (previous_refresh_hash);

create table invites (
    id         uuid primary key,
    token_hash bytea       not null unique,
    email      text,
    created_by uuid        not null references users (id),
    created_at timestamptz not null,
    expires_at timestamptz not null,
    used_at    timestamptz,
    used_by    uuid references users (id)
);

-- Synchronizacja ---------------------------------------------------------------------
-- Wszystkie synchronizowane encje w jednej tabeli: pola encji w `data` (jsonb), meta w kolumnach.
-- Serwer nie interpretuje treści notatek; kolumny pomocnicze służą tylko uprawnieniom i zapytaniom.

create sequence sync_seq;

create table records (
    entity            text        not null,
    id                uuid        not null,
    data              jsonb       not null,
    version           bigint      not null,
    content_version   bigint,                 -- tylko bloki
    seq               bigint      not null,
    created_at        timestamptz not null,
    created_by        uuid        not null,
    updated_at        timestamptz not null,
    updated_by        uuid        not null,
    deleted           boolean     not null,
    scope_notebook_id uuid,                   -- notatnik, który daje dostęp (null = rekord prywatny)
    owner_id          uuid,                   -- właściciel rekordu prywatnego (tag, noteTag)
    member_user_id    uuid,                   -- notebookMember: użytkownik
    note_id           uuid,                   -- block, attachment, noteTag: notatka
    position          text collate "C",       -- block: indeks ułamkowy (porównanie bajtowe!)
    primary key (entity, id)
);
create unique index records_seq on records (seq);
create index records_scope_seq on records (scope_notebook_id, seq);
create index records_owner_seq on records (owner_id, seq) where owner_id is not null;
create index records_member on records (member_user_id, scope_notebook_id) where entity = 'notebookMember';
create index records_note on records (note_id, position) where note_id is not null;

-- Utrata dostępu do rekordów (np. po przeniesieniu notatki) — korzysta z tego samego licznika seq
create table revocations (
    seq       bigint primary key,
    user_id   uuid not null,
    entity    text not null,
    record_id uuid not null
);
create index revocations_user_seq on revocations (user_id, seq);

-- Wyniki przetworzonych operacji push (idempotentność ponowień)
create table processed_ops (
    op_id      uuid primary key,
    user_id    uuid        not null,
    result     jsonb       not null,
    created_at timestamptz not null
);
create index processed_ops_created on processed_ops (created_at);
