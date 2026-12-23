package live.tomato.auth;

import java.util.Map;

import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import live.tomato.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    public record RegisterRequest(
            @NotNull Role role,
            @NotBlank @Size(max = 100) String name,
            @NotBlank @Email @Size(max = 190) String email,
            @NotBlank @Size(min = 8, max = 72) String password,
            @DecimalMin("-90") @DecimalMax("90") Double lat,
            @DecimalMin("-180") @DecimalMax("180") Double lng) {
    }

    public record LoginRequest(@NotBlank String email, @NotBlank String password) {
    }

    public record TokenResponse(String id, Role role, String token) {
    }

    private final UserService users;
    private final JwtService jwt;

    public AuthController(UserService users, JwtService jwt) {
        this.users = users;
        this.jwt = jwt;
    }

    @Public
    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public TokenResponse register(@Valid @RequestBody RegisterRequest r) {
        if (r.role() == Role.ADMIN) {
            throw ApiException.forbidden("An admin account cannot be registered here");
        }
        if (r.role() == Role.RESTAURANT && (r.lat() == null || r.lng() == null)) {
            throw ApiException.badRequest("A restaurant needs lat and lng");
        }
        return token(users.register(r.role(), r.name(), r.email(), r.password(), r.lat(), r.lng()));
    }

    @Public
    @PostMapping("/login")
    public TokenResponse login(@Valid @RequestBody LoginRequest r) {
        return token(users.login(r.email(), r.password()));
    }

    @GetMapping("/me")
    public Map<String, Object> me(
            @Parameter(hidden = true) @RequestAttribute(AuthUser.ATTRIBUTE) AuthUser user) {
        return users.profile(user.id());
    }

    private TokenResponse token(AuthUser user) {
        return new TokenResponse(user.id(), user.role(), jwt.create(user.id(), user.role()));
    }
}
