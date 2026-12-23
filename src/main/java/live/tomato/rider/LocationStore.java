package live.tomato.rider;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Live rider positions, kept in memory in a grid of roughly 1 km cells.
 *
 * A ping only touches memory, so it is fast. Changed positions are saved to MySQL in one batch
 * every 2 seconds: 10 pings from a rider in that time cost one row, not ten writes.
 * A nearest-rider search looks only at the cells around the point, not at every rider.
 */
@Component
public class LocationStore implements ApplicationRunner {
    public static final long OFFLINE_AFTER_MS = 60_000;
    private static final long FORGET_AFTER_MS = 600_000;
    private static final double CELL_DEGREES = 0.01;
    private static final double KM_PER_DEGREE = 111.0;

    public record Position(double lat, double lng, long seenAtMs) {
        public boolean online() {
            return System.currentTimeMillis() - seenAtMs < OFFLINE_AFTER_MS;
        }
    }

    public record Nearby(String riderId, double distanceKm) {
    }

    private record Cell(int x, int y) {
        static Cell of(double lat, double lng) {
            return new Cell(index(lng), index(lat));
        }

        static int index(double degrees) {
            return (int) Math.floor(degrees / CELL_DEGREES);
        }
    }

    private final JdbcTemplate db;
    private final Map<String, Position> positions = new ConcurrentHashMap<>();
    private final Map<Cell, Set<String>> grid = new ConcurrentHashMap<>();
    private final Set<String> unsaved = ConcurrentHashMap.newKeySet();

    public LocationStore(JdbcTemplate db) {
        this.db = db;
    }

    public void ping(String riderId, double lat, double lng) {
        put(riderId, new Position(lat, lng, System.currentTimeMillis()));
        unsaved.add(riderId);
    }

    /** Last position, or null if this rider never sent one. */
    public Position get(String riderId) {
        return positions.get(riderId);
    }

    /** Online riders inside the radius, nearest first. */
    public List<Nearby> nearest(double lat, double lng, double radiusKm) {
        List<Nearby> found = new ArrayList<>();
        for (String id : candidates(lat, lng, radiusKm)) {
            Position p = positions.get(id);
            if (p != null && p.online()) {
                double km = Geo.distanceKm(lat, lng, p.lat(), p.lng());
                if (km <= radiusKm) {
                    found.add(new Nearby(id, km));
                }
            }
        }
        found.sort(Comparator.comparingDouble(Nearby::distanceKm));
        return found;
    }

    private Collection<String> candidates(double lat, double lng, double radiusKm) {
        double latSpan = radiusKm / KM_PER_DEGREE * 1.01;
        double lngSpan = latSpan / Math.max(0.01, Math.cos(Math.toRadians(lat)));
        int fromX = Cell.index(lng - lngSpan);
        int toX = Cell.index(lng + lngSpan);
        int fromY = Cell.index(lat - latSpan);
        int toY = Cell.index(lat + latSpan);
        long cells = (long) (toX - fromX + 1) * (toY - fromY + 1);
        // Few riders, or a search next to a pole or the date line: checking everyone is simpler.
        if (cells >= positions.size() || lng - lngSpan < -180 || lng + lngSpan > 180 || Math.abs(lat) > 85) {
            return positions.keySet();
        }
        List<String> ids = new ArrayList<>();
        for (int x = fromX; x <= toX; x++) {
            for (int y = fromY; y <= toY; y++) {
                ids.addAll(grid.getOrDefault(new Cell(x, y), Set.of()));
            }
        }
        return ids;
    }

    /** compute() runs one update at a time per rider, so grid and position always agree. */
    private void put(String riderId, Position next) {
        positions.compute(riderId, (id, old) -> {
            Cell to = Cell.of(next.lat(), next.lng());
            Cell from = old == null ? null : Cell.of(old.lat(), old.lng());
            if (!to.equals(from)) {
                grid.computeIfAbsent(to, c -> ConcurrentHashMap.newKeySet()).add(id);
                if (from != null) {
                    grid.get(from).remove(id);
                }
            }
            return next;
        });
    }

    @Scheduled(fixedDelay = 2000)
    public void save() {
        List<String> ids = new ArrayList<>(unsaved);
        if (ids.isEmpty()) {
            return;
        }
        unsaved.removeAll(ids);
        List<Object[]> rows = new ArrayList<>();
        for (String id : ids) {
            Position p = positions.get(id);
            if (p != null) {
                rows.add(new Object[]{id, p.lat(), p.lng(), p.seenAtMs()});
            }
        }
        try {
            db.batchUpdate("INSERT INTO rider_locations (rider_id, lat, lng, seen_at_ms) VALUES (?,?,?,?)"
                    + " ON DUPLICATE KEY UPDATE lat = VALUES(lat), lng = VALUES(lng), seen_at_ms = VALUES(seen_at_ms)", rows);
        } catch (RuntimeException e) {
            unsaved.addAll(ids);
            throw e;
        }
    }

    /** Drops riders who have been silent for a long time, so memory does not grow forever. */
    @Scheduled(fixedDelay = 60_000)
    public void forgetSilentRiders() {
        long limit = System.currentTimeMillis() - FORGET_AFTER_MS;
        for (String riderId : positions.keySet()) {
            positions.computeIfPresent(riderId, (id, p) -> {
                if (p.seenAtMs() >= limit) {
                    return p;
                }
                grid.get(Cell.of(p.lat(), p.lng())).remove(id);
                return null;
            });
        }
    }

    /** After a restart, load the riders who were recently active. */
    @Override
    public void run(ApplicationArguments args) {
        db.query("SELECT rider_id, lat, lng, seen_at_ms FROM rider_locations WHERE seen_at_ms > ?",
                (rs, n) -> {
                    Position saved = new Position(rs.getDouble("lat"), rs.getDouble("lng"), rs.getLong("seen_at_ms"));
                    String id = rs.getString("rider_id");
                    if (positions.get(id) == null) {
                        put(id, saved);
                    }
                    return id;
                }, System.currentTimeMillis() - FORGET_AFTER_MS);
    }
}
