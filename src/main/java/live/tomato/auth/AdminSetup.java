package live.tomato.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** Creates the first admin from ADMIN_EMAIL and ADMIN_PASSWORD, if both are set. */
@Component
public class AdminSetup implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(AdminSetup.class);

    private final UserService users;
    private final String email;
    private final String password;

    public AdminSetup(UserService users,
                      @Value("${app.admin-email}") String email,
                      @Value("${app.admin-password}") String password) {
        this.users = users;
        this.email = email;
        this.password = password;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (email.isBlank() || password.isBlank() || users.emailExists(email)) {
            return;
        }
        users.register(Role.ADMIN, "Admin", email, password, null, null);
        log.info("Admin account created");
    }
}
