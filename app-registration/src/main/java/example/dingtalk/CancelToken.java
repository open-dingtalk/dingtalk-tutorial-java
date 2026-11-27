package example.dingtalk;

import java.util.concurrent.atomic.AtomicBoolean;

/** Thread-safe, one-way cancellation; does not cancel server-side registration. */
public final class CancelToken {
    private final AtomicBoolean cancelled = new AtomicBoolean();

    public void cancel() {
        cancelled.set(true);
    }

    public boolean isCancelled() {
        return cancelled.get();
    }

    @Override public String toString() {
        return "CancelToken[cancelled=" + isCancelled() + "]";
    }
}
