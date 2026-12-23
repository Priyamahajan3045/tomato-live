package live.tomato.tracking;

import java.time.Instant;

import live.tomato.order.Order;
import live.tomato.order.OrderService;
import live.tomato.order.OrderStatus;
import live.tomato.rider.LocationStore;
import org.springframework.stereotype.Service;

/** Builds what a customer sees while tracking an order. */
@Service
public class TrackingService {
    public record Rider(String id, double lat, double lng, boolean online, Instant last_seen) {
    }

    public record View(
            String id,
            String order_id,
            OrderStatus status,
            boolean paid,
            String rider_id,
            Rider rider,
            Long eta_seconds,
            Long eta_minutes,
            Instant eta,
            Instant promised_at,
            boolean late,
            DelayReason delay_reason,
            Instant updated_at) {
    }

    private final OrderService orders;
    private final LocationStore locations;

    public TrackingService(OrderService orders, LocationStore locations) {
        this.orders = orders;
        this.locations = locations;
    }

    public View view(Order order) {
        Instant now = Instant.now();
        LocationStore.Position p = order.rider_id() == null ? null : locations.get(order.rider_id());
        DeliveryEstimate e = DeliveryEstimate.of(order, orders.restaurantLocation(order), p, now);
        Long seconds = e.eta() == null ? null : e.eta().toSeconds();
        Instant arrival = order.status() == OrderStatus.DELIVERED ? order.delivered_at()
                : seconds == null ? null : now.plusSeconds(seconds);
        return new View(
                order.id(),
                order.id(),
                order.status(),
                order.paid(),
                order.rider_id(),
                p == null ? null : new Rider(order.rider_id(), p.lat(), p.lng(), p.online(), Instant.ofEpochMilli(p.seenAtMs())),
                seconds,
                seconds == null ? null : (seconds + 59) / 60,
                arrival,
                e.promisedAt(),
                e.late(),
                e.reason(),
                now);
    }
}
