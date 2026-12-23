package live.tomato.tracking;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import io.swagger.v3.oas.annotations.Parameter;
import jakarta.servlet.http.HttpServletResponse;
import live.tomato.auth.Allow;
import live.tomato.auth.AuthUser;
import live.tomato.auth.Role;
import live.tomato.order.OrderService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
public class TrackingController {
    private final OrderService orders;
    private final TrackingService tracking;
    private final TrackingHub hub;

    public TrackingController(OrderService orders, TrackingService tracking, TrackingHub hub) {
        this.orders = orders;
        this.tracking = tracking;
        this.hub = hub;
    }

    /** Server-Sent Events: the current state at once, then every change until the order ends. */
    @GetMapping(path = "/api/orders/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter track(
            @Parameter(hidden = true) @RequestAttribute(AuthUser.ATTRIBUTE) AuthUser user,
            @PathVariable("id") String id,
            HttpServletResponse response) {
        orders.get(user, id);
        response.setHeader("Cache-Control", "no-cache");
        response.setHeader("X-Accel-Buffering", "no");
        return hub.subscribe(id);
    }

    /** For the operations team: late orders of the last 24 hours, grouped by reason. */
    @Allow(Role.ADMIN)
    @GetMapping("/api/ops/delays")
    public Map<String, Object> delays() {
        List<TrackingService.View> late = orders.recent(24, 1000).stream()
                .map(tracking::view).filter(TrackingService.View::late).toList();
        Map<DelayReason, Integer> counts = new TreeMap<>();
        late.forEach(v -> counts.merge(v.delay_reason(), 1, Integer::sum));
        return Map.of("late_orders", late.size(), "by_reason", counts, "orders", late);
    }
}
