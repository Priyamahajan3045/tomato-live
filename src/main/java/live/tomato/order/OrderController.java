package live.tomato.order;

import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import live.tomato.auth.Allow;
import live.tomato.auth.AuthUser;
import live.tomato.auth.RateLimit;
import live.tomato.auth.Role;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/orders")
public class OrderController {
    public record StatusRequest(@NotNull OrderStatus status) {
    }

    private final OrderService orders;

    public OrderController(OrderService orders) {
        this.orders = orders;
    }

    /** 201 for a new order, 200 when the same Idempotency-Key is sent again. */
    @Allow(Role.CUSTOMER)
    @RateLimit(perMinute = 600)
    @PostMapping
    public ResponseEntity<Order> create(
            @Parameter(hidden = true) @RequestAttribute(AuthUser.ATTRIBUTE) AuthUser user,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody NewOrder body) {
        OrderService.Created result = orders.create(user, key, body);
        return ResponseEntity.status(result.isNew() ? 201 : 200).body(result.order());
    }

    @GetMapping("/{id}")
    public Order get(
            @Parameter(hidden = true) @RequestAttribute(AuthUser.ATTRIBUTE) AuthUser user,
            @PathVariable("id") String id) {
        return orders.get(user, id);
    }

    @PostMapping("/{id}/status")
    public Order changeStatus(
            @Parameter(hidden = true) @RequestAttribute(AuthUser.ATTRIBUTE) AuthUser user,
            @PathVariable("id") String id,
            @Valid @RequestBody StatusRequest body) {
        return orders.changeStatus(user, id, body.status());
    }
}
