package app.mindspen.server.mail;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Component;
import app.mindspen.server.config.MindsPenProperties;
import app.mindspen.server.error.ApiException;

/**
 * Wysyłka wiadomości przez zewnętrzną skrzynkę (SMTP, zmienne SMTP_* — deploy/README.md). Bez SMTP_HOST poczta jest
 * wyłączona, a zaproszenia i nowe hasła działają na linkach przekazywanych samodzielnie.
 */
@Component
public class Mailer {

    public record Message(String to, String subject, String text, String html) {
    }

    private static final Logger log = LoggerFactory.getLogger(Mailer.class);
    private static final String SENDER_NAME = "Mind's Pen";

    private final JavaMailSenderImpl sender;
    private final String from;

    public Mailer(MindsPenProperties props) {
        MindsPenProperties.Mail mail = props.mail();
        if (mail == null || mail.host() == null || mail.host().isBlank()) {
            sender = null;
            from = null;
            return;
        }
        boolean login = mail.username() != null && !mail.username().isBlank();
        String address = mail.from() != null && !mail.from().isBlank() ? mail.from().trim() : login ? mail.username().trim() : "";
        if (!address.contains("@")) {
            // Bez zatrzymywania serwera: notatki mają działać także przy błędnych ustawieniach poczty
            log.error("Poczta: wyłączona — ustaw MAIL_FROM na adres nadawcy (SMTP_USER nie jest adresem e-mail)");
            sender = null;
            from = null;
            return;
        }
        from = address;
        sender = new JavaMailSenderImpl();
        sender.setHost(mail.host().trim());
        sender.setPort(mail.port());
        sender.setDefaultEncoding(StandardCharsets.UTF_8.name());
        if (login) {
            sender.setUsername(mail.username().trim());
            sender.setPassword(mail.password());
        }
        Properties p = sender.getJavaMailProperties();
        p.put("mail.smtp.auth", String.valueOf(login));
        switch (mail.effectiveSecurity()) {
            case SSL -> p.put("mail.smtp.ssl.enable", "true");
            case STARTTLS -> {
                p.put("mail.smtp.starttls.enable", "true");
                p.put("mail.smtp.starttls.required", "true"); // hasło nigdy otwartym tekstem
            }
            case NONE -> { }
        }
        p.put("mail.smtp.ssl.checkserveridentity", "true");
        p.put("mail.smtp.connectiontimeout", "10000");
        p.put("mail.smtp.timeout", "15000");
        p.put("mail.smtp.writetimeout", "15000");
        // Zamiast losowej nazwy kontenera: w powitaniu i w identyfikatorach wiadomości (filtry antyspamowe)
        String domain = URI.create(props.publicUrl()).getHost();
        if (domain != null) p.put("mail.smtp.localhost", domain);
        p.put("mail.from", from);
    }

    public boolean enabled() {
        return sender != null;
    }

    public void requireEnabled() {
        if (!enabled()) throw ApiException.conflict("mail_disabled", "Ten serwer nie wysyła poczty");
    }

    /** Wysyła od razu; `503 mail_failed`, gdy serwer pocztowy nie przyjął wiadomości. */
    public void send(Message m) {
        requireEnabled();
        try {
            sender.send(mime(m));
            log.info("Poczta: wysłano „{}”", m.subject().replaceAll("\\d{6}", "******"));
        } catch (MailException | MessagingException | UnsupportedEncodingException e) {
            log.warn("Poczta: nie udało się wysłać wiadomości — {}", rootMessage(e));
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "mail_failed", "Nie udało się wysłać wiadomości");
        }
    }

    /** Praca z pocztą po odpowiedzi do klienta — czas odpowiedzi nie zdradza wtedy, czy coś wysłano. */
    public void inBackground(Runnable work) {
        Thread.startVirtualThread(() -> {
            try {
                work.run();
            } catch (ApiException e) {
                // już w logu
            } catch (RuntimeException e) {
                log.error("Poczta: błąd przygotowania wiadomości", e);
            }
        });
    }

    /** Przy starcie sprawdza ustawienia, żeby pomyłka w .env była widoczna w logach od razu, a nie przy pierwszym zaproszeniu. */
    @EventListener(ApplicationReadyEvent.class)
    void checkConnection() {
        if (!enabled()) {
            log.info("Poczta: wyłączona");
            return;
        }
        inBackground(() -> {
            try {
                sender.testConnection();
                log.info("Poczta: połączono z {}:{}, nadawca {}", sender.getHost(), sender.getPort(), from);
            } catch (MessagingException e) {
                log.error("Poczta: brak połączenia z {}:{} — {}. Sprawdź SMTP_* w .env.", sender.getHost(), sender.getPort(), rootMessage(e));
            }
        });
    }

    private MimeMessage mime(Message m) throws MessagingException, UnsupportedEncodingException {
        MimeMessage mime = sender.createMimeMessage();
        mime.setFrom(new InternetAddress(from, SENDER_NAME, "UTF-8"));
        mime.setRecipient(jakarta.mail.Message.RecipientType.TO, new InternetAddress(m.to(), true));
        mime.setSubject(m.subject(), "UTF-8");
        mime.setHeader("Auto-Submitted", "auto-generated"); // bez odpowiedzi „jestem na urlopie”
        MimeBodyPart text = new MimeBodyPart();
        text.setText(m.text(), "UTF-8");
        MimeBodyPart html = new MimeBodyPart();
        html.setText(m.html(), "UTF-8", "html");
        mime.setContent(new MimeMultipart("alternative", text, html));
        return mime;
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) t = t.getCause();
        return t.toString().strip();
    }
}
