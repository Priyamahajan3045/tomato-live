package live.tomato.payment;

import java.math.BigDecimal;

import live.tomato.common.ApiException;
import live.tomato.order.Order;
import live.tomato.order.OrderChanged;
import live.tomato.order.OrderService;
import live.tomato.order.OrderStatus;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentService {
    private final JdbcTemplate db;
    private final OrderService orders;
    private final ApplicationEventPublisher events;

    public PaymentService(JdbcTemplate db, OrderService orders, ApplicationEventPublisher events) {
        this.db = db;
        this.orders = orders;
        this.events = events;
    }

    /**
     * Marks the order as paid. The event id is a primary key, so a repeated event changes
     * nothing. If anything fails, the event is not stored and the provider can send it again.
     */
    @Transactional
    public String succeeded(String eventId, String orderId, BigDecimal amount) {
        Order order = orders.lock(orderId);
        try {
            db.update("INSERT INTO payment_events (id, order_id) VALUES (?,?)", eventId, orderId);
        } catch (DuplicateKeyException e) {
            return "duplicate";
        }
        if (amount.compareTo(order.total()) != 0) {
            throw new ApiException(422, "AMOUNT_MISMATCH", "Amount does not match the order total");
        }
        if (order.paid()) {
            return "already_paid";
        }
        db.update("UPDATE orders SET paid = TRUE, paid_at = CURRENT_TIMESTAMP(3) WHERE id = ?", orderId);
        events.publishEvent(new OrderChanged(orderId));
        return order.status() == OrderStatus.CANCELLED ? "refund_needed" : "processed";
    }
}
