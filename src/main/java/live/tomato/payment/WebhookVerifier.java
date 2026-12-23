package live.tomato.payment;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import live.tomato.common.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Checks the header X-Signature: t=(unix seconds),v1=(hex HMAC-SHA256 of "t.rawBody"). */
@Component
public class WebhookVerifier {
    private static final long TOLERANCE_SECONDS = 300;

    private final byte[] secret;

    public WebhookVerifier(@Value("${app.webhook-secret}") String secret) {
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    public void verify(String header, byte[] rawBody) {
        String time = null;
        List<String> signatures = new ArrayList<>();
        for (String part : header == null ? new String[0] : header.split(",")) {
            String[] pair = part.trim().split("=", 2);
            if (pair.length == 2 && pair[0].equals("t")) {
                time = pair[1];
            } else if (pair.length == 2 && pair[0].equals("v1")) {
                signatures.add(pair[1]);
            }
        }
        if (time == null || signatures.isEmpty()) {
            throw invalid("X-Signature header is missing or malformed");
        }
        byte[] expected = hmac(time, rawBody);
        // isEqual takes the same time for right and wrong values, so it leaks nothing.
        if (signatures.stream().noneMatch(s -> MessageDigest.isEqual(expected, decode(s)))) {
            throw invalid("Signature does not match");
        }
        if (Math.abs(Instant.now().getEpochSecond() - seconds(time)) > TOLERANCE_SECONDS) {
            throw invalid("Signature is too old");
        }
    }

    private byte[] hmac(String time, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            mac.update((time + ".").getBytes(StandardCharsets.UTF_8));
            return mac.doFinal(rawBody);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] decode(String hex) {
        try {
            return HexFormat.of().parseHex(hex);
        } catch (IllegalArgumentException e) {
            return new byte[0];
        }
    }

    private static long seconds(String time) {
        try {
            return Long.parseLong(time);
        } catch (NumberFormatException e) {
            throw invalid("Signature time is not a number");
        }
    }

    private static ApiException invalid(String message) {
        return new ApiException(401, "INVALID_SIGNATURE", message);
    }
}
