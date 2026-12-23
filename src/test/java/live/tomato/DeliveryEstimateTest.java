package live.tomato;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;

import live.tomato.order.Order;
import live.tomato.order.OrderStatus;
import live.tomato.rider.LocationStore.Position;
import live.tomato.tracking.DelayReason;
import live.tomato.tracking.DeliveryEstimate;
import org.junit.jupiter.api.Test;

/** Times are minutes after the order was placed; null means "has not happened". */
class DeliveryEstimateTest {
    static final Order.Point SHOP = new Order.Point(18.52, 73.85);
    static final Instant PLACED = Instant.now().minusSeconds(100 * 60);

    @Test
    void newOrderIsOnTime() {
        DeliveryEstimate e = estimate(OrderStatus.PLACED, 1, 0, null, null, null, null, null, null);
        assertFalse(e.late());
        assertEquals(DelayReason.NONE, e.reason());
        assertTrue(e.eta().toMinutes() >= 25 && e.eta().toMinutes() <= 45);
    }

    @Test
    void restaurantNeverAccepts() {
        assertLate(DelayReason.RESTAURANT_SLOW_TO_ACCEPT, estimate(OrderStatus.PLACED, 40, 0, null, null, null, null, null, null));
    }

    @Test
    void paymentIsMissing() {
        assertLate(DelayReason.PAYMENT_PENDING, estimate(OrderStatus.PLACED, 40, null, null, null, null, null, null, null));
    }

    @Test
    void kitchenIsSlow() {
        assertLate(DelayReason.KITCHEN_SLOW, estimate(OrderStatus.ACCEPTED, 50, 0, 2, null, null, null, null, null));
    }

    @Test
    void noRiderIsFree() {
        assertLate(DelayReason.NO_RIDER_AVAILABLE, estimate(OrderStatus.READY, 60, 0, 2, 15, null, null, null, null));
    }

    @Test
    void riderNeverReachesTheRestaurant() {
        assertLate(DelayReason.RIDER_SLOW_TO_PICK_UP, estimate(OrderStatus.READY, 60, 0, 2, 15, 16, null, null, onlineRider()));
    }

    @Test
    void riderPhoneIsSilent() {
        Position silent = new Position(18.52, 73.85, System.currentTimeMillis() - 90_000);
        assertLate(DelayReason.RIDER_OFFLINE, estimate(OrderStatus.PICKED_UP, 60, 0, 2, 15, 16, 20, null, silent));
    }

    @Test
    void tripTakesTooLong() {
        assertLate(DelayReason.SLOW_TRIP, estimate(OrderStatus.PICKED_UP, 60, 0, 2, 15, 16, 20, null, onlineRider()));
    }

    @Test
    void deliveredLateKeepsItsReason() {
        DeliveryEstimate e = estimate(OrderStatus.DELIVERED, 90, 0, 2, 50, 51, 55, 60, null);
        assertLate(DelayReason.KITCHEN_SLOW, e);
        assertEquals(0, e.eta().toSeconds());
    }

    @Test
    void cancelledOrderHasNoEta() {
        DeliveryEstimate e = estimate(OrderStatus.CANCELLED, 90, 0, null, null, null, null, null, null);
        assertNull(e.eta());
        assertFalse(e.late());
    }

    static Position onlineRider() {
        return new Position(18.52, 73.85, System.currentTimeMillis());
    }

    static void assertLate(DelayReason reason, DeliveryEstimate e) {
        assertTrue(e.late());
        assertEquals(reason, e.reason());
    }

    static DeliveryEstimate estimate(OrderStatus status, int now, Integer paid, Integer accepted, Integer ready,
                                     Integer assigned, Integer pickedUp, Integer delivered, Position rider) {
        Order order = new Order("o", status, BigDecimal.TEN, paid != null, "c", "r", assigned == null ? null : "rider",
                null, new Order.Point(18.53, 73.86), PLACED, at(paid), at(accepted), at(ready), at(assigned),
                at(pickedUp), at(delivered), null, "");
        return DeliveryEstimate.of(order, SHOP, rider, at(now));
    }

    static Instant at(Integer minutes) {
        return minutes == null ? null : PLACED.plusSeconds(minutes * 60L);
    }
}
