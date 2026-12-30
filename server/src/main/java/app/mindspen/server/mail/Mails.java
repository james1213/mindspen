package app.mindspen.server.mail;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

import org.springframework.web.util.HtmlUtils;

/** Treści wiadomości: ta sama jako zwykły tekst i jako HTML z przyciskiem. */
public final class Mails {

    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.forLanguageTag("pl")).withZone(ZoneId.of("Europe/Warsaw"));

    private Mails() {
    }

    public static Mailer.Message invite(String to, String inviter, String url, Instant expiresAt) {
        return build(to, "Zaproszenie do Mind's Pen",
                List.of("Cześć!", inviter + " zaprasza Cię do Mind's Pen — aplikacji do notatek."),
                "Załóż konto", url,
                List.of("Link działa do " + DATE.format(expiresAt) + " i tylko dla adresu " + to + ".",
                        "Masz już aplikację na telefonie albo na Windows? Wybierz w niej „Mam zaproszenie” i wklej ten link.",
                        "Jeśli nie spodziewasz się tej wiadomości, po prostu ją zignoruj."));
    }

    public static Mailer.Message emailCode(String to, String code, Duration valid) {
        return build(to, "Kod Mind's Pen: " + code,
                List.of("Twój kod do założenia konta w Mind's Pen:", code),
                null, null,
                List.of("Kod jest ważny " + valid.toMinutes() + " minut.",
                        "Jeśli to nie Ty zakładasz konto, zignoruj tę wiadomość — bez kodu konto nie powstanie."));
    }

    public static Mailer.Message passwordReset(String to, String url, Duration valid) {
        return build(to, "Nowe hasło do Mind's Pen",
                List.of("Cześć!", "Ktoś poprosił o zmianę hasła do konta " + to + " w Mind's Pen."),
                "Ustaw nowe hasło", url,
                List.of("Link działa raz, przez " + (valid.toHours() == 1 ? "godzinę" : valid.toHours() + " godz.") + ". Po zmianie hasła "
                                + "trzeba będzie zalogować się ponownie na wszystkich urządzeniach.",
                        "Jeśli to nie Ty, zignoruj tę wiadomość — hasło się nie zmieni."));
    }

    private static Mailer.Message build(String to, String subject, List<String> intro, String button, String url, List<String> notes) {
        StringBuilder text = new StringBuilder(String.join("\n\n", intro));
        if (url != null) text.append("\n\n").append(button).append(":\n").append(url);
        text.append("\n\n").append(String.join("\n\n", notes)).append("\n");

        StringBuilder html = new StringBuilder("""
                <!doctype html><html lang="pl"><head><meta charset="utf-8"></head><body style="margin:0;padding:24px;background:#f4f4f5;font-family:Segoe UI,Roboto,Arial,sans-serif;color:#1f1f23">
                <div style="max-width:480px;margin:0 auto;padding:28px;background:#ffffff;border-radius:12px;font-size:16px;line-height:1.5">
                <div style="font-size:20px;font-weight:700;margin-bottom:16px">Mind's Pen</div>
                """);
        for (String p : intro) {
            boolean code = p.matches("\\d{6}");
            html.append(code ? "<p style=\"font-size:32px;font-weight:700;letter-spacing:6px;margin:8px 0\">" : "<p>").append(esc(p)).append("</p>\n");
        }
        if (url != null) {
            html.append("<p style=\"margin:24px 0\"><a href=\"").append(esc(url)).append("\" style=\"display:inline-block;padding:12px 20px;")
                    .append("background:#376a5b;color:#ffffff;border-radius:8px;text-decoration:none;font-weight:600\">").append(esc(button))
                    .append("</a></p>\n<p style=\"font-size:13px;color:#6b6b73;word-break:break-all\">Przycisk nie działa? Skopiuj adres: ")
                    .append(esc(url)).append("</p>\n");
        }
        for (String p : notes) html.append("<p style=\"font-size:14px;color:#6b6b73\">").append(esc(p)).append("</p>\n");
        html.append("</div></body></html>\n");
        return new Mailer.Message(to, subject, text.toString(), html.toString());
    }

    private static String esc(String s) {
        return HtmlUtils.htmlEscape(s, "UTF-8");
    }
}
