package ac.core.service.archive;

import ac.core.common.ApiException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * Excludes concurrent work while the tenant database is being archived, reset or restored.
 *
 * <p>Archiving and loading rewrite the live database, so a request that runs in the middle of one
 * would see a half written schema. The gate is advisory for the request layer (an interceptor answers
 * {@code 503} while it is open) and exclusive for the archive endpoints themselves: a second archive
 * operation is refused instead of queued.
 */
@Component
public class MaintenanceGate {

    /** How long new requests may still arrive before the destructive step starts. */
    private static final long DRAIN_MILLIS = 250L;

    private final ReentrantLock lock = new ReentrantLock();
    private final AtomicBoolean open = new AtomicBoolean(false);
    private volatile String operation;

    /** True while the tenant data is being replaced. */
    public boolean open() {
        return open.get();
    }

    /** Name of the running operation, {@code null} when the gate is closed. */
    public String operation() {
        return operation;
    }

    /**
     * Runs one exclusive operation with the gate open.
     *
     * @param name   operation name shown to the rejected requests
     * @param action work to run
     * @param <T>    result type
     * @return result of {@code action}
     */
    public <T> T run(String name, Supplier<T> action) {
        if (!lock.tryLock()) {
            throw ApiException.conflict("Another archive operation is already running");
        }
        try {
            operation = name;
            open.set(true);
            // let the requests that are already inside finish; new ones are refused from now on
            drain();
            return action.get();
        } finally {
            open.set(false);
            operation = null;
            lock.unlock();
        }
    }

    private static void drain() {
        try {
            Thread.sleep(DRAIN_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
