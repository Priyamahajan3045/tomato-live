package live.tomato.auth;

import java.util.Arrays;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import live.tomato.common.ApiException;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/** Runs before every /api endpoint: checks the token, the role and the rate limit. */
@Component
public class AuthInterceptor implements HandlerInterceptor {
    private final JwtService jwt;
    private final RateLimiter limiter;

    public AuthInterceptor(JwtService jwt, RateLimiter limiter) {
        this.jwt = jwt;
        this.limiter = limiter;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (request.getDispatcherType() != DispatcherType.REQUEST
                || !(handler instanceof HandlerMethod method)
                || method.getMethodAnnotation(Public.class) != null) {
            return true;
        }
        AuthUser user = jwt.verify(token(request));
        Allow allow = method.getMethodAnnotation(Allow.class);
        if (allow != null && !Arrays.asList(allow.value()).contains(user.role())) {
            throw ApiException.forbidden("Role " + user.role() + " may not do this");
        }
        RateLimit limit = method.getMethodAnnotation(RateLimit.class);
        if (limit != null && !limiter.allow(method.getMethod().getName() + ":" + user.id(), limit.perMinute())) {
            response.setHeader("Retry-After", "60");
            throw new ApiException(429, "TOO_MANY_REQUESTS", "Slow down: at most " + limit.perMinute() + " calls per minute");
        }
        request.setAttribute(AuthUser.ATTRIBUTE, user);
        return true;
    }

    private static String token(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header != null && header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return header.substring(7).trim();
        }
        // A browser's EventSource cannot send headers, so only live tracking also accepts ?token=
        String query = request.getParameter("token");
        if (query != null && request.getMethod().equals("GET") && request.getRequestURI().endsWith("/track")) {
            return query;
        }
        throw ApiException.unauthorized("Send the header Authorization: Bearer <token>");
    }
}
