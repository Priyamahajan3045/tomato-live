package live.tomato.order;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import live.tomato.auth.AuthUser;
import live.tomato.auth.Role;
import live.tomato.common.ApiException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrderService {
    private static final BigDecimal MAX_TOTAL = new BigDecimal("99999999.99");

    public record Created(Order order, boolean isNew) {
    }

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final ApplicationEventPublisher events;

    public OrderService(JdbcTemplate db, ObjectMapper json, ApplicationEventPublisher events) {
        this.db = db;
        this.json = json;
        this.events = events;
    }

    /**
     * Creates an order once per customer and key. The unique index one_order_per_key decides
     * the winner, so two identical requests at the same moment still give one order.
     */
    public Created create(AuthUser customer, String key, NewOrder r) {
        if (key == null || key.isBlank() || key.length() > 190) {
            throw ApiException.badRequest("Send an Idempotency-Key header (1 to 190 characters)");
        }
        String hash = sha256(toJson(r));
        List<Order> earlier = findByKey(customer.id(), key);
        if (!earlier.isEmpty()) {
            return replay(earlier.get(0), hash);
        }

        Integer restaurants = db.queryForObject(
                "SELECT COUNT(*) FROM users WHERE id = ? AND role = 'RESTAURANT'", Integer.class, r.restaurant_id());
        if (restaurants == null || restaurants == 0) {
            throw ApiException.notFound("Restaurant not found");
        }
        BigDecimal total = r.items().stream()
                .map(i -> i.price().multiply(BigDecimal.valueOf(i.qty())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.compareTo(MAX_TOTAL) > 0) {
            throw ApiException.badRequest("Order total is too large");
        }
        Order.Point drop = r.drop() == null
                ? savedLocation(customer.id())
                : new Order.Point(r.drop().lat(), r.drop().lng());

        String id = UUID.randomUUID().toString();
        try {
            db.update("INSERT INTO orders (id, customer_id, restaurant_id, total, items, drop_lat, drop_lng,"
                            + " idempotency_key, request_hash) VALUES (?,?,?,?,?,?,?,?,?)",
                    id, customer.id(), r.restaurant_id(), total, toJson(r.items()), drop.lat(), drop.lng(), key, hash);
        } catch (DuplicateKeyException e) {
            return replay(findByKey(customer.id(), key).get(0), hash);
        }
        return new Created(find(id), true);
    }

    public Order get(AuthUser user, String id) {
        Order order = find(id);
        checkAccess(user, order);
        return order;
    }

    /** The order row stays locked until commit, so two status changes can never overlap. */
    @Transactional
    public Order changeStatus(AuthUser user, String id, OrderStatus target) {
        Order order = lock(id);
        checkAccess(user, order);
        if (!order.status().canMoveTo(target)) {
            throw ApiException.conflict("ILLEGAL_TRANSITION",
                    "Order cannot go from " + order.status() + " to " + target);
        }
        checkMayMove(user, order, target);
        if (target == OrderStatus.ACCEPTED && !order.paid()) {
            throw ApiException.conflict("PAYMENT_REQUIRED", "Order is not paid yet");
        }
        if (target == OrderStatus.PICKED_UP && order.rider_id() == null) {
            throw ApiException.conflict("NO_RIDER", "No rider has accepted this order yet");
        }

        String timeColumn = target.name().toLowerCase() + "_at";
        db.update("UPDATE orders SET status = ?, " + timeColumn + " = CURRENT_TIMESTAMP(3) WHERE id = ?",
                target.name(), id);

        if (target == OrderStatus.READY) {
            db.update("INSERT INTO dispatch_jobs (order_id, run_at) VALUES (?, CURRENT_TIMESTAMP(3))", id);
        }
        if (target == OrderStatus.DELIVERED || target == OrderStatus.CANCELLED) {
            if (order.rider_id() != null) {
                db.update("UPDATE riders SET active_count = active_count - 1 WHERE id = ?", order.rider_id());
            }
        }
        if (target == OrderStatus.CANCELLED) {
            db.update("UPDATE offers SET status = 'CANCELLED' WHERE order_id = ? AND status IN ('PENDING','ACCEPTED')", id);
        }
        events.publishEvent(new OrderChanged(id));
        return find(id);
    }

    /** The newest order of this user that is still running, or else the newest one. */
    public Optional<Order> latest(AuthUser user) {
        String column = switch (user.role()) {
            case CUSTOMER -> "customer_id";
            case RESTAURANT -> "restaurant_id";
            case RIDER -> "rider_id";
            case ADMIN -> null;
        };
        if (column == null) {
            return Optional.empty();
        }
        return db.query("SELECT * FROM orders WHERE " + column + " = ?"
                + " ORDER BY status IN ('DELIVERED','CANCELLED'), created_at DESC LIMIT 1", this::map, user.id())
                .stream().findFirst();
    }

    public List<Order> recent(int hours, int limit) {
        return db.query("SELECT * FROM orders WHERE created_at > CURRENT_TIMESTAMP(3) - INTERVAL ? HOUR"
                + " ORDER BY created_at DESC LIMIT ?", this::map, hours, limit);
    }

    public Order.Point restaurantLocation(Order order) {
        return db.queryForObject("SELECT lat, lng FROM users WHERE id = ?",
                (rs, n) -> new Order.Point(rs.getDouble("lat"), rs.getDouble("lng")), order.restaurant_id());
    }

    public Order find(String id) {
        return one(db.query("SELECT * FROM orders WHERE id = ?", this::map, id));
    }

    /** Call only inside a transaction. */
    public Order lock(String id) {
        return one(db.query("SELECT * FROM orders WHERE id = ? FOR UPDATE", this::map, id));
    }

    private static void checkAccess(AuthUser user, Order order) {
        boolean allowed = switch (user.role()) {
            case ADMIN -> true;
            case CUSTOMER -> user.id().equals(order.customer_id());
            case RESTAURANT -> user.id().equals(order.restaurant_id());
            case RIDER -> user.id().equals(order.rider_id());
        };
        if (!allowed) {
            throw ApiException.forbidden("This is not your order");
        }
    }

    /**
     * Who may make a move. Cancelling: the customer only while PLACED, the restaurant until
     * it is READY, the admin until it is picked up.
     */
    private static void checkMayMove(AuthUser user, Order order, OrderStatus target) {
        Role role = user.role();
        boolean allowed = role == Role.ADMIN || switch (target) {
            case ACCEPTED, READY -> role == Role.RESTAURANT;
            case PICKED_UP, DELIVERED -> role == Role.RIDER;
            case CANCELLED -> (role == Role.CUSTOMER && order.status() == OrderStatus.PLACED)
                    || (role == Role.RESTAURANT && order.status() != OrderStatus.READY);
            case PLACED -> false;
        };
        if (!allowed) {
            throw ApiException.forbidden("Role " + role + " may not move this order to " + target);
        }
    }

    private static Created replay(Order order, String hash) {
        if (!order.requestHash().equals(hash)) {
            throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED",
                    "This Idempotency-Key was already used for a different order");
        }
        return new Created(order, false);
    }

    private List<Order> findByKey(String customerId, String key) {
        return db.query("SELECT * FROM orders WHERE customer_id = ? AND idempotency_key = ?",
                this::map, customerId, key);
    }

    private Order.Point savedLocation(String userId) {
        List<Order.Point> points = db.query(
                "SELECT lat, lng FROM users WHERE id = ? AND lat IS NOT NULL AND lng IS NOT NULL",
                (rs, n) -> new Order.Point(rs.getDouble("lat"), rs.getDouble("lng")), userId);
        if (points.isEmpty()) {
            throw ApiException.badRequest("Send drop with lat and lng");
        }
        return points.get(0);
    }

    private static Order one(List<Order> found) {
        if (found.isEmpty()) {
            throw ApiException.notFound("Order not found");
        }
        return found.get(0);
    }

    private Order map(ResultSet rs, int row) throws SQLException {
        try {
            return new Order(
                    rs.getString("id"),
                    OrderStatus.valueOf(rs.getString("status")),
                    rs.getBigDecimal("total"),
                    rs.getBoolean("paid"),
                    rs.getString("customer_id"),
                    rs.getString("restaurant_id"),
                    rs.getString("rider_id"),
                    json.readTree(rs.getString("items")),
                    new Order.Point(rs.getDouble("drop_lat"), rs.getDouble("drop_lng")),
                    time(rs, "created_at"),
                    time(rs, "paid_at"),
                    time(rs, "accepted_at"),
                    time(rs, "ready_at"),
                    time(rs, "assigned_at"),
                    time(rs, "picked_up_at"),
                    time(rs, "delivered_at"),
                    time(rs, "cancelled_at"),
                    rs.getString("request_hash"));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored items are not valid JSON", e);
        }
    }

    private static Instant time(ResultSet rs, String column) throws SQLException {
        LocalDateTime utc = rs.getObject(column, LocalDateTime.class);
        return utc == null ? null : utc.toInstant(ZoneOffset.UTC);
    }

    private String toJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
