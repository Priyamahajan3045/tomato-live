package live.tomato.order;

/** Published when an order is paid, gets a rider or changes status. */
public record OrderChanged(String orderId) {
}
