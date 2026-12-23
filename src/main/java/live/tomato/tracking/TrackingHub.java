package live.tomato.tracking;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

import live.tomato.order.Order;
import live.tomato.order.OrderChanged;
import live.tomato.order.OrderService;
import live.tomato.order.OrderStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Keeps the open tracking streams and pushes a fresh view when the order changes or its rider
 * moves. Pushing happens on other threads, so a slow customer never slows down a rider's ping.
 * If changes come faster than they can be sent, they are merged into one push of the newest state.
 */
@Component
public class TrackingHub implements DisposableBean {
    private static final Logger log = LoggerFactory.getLogger(TrackingHub.class);
    private static final long STREAM_MS = 2 * 60 * 60 * 1000L;

    private static final class Channel {
        final String orderId;
        final List<SseEmitter> clients = new CopyOnWriteArrayList<>();
        final AtomicBoolean queued = new AtomicBoolean();
        final ReentrantLock lock = new ReentrantLock();
        String riderId;

        Channel(String orderId) {
            this.orderId = orderId;
        }
    }

    private final OrderService orders;
    private final TrackingService tracking;
    private final Map<String, Channel> channels = new ConcurrentHashMap<>();
    private final Map<String, Set<Channel>> byRider = new ConcurrentHashMap<>();
    private final ExecutorService pushes = Executors.newVirtualThreadPerTaskExecutor();

    public TrackingHub(OrderService orders, TrackingService tracking) {
        this.orders = orders;
        this.tracking = tracking;
    }

    public SseEmitter subscribe(String orderId) {
        SseEmitter client = new SseEmitter(STREAM_MS);
        Channel channel = channels.compute(orderId, (id, existing) -> {
            Channel c = existing == null ? new Channel(id) : existing;
            c.clients.add(client);
            return c;
        });
        client.onCompletion(() -> remove(channel, client));
        client.onTimeout(client::complete);
        push(channel);
        return client;
    }

    /** Runs only after the database commit, so customers never see a change that was undone. */
    @TransactionalEventListener
    public void orderChanged(OrderChanged event) {
        Channel channel = channels.get(event.orderId());
        if (channel != null) {
            push(channel);
        }
    }

    public void riderMoved(String riderId) {
        byRider.getOrDefault(riderId, Set.of()).forEach(this::push);
    }

    /** Keeps the ETA fresh and the connection open even when nothing happens. */
    @Scheduled(fixedDelay = 10_000)
    public void refreshAll() {
        channels.values().forEach(this::push);
    }

    private void push(Channel channel) {
        if (channel.queued.compareAndSet(false, true)) {
            pushes.submit(() -> send(channel));
        }
    }

    private void send(Channel channel) {
        channel.lock.lock();
        try {
            channel.queued.set(false);
            Order order = orders.find(channel.orderId);
            followRider(channel, order.rider_id());
            TrackingService.View view = tracking.view(order);
            boolean finished = order.status() == OrderStatus.DELIVERED || order.status() == OrderStatus.CANCELLED;
            for (SseEmitter client : channel.clients) {
                try {
                    client.send(view, MediaType.APPLICATION_JSON);
                    if (finished) {
                        client.complete();
                    }
                } catch (IOException | IllegalStateException e) {
                    remove(channel, client);
                }
            }
        } catch (RuntimeException e) {
            log.error("Could not push tracking for order " + channel.orderId, e);
        } finally {
            channel.lock.unlock();
        }
    }

    private void followRider(Channel channel, String riderId) {
        if (riderId != null && !riderId.equals(channel.riderId)) {
            channel.riderId = riderId;
            byRider.compute(riderId, (id, set) -> {
                Set<Channel> s = set == null ? ConcurrentHashMap.newKeySet() : set;
                s.add(channel);
                return s;
            });
        }
    }

    private void remove(Channel channel, SseEmitter client) {
        channel.clients.remove(client);
        Channel left = channels.computeIfPresent(channel.orderId, (id, c) -> c.clients.isEmpty() ? null : c);
        if (left == null && channel.riderId != null) {
            byRider.computeIfPresent(channel.riderId, (id, set) -> {
                set.remove(channel);
                return set.isEmpty() ? null : set;
            });
        }
    }

    @Override
    public void destroy() {
        channels.values().forEach(c -> c.clients.forEach(SseEmitter::complete));
        pushes.shutdownNow();
    }
}
