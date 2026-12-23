package live.tomato.dispatch;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import live.tomato.common.ApiException;
import live.tomato.order.Order;
import live.tomato.order.OrderChanged;
import live.tomato.order.OrderService;
import live.tomato.order.OrderStatus;
import live.tomato.rider.LocationStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Finds a rider for every READY order.
 *
 * Why two riders can never get one order, and a rider never gets more than the capacity:
 * 1. Every change locks the order row first and the rider row second, always in that order.
 * 2. accept() re-checks the offer, the order and the capacity while holding both locks.
 * 3. The database itself refuses two live offers for one order (one_live_offer) and an
 *    active_count above capacity (CHECK), even if this code had a bug.
 */
@Service
public class DispatchService {
    private static final Duration GIVE_UP_AFTER = Duration.ofMinutes(15);
    private static final int MAX_CANDIDATES = 1000;

    public record Offer(String offer_id, String order_id) {
    }

    public record Accepted(String offer_id, String order_id, String rider_id, String status) {
    }

    private final JdbcTemplate db;
    private final OrderService orders;
    private final LocationStore locations;
    private final ApplicationEventPublisher events;
    private final double radiusKm;
    private final int offerSeconds;

    public DispatchService(JdbcTemplate db, OrderService orders, LocationStore locations,
                           ApplicationEventPublisher events,
                           @Value("${app.dispatch-radius-km}") double radiusKm,
                           @Value("${app.offer-seconds}") int offerSeconds) {
        this.db = db;
        this.orders = orders;
        this.locations = locations;
        this.events = events;
        this.radiusKm = radiusKm;
        this.offerSeconds = offerSeconds;
    }

    /**
     * Handles one due job. SKIP LOCKED lets several workers run at once: each takes a
     * different job. Returns false when there is nothing to do.
     */
    @Transactional
    public boolean runNextJob() {
        List<String> due = db.queryForList("SELECT order_id FROM dispatch_jobs WHERE run_at <= CURRENT_TIMESTAMP(3)"
                + " ORDER BY run_at LIMIT 1 FOR UPDATE SKIP LOCKED", String.class);
        if (due.isEmpty()) {
            return false;
        }
        String orderId = due.get(0);
        Order order = orders.lock(orderId);
        db.update("UPDATE offers SET status = 'EXPIRED' WHERE order_id = ? AND status = 'PENDING'"
                + " AND expires_at <= CURRENT_TIMESTAMP(3)", orderId);

        boolean finished = order.status() != OrderStatus.READY || order.rider_id() != null;
        boolean tooOld = order.ready_at() != null
                && order.ready_at().isBefore(Instant.now().minus(GIVE_UP_AFTER));
        if (finished || tooOld) {
            db.update("DELETE FROM dispatch_jobs WHERE order_id = ?", orderId);
            return true;
        }
        int waitSeconds = offerToNearestRider(order) ? offerSeconds : 1;
        db.update("UPDATE dispatch_jobs SET run_at = CURRENT_TIMESTAMP(3) + INTERVAL ? SECOND WHERE order_id = ?",
                waitSeconds, orderId);
        return true;
    }

    private boolean offerToNearestRider(Order order) {
        boolean first = true;
        for (String riderId : freeRiders(order)) {
            // Only the first lock may wait. While holding one rider we never wait for another,
            // so two workers cannot block each other forever.
            List<Integer> locked = db.queryForList("SELECT capacity - active_count FROM riders WHERE id = ? FOR UPDATE"
                    + (first ? "" : " SKIP LOCKED"), Integer.class, riderId);
            first = false;
            if (locked.isEmpty()) {
                continue;
            }
            Integer pending = db.queryForObject("SELECT COUNT(*) FROM offers WHERE rider_id = ? AND status = 'PENDING'"
                    + " AND expires_at > CURRENT_TIMESTAMP(3)", Integer.class, riderId);
            if (pending < locked.get(0)) {
                db.update("INSERT INTO offers (id, order_id, rider_id, expires_at)"
                                + " VALUES (?,?,?, CURRENT_TIMESTAMP(3) + INTERVAL ? SECOND)",
                        UUID.randomUUID().toString(), order.id(), riderId, offerSeconds);
                return true;
            }
        }
        return false;
    }

