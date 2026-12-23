package live.tomato.rider;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonAlias;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import live.tomato.auth.Allow;
import live.tomato.auth.AuthUser;
import live.tomato.auth.RateLimit;
import live.tomato.auth.Role;
import live.tomato.common.ApiException;
import live.tomato.dispatch.DispatchService;
import live.tomato.tracking.TrackingHub;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/riders/{id}")
public class RiderController {
    public record LocationRequest(
            @JsonAlias("latitude") @NotNull @DecimalMin("-90") @DecimalMax("90") Double lat,
            @JsonAlias({"longitude", "lon"}) @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {
    }

    private final JdbcTemplate db;
    private final LocationStore locations;
    private final DispatchService dispatch;
    private final TrackingHub tracking;

    public RiderController(JdbcTemplate db, LocationStore locations, DispatchService dispatch,
                           TrackingHub tracking) {
        this.db = db;
        this.locations = locations;
        this.dispatch = dispatch;
        this.tracking = tracking;
    }

    @Allow(Role.RIDER)
    @RateLimit(perMinute = 300)
    @PostMapping("/location")
    public Map<String, Object> ping(
            @Parameter(hidden = true) @RequestAttribute(AuthUser.ATTRIBUTE) AuthUser user,
            @PathVariable("id") String id,
            @Valid @RequestBody LocationRequest body) {
        checkSelf(user, id);
        locations.ping(id, body.lat(), body.lng());
        tracking.riderMoved(id);
        return Map.of("ok", true);
    }

    @Allow(Role.RIDER)
    @GetMapping("/offers")
    public Map<String, Object> offers(
            @Parameter(hidden = true) @RequestAttribute(AuthUser.ATTRIBUTE) AuthUser user,
            @PathVariable("id") String id) {
        checkSelf(user, id);
        return Map.of("offers", dispatch.offersFor(id));
    }

    @Allow(Role.RIDER)
    @PostMapping("/offers/{offerId}/accept")
    public DispatchService.Accepted accept(
            @Parameter(hidden = true) @RequestAttribute(AuthUser.ATTRIBUTE) AuthUser user,
            @PathVariable("id") String id,
            @PathVariable("offerId") String offerId) {
        checkSelf(user, id);
        return dispatch.accept(id, offerId);
    }

    @Allow({Role.RIDER, Role.ADMIN})
    @GetMapping
    public Map<String, Object> status(
            @Parameter(hidden = true) @RequestAttribute(AuthUser.ATTRIBUTE) AuthUser user,
            @PathVariable("id") String id) {
        if (user.role() != Role.ADMIN) {
            checkSelf(user, id);
        }
        List<Map<String, Object>> rows = db.queryForList("SELECT capacity, active_count FROM riders WHERE id = ?", id);
        if (rows.isEmpty()) {
            throw ApiException.notFound("Rider not found");
        }
        LocationStore.Position p = locations.get(id);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", id);
        view.put("online", p != null && p.online());
        view.put("capacity", rows.get(0).get("capacity"));
        view.put("active_count", rows.get(0).get("active_count"));
        view.put("lat", p == null ? null : p.lat());
        view.put("lng", p == null ? null : p.lng());
        view.put("last_seen", p == null ? null : Instant.ofEpochMilli(p.seenAtMs()));
        return view;
    }

    private static void checkSelf(AuthUser user, String riderId) {
        if (!user.id().equals(riderId)) {
            throw ApiException.forbidden("You can only use your own rider account");
        }
    }
}
