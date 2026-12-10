package pl.notatki.server.system;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import pl.notatki.server.config.NotatkiProperties;
import pl.notatki.server.user.UserAccounts;
import pl.notatki.server.user.UserRepository;

/** Przy pierwszym starcie (pusta baza) tworzy konto administratora z ADMIN_EMAIL / ADMIN_PASSWORD. */
@Component
public class AdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

    private final UserRepository users;
    private final UserAccounts accounts;
    private final NotatkiProperties props;

    public AdminBootstrap(UserRepository users, UserAccounts accounts, NotatkiProperties props) {
        this.users = users;
        this.accounts = accounts;
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (users.count() > 0) return;
        NotatkiProperties.Admin admin = props.admin();
        if (admin == null || isBlank(admin.email()) || isBlank(admin.password())) {
            log.warn("Baza nie ma użytkowników. Ustaw ADMIN_EMAIL i ADMIN_PASSWORD, aby utworzyć konto administratora.");
            return;
        }
        if (admin.password().length() < 10) throw new IllegalStateException("ADMIN_PASSWORD musi mieć co najmniej 10 znaków");
        accounts.create(admin.email(), admin.password(), isBlank(admin.displayName()) ? "Administrator" : admin.displayName(),
                "admin");
        log.info("Utworzono konto administratora {}", admin.email());
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
