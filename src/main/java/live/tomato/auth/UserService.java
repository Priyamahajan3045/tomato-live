package live.tomato.auth;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import live.tomato.common.ApiException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserService {
    private static final int DEFAULT_CAPACITY = 2;

    private final JdbcTemplate db;
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder();

    public UserService(JdbcTemplate db) {
        this.db = db;
    }

    @Transactional
    public AuthUser register(Role role, String name, String email, String password, Double lat, Double lng) {
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw ApiException.badRequest("Password is too long");
        }
        String id = UUID.randomUUID().toString();
        try {
            db.update("INSERT INTO users (id, role, name, email, password_hash, lat, lng) VALUES (?,?,?,?,?,?,?)",
                    id, role.name(), name, normalize(email), passwords.encode(password), lat, lng);
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("EMAIL_TAKEN", "This email is already registered");
        }
        if (role == Role.RIDER) {
            db.update("INSERT INTO riders (id, capacity) VALUES (?,?)", id, DEFAULT_CAPACITY);
        }
        return new AuthUser(id, role);
    }

    public AuthUser login(String email, String password) {
        List<Map<String, Object>> rows = db.queryForList(
                "SELECT id, role, password_hash FROM users WHERE email = ?", normalize(email));
        if (rows.isEmpty() || !passwords.matches(password, (String) rows.get(0).get("password_hash"))) {
            throw ApiException.unauthorized("Email or password is wrong");
        }
        Map<String, Object> user = rows.get(0);
        return new AuthUser((String) user.get("id"), Role.valueOf((String) user.get("role")));
    }

    public Map<String, Object> profile(String id) {
        List<Map<String, Object>> rows = db.queryForList(
                "SELECT id, role, name, email, lat, lng FROM users WHERE id = ?", id);
        if (rows.isEmpty()) {
            throw ApiException.notFound("User not found");
        }
        return rows.get(0);
    }

    public boolean emailExists(String email) {
        Integer count = db.queryForObject(
                "SELECT COUNT(*) FROM users WHERE email = ?", Integer.class, normalize(email));
        return count != null && count > 0;
    }

    private static String normalize(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
