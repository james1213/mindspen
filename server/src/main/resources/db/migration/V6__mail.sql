-- Poczta wysyłana przez serwer: zaproszenia, kody potwierdzające adres przy zakładaniu konta, linki do nowego hasła.

-- Osobny token w wysłanej wiadomości: kto go ma, ten czyta pocztę pod tym adresem, więc nie musi go już potwierdzać.
-- Link, który administrator kopiuje sam (token_hash), tego nie dowodzi.
alter table invites add column mail_token_hash bytea unique;
alter table invites add column mailed_at timestamptz;

create table email_codes (
    invite_id  uuid primary key references invites (id) on delete cascade,  -- nowy kod zastępuje poprzedni
    email      text        not null,
    code_hash  bytea       not null,   -- SHA-256
    attempts   int         not null default 0,
    expires_at timestamptz not null
);

-- „Nie pamiętam hasła”: kilka ważnych linków na osobę. Inaczej ponowna prośba (także cudza, bo wystarczy znać adres)
-- unieważniałaby link, który ktoś właśnie dostał. Użycie dowolnego usuwa wszystkie.
alter table password_resets drop constraint password_resets_pkey;
alter table password_resets drop constraint password_resets_token_hash_key;
alter table password_resets add primary key (token_hash);
create index password_resets_user on password_resets (user_id);
