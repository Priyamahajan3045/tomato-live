package live.tomato.auth;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Counts calls per key in one-minute windows. */
@Component
public class RateLimiter {
    private static final long WINDOW_MS = 60_000;

    private record Window(long startedAt, int calls) {
        boolean over() {
            return System.currentTimeMillis() - startedAt >= WINDOW_MS;
        }
    }

    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    public boolean allow(String key, int perMinute) {
        Window now = windows.compute(key, (k, w) -> w == null || w.over()
                ? new Window(System.currentTimeMillis(), 1)
                : new Window(w.startedAt(), w.calls() + 1));
        return now.calls() <= perMinute;
    }

    @Scheduled(fixedDelay = WINDOW_MS)
    public void forgetOldWindows() {
        windows.values().removeIf(Window::over);
    }
}
