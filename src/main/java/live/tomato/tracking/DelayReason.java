package live.tomato.tracking;

public enum DelayReason {
    NONE("it is on time"),
    PAYMENT_PENDING("the payment took a long time"),
    RESTAURANT_SLOW_TO_ACCEPT("the restaurant took a long time to accept it"),
    KITCHEN_SLOW("the kitchen is taking longer than usual"),
    NO_RIDER_AVAILABLE("no rider was free nearby"),
    RIDER_SLOW_TO_PICK_UP("the rider is taking longer than usual to reach the restaurant"),
    RIDER_OFFLINE("we have lost contact with the rider's phone"),
    SLOW_TRIP("the trip to you is taking longer than usual");

    private final String text;

    DelayReason(String text) {
        this.text = text;
    }

    public String text() {
        return text;
    }
}
