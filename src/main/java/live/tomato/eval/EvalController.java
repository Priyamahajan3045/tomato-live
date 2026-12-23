package live.tomato.eval;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import live.tomato.auth.JwtService;
import live.tomato.auth.Public;
import live.tomato.auth.Role;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Test hook for the automated tests. Exists only when EVAL_ENABLED=true. */
@RestController
@ConditionalOnProperty(name = "app.eval-enabled", havingValue = "true")
public class EvalController {
    public record Near(
            @NotNull @DecimalMin("-90") @DecimalMax("90") Double lat,
            @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {
    }

    public record ActorsRequest(
            @Min(0) @Max(1000) int riders,
            @Min(0) @Max(1000) int restaurants,
            @Min(0) @Max(1000) int customers,
            @NotNull @Valid Near near,
            @Min(1) @Max(10) Integer rider_capacity) {
    }

    public record RiderActor(String id, String token, int capacity) {
    }

    public record Actor(String id, String token) {
    }

    public record ActorsResponse(List<RiderActor> riders, List<Actor> restaurants, List<Actor> customers) {
    }

    private final JdbcTemplate db;
    private final JwtService jwt;

    public EvalController(JdbcTemplate db, JwtService jwt) {
        this.db = db;
        this.jwt = jwt;
    }

    @Public
    @Transactional
    @PostMapping("/api/eval/actors")
    public ActorsResponse create(@Valid @RequestBody ActorsRequest r) {
        int capacity = r.rider_capacity() == null ? 2 : r.rider_capacity();

        List<Actor> riders = createUsers(Role.RIDER, r.riders(), r.near());
        db.batchUpdate("INSERT INTO riders (id, capacity) VALUES (?,?)",
                riders.stream().map(a -> new Object[]{a.id(), capacity}).toList());

        return new ActorsResponse(
                riders.stream().map(a -> new RiderActor(a.id(), a.token(), capacity)).toList(),
                createUsers(Role.RESTAURANT, r.restaurants(), r.near()),
                createUsers(Role.CUSTOMER, r.customers(), r.near()));
    }

    /** Everyone is placed at a random point within about 1.5 km of "near". */
    private List<Actor> createUsers(Role role, int count, Near near) {
        List<Actor> actors = new ArrayList<>();
        List<Object[]> rows = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            String id = UUID.randomUUID().toString();
            actors.add(new Actor(id, jwt.create(id, role)));
            rows.add(new Object[]{id, role.name(), "Eval " + role.name().toLowerCase() + " " + i,
                    near.lat() + offset(), near.lng() + offset()});
        }
        db.batchUpdate("INSERT INTO users (id, role, name, lat, lng) VALUES (?,?,?,?,?)", rows);
        return actors;
    }

    private static double offset() {
        return ThreadLocalRandom.current().nextDouble(-0.01, 0.01);
    }
}
