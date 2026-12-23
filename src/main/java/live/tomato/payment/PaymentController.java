package live.tomato.payment;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import live.tomato.auth.Public;
import live.tomato.common.ApiException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Public because the payment provider has no login: the signature proves who is calling. */
@RestController
public class PaymentController {
    private final WebhookVerifier verifier;
    private final PaymentService payments;
    private final ObjectMapper json;

    public PaymentController(WebhookVerifier verifier, PaymentService payments, ObjectMapper json) {
        this.verifier = verifier;
        this.payments = payments;
        this.json = json;
    }

    @Public
    @PostMapping("/api/payments/webhook")
    public Map<String, String> webhook(
            @RequestHeader(name = "X-Signature", required = false) String signature,
            @RequestBody byte[] rawBody) {
        verifier.verify(signature, rawBody);

        JsonNode event;
        try {
            event = json.readTree(rawBody);
        } catch (IOException e) {
            throw ApiException.badRequest("Body is not valid JSON");
        }
        if (!"payment.succeeded".equals(event.path("type").asText())) {
            return Map.of("result", "ignored");
        }
        String eventId = event.path("id").asText("");
        String orderId = event.path("data").path("order_id").asText("");
        if (eventId.isBlank() || eventId.length() > 190 || orderId.isBlank()) {
            throw ApiException.badRequest("id and data.order_id are required");
        }
        return Map.of("result", payments.succeeded(eventId, orderId, amount(event)));
    }

    private static BigDecimal amount(JsonNode event) {
        try {
            return new BigDecimal(event.path("data").path("amount").asText(""));
        } catch (NumberFormatException e) {
            throw ApiException.badRequest("data.amount must be a number");
        }
    }
}
