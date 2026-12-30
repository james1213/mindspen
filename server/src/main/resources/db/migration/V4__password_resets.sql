-- Link do ustawienia nowego hasła, tworzony przez administratora. Jeden na osobę: nowy zastępuje poprzedni,
-- a użycie albo zwykła zmiana hasła go usuwa.
create table password_resets (
    user_id    uuid primary key references users (id) on delete cascade,
    token_hash bytea       not null unique,   -- SHA-256 tokenu z linku
    created_by uuid        not null references users (id),
    created_at timestamptz not null,
    expires_at timestamptz not null
);