    /** Nearest first, but riders who already let this order's offer expire go to the end. */
    private List<String> freeRiders(Order order) {
        Order.Point shop = orders.restaurantLocation(order);
        List<String> nearest = locations.nearest(shop.lat(), shop.lng(), radiusKm).stream()
                .limit(MAX_CANDIDATES).map(LocationStore.Nearby::riderId).toList();
        if (nearest.isEmpty()) {
            return List.of();
        }
        List<Object> args = new ArrayList<>();
        args.add(order.id());
        args.addAll(nearest);
        Map<String, Integer> timesOffered = new HashMap<>();
        db.query("SELECT r.id, (SELECT COUNT(*) FROM offers o WHERE o.rider_id = r.id AND o.order_id = ?) AS times"
                        + " FROM riders r WHERE r.id IN (" + String.join(",", Collections.nCopies(nearest.size(), "?")) + ")"
                        + " AND r.active_count + (SELECT COUNT(*) FROM offers p WHERE p.rider_id = r.id"
                        + " AND p.status = 'PENDING' AND p.expires_at > CURRENT_TIMESTAMP(3)) < r.capacity",
                (rs, n) -> timesOffered.put(rs.getString("id"), rs.getInt("times")), args.toArray());
        return nearest.stream()
                .filter(timesOffered::containsKey)
                .sorted(Comparator.comparing(timesOffered::get))
                .toList();
    }

    public List<Offer> offersFor(String riderId) {
        return db.query("SELECT id, order_id FROM offers WHERE rider_id = ? AND status = 'PENDING'"
                        + " AND expires_at > CURRENT_TIMESTAMP(3) ORDER BY expires_at",
                (rs, n) -> new Offer(rs.getString("id"), rs.getString("order_id")), riderId);
    }

    /** After the timeout this answers 409, even if the worker has not expired the offer yet. */
    @Transactional
    public Accepted accept(String riderId, String offerId) {
        List<String> found = db.queryForList(
                "SELECT order_id FROM offers WHERE id = ? AND rider_id = ?", String.class, offerId, riderId);
        if (found.isEmpty()) {
            throw ApiException.notFound("Offer not found");
        }
        Order order = orders.lock(found.get(0));
        db.queryForList("SELECT id FROM riders WHERE id = ? FOR UPDATE", String.class, riderId);

        // Read the offer only now: it may have changed while we waited for the locks.
        Map<String, Object> offer = db.queryForMap(
                "SELECT status, IF(expires_at > CURRENT_TIMESTAMP(3), 1, 0) AS alive FROM offers WHERE id = ?", offerId);
        String status = (String) offer.get("status");
        if (status.equals("ACCEPTED")) {
            return new Accepted(offerId, order.id(), riderId, "ACCEPTED");
        }
        if (!status.equals("PENDING") || ((Number) offer.get("alive")).intValue() == 0) {
            throw ApiException.conflict("OFFER_EXPIRED", "This offer is no longer open");
        }
        if (order.status() != OrderStatus.READY || order.rider_id() != null) {
            throw ApiException.conflict("ORDER_TAKEN", "This order is no longer waiting for a rider");
        }
        int counted = db.update(
                "UPDATE riders SET active_count = active_count + 1 WHERE id = ? AND active_count < capacity", riderId);
        if (counted == 0) {
            throw ApiException.conflict("RIDER_FULL", "You already carry as many orders as you can");
        }
        db.update("UPDATE offers SET status = 'ACCEPTED' WHERE id = ?", offerId);
        db.update("UPDATE orders SET rider_id = ?, assigned_at = CURRENT_TIMESTAMP(3) WHERE id = ?",
                riderId, order.id());
        events.publishEvent(new OrderChanged(order.id()));
        return new Accepted(offerId, order.id(), riderId, "ACCEPTED");
    }
}
