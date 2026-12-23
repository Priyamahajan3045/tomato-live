package live.tomato;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import live.tomato.common.ApiException;
import live.tomato.dispatch.DispatchService;
import live.tomato.rider.LocationStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/** Races against a real MySQL. Skipped when DB_PASSWORD is not set. */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "DB_PASSWORD", matches = ".*")
class DispatchRaceTest {
    @Autowired
    JdbcTemplate db;
    @Autowired
    DispatchService dispatch;
    @Autowired
    LocationStore locations;

    // A different place for every test, so they do not disturb each other.
    final double lat = 10 + Math.random() * 40;
    final double lng = 10 + Math.random() * 90;

    @Test
    void acceptingOneOfferManyTimesCountsOnce() throws Exception {
        String rider = rider(2);
        String order = readyOrder();
        String offer = waitForOffer(rider);

        together(20, () -> dispatch.accept(rider, offer));

        assertEquals(1, number("SELECT active_count FROM riders WHERE id = ?", rider));
        assertEquals(1, number("SELECT COUNT(*) FROM offers WHERE status = 'ACCEPTED' AND order_id = ?", order));
    }

    @Test
    void moreOrdersThanCapacityNeverOverloadsRiders() throws Exception {
        List<String> riders = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            riders.add(rider(2));
        }
        List<String> orders = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            orders.add(readyOrder());
        }
        long end = System.currentTimeMillis() + 6000;
        together(10, () -> {
            while (System.currentTimeMillis() < end) {
                for (String rider : riders) {
                    for (DispatchService.Offer offer : dispatch.offersFor(rider)) {
                        dispatch.accept(rider, offer.offer_id());
                    }
                }
                Thread.sleep(50);
            }
            return null;
        });

        int assigned = 0;
        for (String order : orders) {
            int accepted = number("SELECT COUNT(*) FROM offers WHERE status = 'ACCEPTED' AND order_id = ?", order);
            assertTrue(accepted <= 1, "an order went to two riders");
            assigned += accepted;
        }
        for (String rider : riders) {
            assertEquals(2, number("SELECT COUNT(*) FROM orders WHERE rider_id = ?", rider));
        }
        assertEquals(10, assigned);
    }

    @Test
    void acceptingAfterTheTimeoutIsRejected() throws Exception {
        String rider = rider(1);
        readyOrder();
        String offer = waitForOffer(rider);
        db.update("UPDATE offers SET expires_at = CURRENT_TIMESTAMP(3) - INTERVAL 1 SECOND WHERE id = ?", offer);

        ApiException e = assertThrows(ApiException.class, () -> dispatch.accept(rider, offer));

        assertEquals("OFFER_EXPIRED", e.getCode());
        assertEquals(0, number("SELECT active_count FROM riders WHERE id = ?", rider));
    }

    @Test
    void databaseRefusesTwoLiveOffersForOneOrder() throws Exception {
        String rider = rider(1);
        String other = rider(1);
        String order = readyOrder();
        while (number("SELECT COUNT(*) FROM offers WHERE order_id = ?", order) == 0) {
            Thread.sleep(50);
        }
        for (String r : List.of(rider, other)) {
            assertThrows(DuplicateKeyException.class, () -> db.update("INSERT INTO offers (id, order_id, rider_id, expires_at)"
                    + " VALUES (?,?,?, CURRENT_TIMESTAMP(3))", UUID.randomUUID().toString(), order, r));
        }
    }

    String rider(int capacity) {
        String id = user("RIDER");
        db.update("INSERT INTO riders (id, capacity) VALUES (?,?)", id, capacity);
        locations.ping(id, lat, lng);
        return id;
    }

    String user(String role) {
        String id = UUID.randomUUID().toString();
        db.update("INSERT INTO users (id, role, name, lat, lng) VALUES (?,?,'Test',?,?)", id, role, lat, lng);
        return id;
    }

    String readyOrder() {
        String id = UUID.randomUUID().toString();
        db.update("INSERT INTO orders (id, customer_id, restaurant_id, status, paid, total, items, drop_lat, drop_lng,"
                        + " idempotency_key, ready_at) VALUES (?,?,?,'READY',TRUE,100,'[]',?,?,?, CURRENT_TIMESTAMP(3))",
                id, user("CUSTOMER"), user("RESTAURANT"), lat, lng, id);
        db.update("INSERT INTO dispatch_jobs (order_id, run_at) VALUES (?, CURRENT_TIMESTAMP(3))", id);
        return id;
    }

    String waitForOffer(String rider) throws Exception {
        for (int i = 0; i < 100; i++) {
            List<DispatchService.Offer> offers = dispatch.offersFor(rider);
            if (!offers.isEmpty()) {
                return offers.get(0).offer_id();
            }
            Thread.sleep(50);
        }
        throw new AssertionError("No offer arrived within 5 seconds");
    }

    /** Runs the same task on many threads. Refusals (ApiException) are expected; anything else fails the test. */
    static void together(int threads, Callable<?> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<?>> all = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            all.add(pool.submit(() -> {
                try {
                    task.call();
                } catch (ApiException expected) {
                    // Refused, for example because another thread was first.
                }
                return null;
            }));
        }
        for (Future<?> f : all) {
            f.get();
        }
        pool.shutdown();
    }

    int number(String sql, String id) {
        return db.queryForObject(sql, Integer.class, id);
    }
}
