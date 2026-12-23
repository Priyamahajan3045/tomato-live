package live.tomato;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;

import live.tomato.order.OrderStatus;
import org.junit.jupiter.api.Test;

class OrderStatusTest {
    static final Set<String> LEGAL = Set.of(
            "PLACED ACCEPTED", "ACCEPTED READY", "READY PICKED_UP", "PICKED_UP DELIVERED",
            "PLACED CANCELLED", "ACCEPTED CANCELLED", "READY CANCELLED");

    @Test
    void onlyTheListedMovesAreLegal() {
        for (OrderStatus from : OrderStatus.values()) {
            for (OrderStatus to : OrderStatus.values()) {
                String move = from + " " + to;
                assertEquals(LEGAL.contains(move), from.canMoveTo(to), move);
            }
        }
    }
}
