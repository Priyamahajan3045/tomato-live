package live.tomato.tracking;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import live.tomato.order.Order;
import live.tomato.order.OrderStatus;
import live.tomato.rider.Geo;
import live.tomato.rider.LocationStore;

/**
 * ETA, promised time and delay reason, worked out only from the order's own times and places.
 *
 * eta: empty for a cancelled order, zero for a delivered one.
 * late: the order is, or will be, delivered after the promised time.
 */
public record DeliveryEstimate(Duration eta, Instant promisedAt, boolean late, DelayReason reason) {
    // How long each stage normally takes.
    static final Duration ACCEPT = Duration.ofMinutes(3);
    static final Duration KITCHEN = Duration.ofMinutes(15);
    static final Duration FIND_RIDER = Duration.ofMinutes(2);
    static final Duration PICKUP = Duration.ofMinutes(8);
    static final Duration HANDOVER = Duration.ofMinutes(2);
    static final Duration SPARE = Duration.ofMinutes(5);
    static final Duration SHORTEST = Duration.ofSeconds(30);

    private static final double SPEED_KMH = 20;
    /** Roads are longer than a straight line. */
    private static final double ROAD_FACTOR = 1.3;

    public static DeliveryEstimate of(Order o, Order.Point shop, LocationStore.Position rider, Instant now) {
        Duration trip = travel(shop.lat(), shop.lng(), o.drop().lat(), o.drop().lng());
        Instant promised = o.created_at().plus(ACCEPT).plus(KITCHEN).plus(FIND_RIDER).plus(PICKUP).plus(trip).plus(SPARE);
        Duration eta = eta(o, shop, rider, trip, now);

        Instant arrival = switch (o.status()) {
            case DELIVERED -> o.delivered_at();
            case CANCELLED -> null;
            default -> now.plus(eta);
        };
        boolean late = arrival != null && arrival.isAfter(promised);
        return new DeliveryEstimate(eta, promised, late, late ? reason(o, rider, trip, now) : DelayReason.NONE);
    }

    private static Duration eta(Order o, Order.Point shop, LocationStore.Position rider, Duration trip, Instant now) {
        return switch (o.status()) {
            case PLACED -> remaining(ACCEPT, o.paid_at(), now).plus(KITCHEN).plus(FIND_RIDER).plus(PICKUP).plus(trip);
            case ACCEPTED -> remaining(KITCHEN, o.accepted_at(), now).plus(FIND_RIDER).plus(PICKUP).plus(trip);
            case READY -> {
                if (o.rider_id() == null) {
                    yield remaining(FIND_RIDER, o.ready_at(), now).plus(PICKUP).plus(trip);
                }
                Duration toShop = rider == null ? PICKUP : travel(rider.lat(), rider.lng(), shop.lat(), shop.lng());
                yield toShop.plus(HANDOVER).plus(trip);
            }
            case PICKED_UP -> {
                Duration toDrop = rider == null ? remaining(trip, o.picked_up_at(), now)
                        : travel(rider.lat(), rider.lng(), o.drop().lat(), o.drop().lng());
                yield toDrop.compareTo(SHORTEST) < 0 ? SHORTEST : toDrop;
            }
            case DELIVERED -> Duration.ZERO;
            case CANCELLED -> null;
        };
    }

    /** The stage that went over its normal time by the most is the reason. */
    private static DelayReason reason(Order o, LocationStore.Position rider, Duration trip, Instant now) {
        boolean riderNeeded = o.rider_id() != null && o.status() != OrderStatus.DELIVERED;
        if (riderNeeded && (rider == null || !rider.online())) {
            return DelayReason.RIDER_OFFLINE;
        }
        Map<DelayReason, Duration> over = new LinkedHashMap<>();
        over.put(DelayReason.PAYMENT_PENDING, spent(o.created_at(), o.paid_at(), now));
        over.put(DelayReason.RESTAURANT_SLOW_TO_ACCEPT, spent(o.paid_at(), o.accepted_at(), now).minus(ACCEPT));
        over.put(DelayReason.KITCHEN_SLOW, spent(o.accepted_at(), o.ready_at(), now).minus(KITCHEN));
        over.put(DelayReason.NO_RIDER_AVAILABLE, spent(o.ready_at(), o.assigned_at(), now).minus(FIND_RIDER));
        over.put(DelayReason.RIDER_SLOW_TO_PICK_UP, spent(o.assigned_at(), o.picked_up_at(), now).minus(PICKUP));
        over.put(DelayReason.SLOW_TRIP, spent(o.picked_up_at(), o.delivered_at(), now).minus(trip));
        return over.entrySet().stream().max(Map.Entry.comparingByValue()).orElseThrow().getKey();
    }

    private static Duration spent(Instant from, Instant to, Instant now) {
        return from == null ? Duration.ZERO : Duration.between(from, to == null ? now : to);
    }

    /** What is left of a stage. A stage that already ran over still needs at least a minute. */
    private static Duration remaining(Duration normal, Instant started, Instant now) {
        Duration left = started == null ? normal : normal.minus(Duration.between(started, now));
        Duration minute = Duration.ofMinutes(1);
        return left.compareTo(minute) < 0 ? minute : left;
    }

    private static Duration travel(double lat1, double lng1, double lat2, double lng2) {
        double km = Geo.distanceKm(lat1, lng1, lat2, lng2) * ROAD_FACTOR;
        return Duration.ofSeconds(Math.round(km / SPEED_KMH * 3600));
    }
}
