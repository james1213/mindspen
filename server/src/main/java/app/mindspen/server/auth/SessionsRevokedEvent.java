package app.mindspen.server.auth;

/** Zakończono sesje (wylogowanie, zmiana hasła) — po zatwierdzeniu transakcji zamykamy ich kanały WebSocket. */
public record SessionsRevokedEvent() {
}
