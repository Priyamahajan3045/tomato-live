package live.tomato.dispatch;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** Background threads that empty the dispatch queue. HTTP requests never do this work. */
@Component
public class DispatchWorker implements ApplicationRunner, DisposableBean {
    private static final Logger log = LoggerFactory.getLogger(DispatchWorker.class);
    private static final long IDLE_MS = 200;
    private static final long AFTER_ERROR_MS = 1000;

    private final DispatchService dispatch;
    private final int workers;
    private final ExecutorService threads;

    public DispatchWorker(DispatchService dispatch, @Value("${app.dispatch-workers}") int workers) {
        this.dispatch = dispatch;
        this.workers = workers;
        this.threads = Executors.newFixedThreadPool(workers);
    }

    @Override
    public void run(ApplicationArguments args) {
        for (int i = 0; i < workers; i++) {
            threads.submit(this::loop);
        }
    }

    private void loop() {
        while (!Thread.currentThread().isInterrupted()) {
            long pause = 0;
            try {
                pause = dispatch.runNextJob() ? 0 : IDLE_MS;
            } catch (RuntimeException e) {
                log.error("Dispatch job failed and will be tried again", e);
                pause = AFTER_ERROR_MS;
            }
            try {
                Thread.sleep(pause);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    @Override
    public void destroy() {
        threads.shutdownNow();
    }
}
