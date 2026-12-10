-- Pliki (załączniki, obrazy, miniatury) — same bajty leżą na dysku, tu tylko metadane
create table blobs (
    sha256     text primary key,
    size       bigint      not null,
    created_at timestamptz not null
);

-- Kto wysłał plik: wysyłający ma do niego dostęp, zanim zsynchronizuje rekord attachment
create table blob_uploaders (
    sha256  text not null references blobs (sha256) on delete cascade,
    user_id uuid not null,
    primary key (sha256, user_id)
);

create index records_attachment_sha on records ((data ->> 'sha256')) where entity = 'attachment';
create index records_attachment_thumb on records ((data ->> 'thumbnailSha256')) where entity = 'attachment';

-- Sprzątanie starych tombstones i wpisów utraty dostępu
alter table revocations add column created_at timestamptz not null default now();

create table sync_state (
    id          int primary key check (id = 1),
    -- Najwyższy seq usuniętych już tombstones/revocations: kursor poniżej → 410 cursor_expired
    purged_seq  bigint not null
);
insert into sync_state (id, purged_seq) values (1, 0);
