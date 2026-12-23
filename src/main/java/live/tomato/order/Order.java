package live.tomato.order;

import java.math.BigDecimal;
import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.JsonNode;

/** One order, exactly as the API returns it. */
public record Order(
        String id,
        OrderStatus status,
        BigDecimal total,
        boolean paid,
        String customer_id,
        String restaurant_id,
        String rider_id,
        JsonNode items,
        Point drop,
        Instant created_at,
        Instant paid_at,
        Instant accepted_at,
        Instant ready_at,
        Instant assigned_at,
        Instant picked_up_at,
        Instant delivered_at,
        Instant cancelled_at,
        @JsonIgnore String requestHash) {

    public record Point(double lat, double lng) {
    }
}
