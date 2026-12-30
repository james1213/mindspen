package app.mindspen.server.support;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;

/** Najprostszy serwer SMTP do testów i serwera deweloperskiego: przyjmuje wiadomości i nigdzie ich nie wysyła. */
public final class FakeSmtp implements AutoCloseable {

    public record Mail(String from, String to, String subject, String text, String html, MimeMessage raw) {
    }

    private final ServerSocket server;
    private final BlockingQueue<Mail> received = new LinkedBlockingQueue<>();
    /** Odrzuca odbiorców — jak serwer pocztowy, który nie przyjmuje wiadomości. */
    public volatile boolean reject;

    public FakeSmtp() {
        try {
            server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        Thread.startVirtualThread(() -> {
            while (!server.isClosed()) {
                try {
                    Socket s = server.accept();
                    Thread.startVirtualThread(() -> talk(s));
                } catch (IOException e) {
                    return; // zamknięty
                }
            }
        });
    }

    public int port() {
        return server.getLocalPort();
    }

    /** Następna wiadomość; null, gdy żadna nie przyszła w tym czasie. */
    public Mail next(long millis) throws InterruptedException {
        return received.poll(millis, TimeUnit.MILLISECONDS);
    }

    public void clear() {
        received.clear();
    }

    private void talk(Socket socket) {
        try (socket) {
            // ISO-8859-1: bajty bez zmian, kodowanie odczyta dopiero MimeMessage
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1));
            OutputStream out = socket.getOutputStream();
            reply(out, "220 fake ESMTP");
            for (String line; (line = in.readLine()) != null; ) {
                String command = line.length() < 4 ? line : line.substring(0, 4).toUpperCase();
                switch (command) {
                    case "QUIT" -> {
                        reply(out, "221 bye");
                        return;
                    }
                    case "RCPT" -> reply(out, reject ? "550 no" : "250 ok");
                    case "DATA" -> {
                        reply(out, "354 go");
                        StringBuilder data = new StringBuilder();
                        for (String l; !(l = in.readLine()).equals("."); ) data.append(l.startsWith("..") ? l.substring(1) : l).append("\r\n");
                        received.add(parse(data.toString()));
                        reply(out, "250 ok");
                    }
                    default -> reply(out, "250 ok");
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static void reply(OutputStream out, String line) throws IOException {
        out.write((line + "\r\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static Mail parse(String data) throws Exception {
        MimeMessage m = new MimeMessage(Session.getInstance(new Properties()), new ByteArrayInputStream(data.getBytes(StandardCharsets.ISO_8859_1)));
        MimeMultipart parts = (MimeMultipart) m.getContent();
        return new Mail(m.getFrom()[0].toString(), m.getAllRecipients()[0].toString(), m.getSubject(),
                ((String) parts.getBodyPart(0).getContent()).replace("\r\n", "\n"), (String) parts.getBodyPart(1).getContent(), m);
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
