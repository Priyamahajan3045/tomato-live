package live.tomato;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Start the app with EVAL_ENABLED=true, then run this main method.
 * Default: 100 moving riders and 300 orders in 2 minutes. Arguments: riders orders seconds.
 * It accepts every offer several times at once and checks that no order got two riders.
 */
public class Simulator {
    static final int CAPACITY = 2;
    static final AtomicInteger errors = new AtomicInteger();
    static final Map<String, Set<String>> ridersOfOrder = new ConcurrentHashMap<>();
    static final Map<String, AtomicInteger> load = new ConcurrentHashMap<>();
    static final AtomicInteger maxLoad = new AtomicInteger();
    static final Set<String> delivered = ConcurrentHashMap.newKeySet();
    static final Map<String, Long> readyAt = new ConcurrentHashMap<>();
    static final List<Long> offerDelays = java.util.Collections.synchronizedList(new ArrayList<>());
    static volatile boolean running = true;

    public static void main(String[] args) throws Exception {
        int riders = args.length > 0 ? Integer.parseInt(args[0]) : 100;
        int orders = args.length > 1 ? Integer.parseInt(args[1]) : 300;
        int seconds = args.length > 2 ? Integer.parseInt(args[2]) : 120;
        double lat = 10 + Math.random() * 40;
        double lng = 10 + Math.random() * 90;

        JsonNode actors = LiveCheck.post("/api/eval/actors", null, "{\"riders\":" + riders
                + ",\"restaurants\":20,\"customers\":50,\"rider_capacity\":" + CAPACITY
                + ",\"near\":{\"lat\":" + lat + ",\"lng\":" + lng + "}}").body();
        System.out.println(riders + " riders, " + orders + " orders in " + seconds + " seconds");

        ExecutorService riderThreads = Executors.newFixedThreadPool(riders);
        for (JsonNode rider : actors.path("riders")) {
            riderThreads.submit(() -> ride(rider, lat, lng));
        }
        Thread.sleep(2000);

        ExecutorService shops = Executors.newFixedThreadPool(20);
        List<String> ids = java.util.Collections.synchronizedList(new ArrayList<>());
        for (int i = 0; i < orders; i++) {
            JsonNode shop = actors.path("restaurants").get(i % 20);
            JsonNode customer = actors.path("customers").get(i % 50);
            shops.submit(() -> guarded(() -> ids.add(order(shop, customer.path("token").asText()))));
            Thread.sleep(seconds * 1000L / orders);
        }
        shops.shutdown();
        shops.awaitTermination(1, TimeUnit.MINUTES);

        long limit = System.currentTimeMillis() + 120_000;
        while (delivered.size() < orders && System.currentTimeMillis() < limit) {
            System.out.println("delivered " + delivered.size() + " / " + orders);
            Thread.sleep(3000);
        }
        running = false;
        riderThreads.shutdown();
        riderThreads.awaitTermination(30, TimeUnit.SECONDS);

        long doubles = ridersOfOrder.values().stream().filter(s -> s.size() > 1).count();
        List<Long> sorted = offerDelays.stream().sorted().toList();
        System.out.println();
        LiveCheck.check("All orders created", ids.size(), orders);
        LiveCheck.check("All orders delivered", delivered.size(), orders);
        LiveCheck.check("Orders with two riders", doubles, 0L);
        LiveCheck.check("No rider went over capacity", maxLoad.get() <= CAPACITY, true);
        LiveCheck.check("Unexpected errors", errors.get(), 0);
        if (!sorted.isEmpty()) {
            System.out.println("READY to accepted: middle " + sorted.get(sorted.size() / 2) + " ms, slowest "
                    + sorted.get(sorted.size() - 1) + " ms");
        }
        System.out.println(LiveCheck.failed == 0 ? "\nALL PASS" : "\n" + LiveCheck.failed + " FAILED");
        System.exit(LiveCheck.failed == 0 ? 0 : 1);
    }

    static String order(JsonNode shop, String customer) throws Exception {
        String id = LiveCheck.readyOrder(shop.path("id").asText(), shop.path("token").asText(), customer);
        readyAt.put(id, System.currentTimeMillis());
        return id;
    }

    /** One rider: moves, pings every 5 seconds, accepts offers and delivers them. */
    static void ride(JsonNode rider, double lat, double lng) {
        String id = rider.path("id").asText();
        String token = rider.path("token").asText();
        double y = lat + (Math.random() - 0.5) * 0.02;
        double x = lng + (Math.random() - 0.5) * 0.02;
        long nextPing = 0;
        Map<String, Long> carrying = new ConcurrentHashMap<>();
        while (running) {
            try {
                if (System.currentTimeMillis() >= nextPing) {
                    y += (Math.random() - 0.5) * 0.002;
                    x += (Math.random() - 0.5) * 0.002;
                    LiveCheck.ping(rider, rider, y, x);
                    nextPing = System.currentTimeMillis() + 5000;
                }
                for (JsonNode offer : LiveCheck.offers(rider)) {
                    acceptThreeTimes(rider, id, offer, carrying);
                }
                for (Map.Entry<String, Long> order : carrying.entrySet()) {
                    if (System.currentTimeMillis() >= order.getValue()) {
                        deliver(token, id, order.getKey());
                        carrying.remove(order.getKey());
                    }
                }
                Thread.sleep(500);
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                errors.incrementAndGet();
                System.out.println("rider error: " + e);
            }
        }
    }

    static void acceptThreeTimes(JsonNode rider, String id, JsonNode offer, Map<String, Long> carrying) throws Exception {
        String orderId = offer.path("order_id").asText();
        var calls = new ArrayList<java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>>>();
        for (int i = 0; i < 3; i++) {
            calls.add(LiveCheck.http.sendAsync(
                    LiveCheck.request(LiveCheck.acceptPath(rider, offer), rider.path("token").asText(), ""),
                    java.net.http.HttpResponse.BodyHandlers.ofString()));
        }
        boolean won = false;
        for (var call : calls) {
            int status = call.get().statusCode();
            won |= status == 200;
            if (status >= 500) {
                errors.incrementAndGet();
            }
        }
        if (won && !carrying.containsKey(orderId)) {
            ridersOfOrder.computeIfAbsent(orderId, k -> ConcurrentHashMap.newKeySet()).add(id);
            int now = load.computeIfAbsent(id, k -> new AtomicInteger()).incrementAndGet();
            maxLoad.accumulateAndGet(now, Math::max);
            Long ready = readyAt.get(orderId);
            offerDelays.add(ready == null ? 0 : System.currentTimeMillis() - ready);
            carrying.put(orderId, System.currentTimeMillis() + 5000 + (long) (Math.random() * 15000));
        }
    }

    static void deliver(String token, String riderId, String orderId) throws Exception {
        String path = "/api/orders/" + orderId;
        // Counted down first: the server frees the slot during the DELIVERED call.
        load.get(riderId).decrementAndGet();
        if (LiveCheck.move(path, token, "PICKED_UP").status() != 200
                || LiveCheck.move(path, token, "DELIVERED").status() != 200) {
            errors.incrementAndGet();
            return;
        }
        delivered.add(orderId);
    }

    interface Task {
        void run() throws Exception;
    }

    static void guarded(Task task) {
        try {
            task.run();
        } catch (Exception e) {
            errors.incrementAndGet();
            System.out.println("order error: " + e);
        }
    }
}
