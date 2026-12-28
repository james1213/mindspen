-- Uruchamiane przez restore.sh po przywróceniu bazy z kopii (jedna transakcja).
--
-- Urządzenia pamiętają numer ostatnio pobranej zmiany (kursor). Po cofnięciu bazy byłby on wyższy niż numery na
-- serwerze, więc urządzenia nie widziałyby nowych zmian. Dlatego przesuwamy wszystkie numery znacznie wyżej, niż
-- mogło je widzieć jakiekolwiek urządzenie, i ustawiamy granicę `purged_seq`: starszy kursor dostaje 410
-- cursor_expired, a wtedy aplikacja pobiera wszystko od początku (api/README.md, rozdział 6.2).
-- Kolejność zmian zostaje ta sama. Powtórne uruchomienie nie szkodzi.
do $$
declare
    last_seq bigint;
    floor_seq bigint;
begin
    select last_value into last_seq from sync_seq;
    floor_seq := last_seq + 1000000000;
    update records set seq = seq + floor_seq;
    update revocations set seq = seq + floor_seq;
    update sync_state set purged_seq = floor_seq where id = 1;
    perform setval('sync_seq', last_seq + floor_seq);
end
$$;
