package app.mindspen.server.system;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import app.mindspen.server.config.MindsPenProperties;
import app.mindspen.server.user.UserAccounts;
import app.mindspen.server.user.UserRepository;

/** Przy pierwszym starcie (pusta baza) tworzy konto administratora z ADMIN_EMAIL / ADMIN_PASSWORD. */
@Component
public class AdminBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

    private final UserRepository users;
    private final UserAccounts accounts;
    private final MindsPenProperties props;

    public AdminBootstrap(UserRepository users, UserAccounts accounts, MindsPenProperties props) {
        this.users = users;
        this.accounts = accounts;
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (users.count() > 0) return;
        MindsPenProperties.Admin admin = props.admin();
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
