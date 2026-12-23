package live.tomato.order;

import java.util.Set;

/** The order state machine. Any move that is not listed here is illegal. */
public enum OrderStatus {
    PLACED, ACCEPTED, READY, PICKED_UP, DELIVERED, CANCELLED;

    private Set<OrderStatus> next() {
        return switch (this) {
            case PLACED -> Set.of(ACCEPTED, CANCELLED);
            case ACCEPTED -> Set.of(READY, CANCELLED);
            case READY -> Set.of(PICKED_UP, CANCELLED);
            case PICKED_UP -> Set.of(DELIVERED);
            case DELIVERED, CANCELLED -> Set.of();
        };
    }

    public boolean canMoveTo(OrderStatus target) {
        return next().contains(target);
    }
}
