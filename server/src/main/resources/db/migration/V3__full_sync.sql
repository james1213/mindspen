-- Wartość sync_state.purged_seq, przy której urządzenie zaczęło ostatnie pobieranie wszystkiego od zera w paczkach.
-- Dopóki się nie zmieni, kursory pośrednie niższe niż purged_seq są ważne (bez 410 w środku pobierania).
alter table sessions add column full_sync_purged_seq bigint;
