package live.tomato.support;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.annotation.JsonAlias;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import live.tomato.auth.AuthUser;
import live.tomato.auth.RateLimit;
import live.tomato.order.Order;
import live.tomato.order.OrderService;
import live.tomato.order.OrderStatus;
import live.tomato.tracking.TrackingService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI support. The model (or a rule) only chooses a tool. The tool reads the order from the
 * database, and the sentences are built from that result, so a status can never be invented.
 */
@RestController
public class SupportController {
    private static final Pattern ORDER_ID = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", Pattern.CASE_INSENSITIVE);

    public record AskRequest(
            @JsonAlias({"message", "query", "text"}) @NotBlank @Size(max = 1000) String question,
            @JsonAlias("orderId") String order_id) {
    }

    public record ToolCall(String name, String order_id, TrackingService.View result) {
    }

    public record Answer(String answer, String order_id, OrderStatus status, String picked_by, List<ToolCall> tool_calls) {
    }

    private final OrderService orders;
    private final TrackingService tracking;
    private final ToolPicker picker;

    public SupportController(OrderService orders, TrackingService tracking, ToolPicker picker) {
        this.orders = orders;
        this.tracking = tracking;
        this.picker = picker;
    }

    @RateLimit(perMinute = 30)
    @PostMapping("/api/support/ask")
    public Answer ask(
            @Parameter(hidden = true) @RequestAttribute(AuthUser.ATTRIBUTE) AuthUser user,
            @Valid @RequestBody AskRequest body) {
        ToolPicker.Pick pick = picker.pick(body.question());
        if (pick.tool() == ToolPicker.Tool.NONE) {
            return new Answer("I can help with where your order is and why it is late. What would you like to know?",
                    null, null, pick.pickedBy(), List.of());
        }
        Order order = findOrder(user, body);
        if (order == null) {
            return new Answer("I could not find any order on your account.", null, null, pick.pickedBy(), List.of());
        }
        TrackingService.View view = tracking.view(order);
        String text = pick.tool() == ToolPicker.Tool.GET_DELAY_REASON ? explainDelay(view) : describe(view);
        return new Answer(text, order.id(), order.status(), pick.pickedBy(),
                List.of(new ToolCall(pick.tool().id(), order.id(), view)));
    }

    /** orders.get() also checks that the order belongs to the person who asks. */
    private Order findOrder(AuthUser user, AskRequest body) {
        if (body.order_id() != null && !body.order_id().isBlank()) {
            return orders.get(user, body.order_id());
        }
        Matcher inText = ORDER_ID.matcher(body.question());
        if (inText.find()) {
            return orders.get(user, inText.group().toLowerCase());
        }
        return orders.latest(user).orElse(null);
    }

    static String describe(TrackingService.View v) {
        String where = switch (v.status()) {
            case PLACED -> v.paid() ? "Your order is placed and paid. We are waiting for the restaurant to accept it."
                    : "Your order is placed, but the payment has not reached us yet.";
            case ACCEPTED -> "The restaurant has accepted your order and is preparing it.";
            case READY -> v.rider_id() == null ? "Your food is ready and we are finding a rider."
                    : "Your food is ready and a rider is on the way to the restaurant.";
            case PICKED_UP -> "Your rider has picked up the order and is on the way to you.";
            case DELIVERED -> "Your order has been delivered.";
            case CANCELLED -> "Your order was cancelled.";
        };
        boolean running = v.status() != OrderStatus.DELIVERED && v.status() != OrderStatus.CANCELLED;
        return "Status: " + v.status() + ". " + where
                + (running ? " It should reach you in about " + minutes(v.eta_minutes()) + "." : "");
    }

    static String explainDelay(TrackingService.View v) {
        if (v.status() == OrderStatus.CANCELLED) {
            return describe(v);
        }
        if (!v.late()) {
            return "Your order is not late. " + describe(v);
        }
        String verb = v.status() == OrderStatus.DELIVERED ? "Your order was late because " : "Your order is late because ";
        return verb + v.delay_reason().text() + ". " + describe(v);
    }

    private static String minutes(long n) {
        return n == 1 ? "1 minute" : n + " minutes";
    }
}
