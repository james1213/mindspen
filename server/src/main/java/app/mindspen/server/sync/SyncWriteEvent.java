package app.mindspen.server.sync;

/** Zapis synchronizacji (nowy seq) — po zatwierdzeniu transakcji powiadamiamy klientów WebSocket. */
public record SyncWriteEvent() {
}
