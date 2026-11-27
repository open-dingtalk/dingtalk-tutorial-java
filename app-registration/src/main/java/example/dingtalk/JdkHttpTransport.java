package example.dingtalk;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import example.dingtalk.RegistrationClient.CallContext;
import example.dingtalk.RegistrationClient.Response;

/** Java 8 native HTTP; fixed origin, no redirects and no application-level retries. */
public final class JdkHttpTransport implements RegistrationClient.Transport {
    // Package-private seam only for offline tests, not an alternate endpoint option.
    interface ConnectionFactory { HttpURLConnection open(URL url) throws Exception; }
    private final ConnectionFactory connections;

    public JdkHttpTransport() {
        this(url -> (HttpURLConnection) url.openConnection());
    }
    JdkHttpTransport(ConnectionFactory connections) { this.connections = connections; }

    @Override public Response post(String path, byte[] body, CallContext context) throws Exception {
        context.check();
        if (!("/app/registration/init".equals(path) || "/app/registration/begin".equals(path)
                || "/app/registration/poll".equals(path))) throw context.protocolError();
        AtomicReference<HttpURLConnection> active = new AtomicReference<>();
        FutureTask<Response> work = new FutureTask<>(() -> {
            HttpURLConnection connection = null;
            try {
                context.check();
                connection = connections.open(new URL(RegistrationClient.ORIGIN + path));
                active.set(connection);
                context.check();
                connection.setInstanceFollowRedirects(false);
                connection.setRequestMethod("POST");
                connection.setUseCaches(false);
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                connection.setRequestProperty("Accept", "application/json");
                // Streaming mode disables HttpURLConnection's buffered POST auth/redirect/retry replay.
                connection.setFixedLengthStreamingMode(body.length);
                connection.setConnectTimeout(timeout(context));
                connection.setReadTimeout(timeout(context));
                try (OutputStream output = connection.getOutputStream()) {
                    context.check();
                    output.write(body);
                }
                context.check();
                int status = connection.getResponseCode();
                if (status < 200 || status >= 300) return new Response(status, new byte[0]);
                if (connection.getContentLengthLong() > RegistrationClient.MAX_RESPONSE_BYTES)
                    throw context.protocolError();
                try (InputStream input = connection.getInputStream();
                     ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[8192];
                    int count;
                    while (true) {
                        context.check();
                        count = input.read(buffer);
                        if (count == -1) break;
                        if (output.size() > RegistrationClient.MAX_RESPONSE_BYTES - count)
                            throw context.protocolError();
                        output.write(buffer, 0, count);
                    }
                    context.check();
                    return new Response(status, output.toByteArray());
                }
            } catch (SocketTimeoutException ignored) {
                throw context.requestTimeout();
            } finally {
                if (connection != null) {
                    active.compareAndSet(connection, null);
                    connection.disconnect();
                }
            }
        });
        Thread worker = daemon(work, "registration-http");
        worker.start();
        boolean completed = false;
        try {
            for (;;) {
                context.check();
                try {
                    Response response = work.get(Math.max(1, Math.min(25, context.remainingMillis())), TimeUnit.MILLISECONDS);
                    context.check();
                    completed = true;
                    return response;
                } catch (TimeoutException ignored) {
                    // Short waits ensure cancellation/deadlines do not depend on socket read progress.
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof RegistrationClient.RegistrationException)
                        throw (RegistrationClient.RegistrationException) cause;
                    // Never expose the original exception, URL, or response through a cause chain.
                    throw new SafeTransportException();
                }
            }
        } finally {
            if (!completed) {
                work.cancel(true);
                HttpURLConnection connection = active.getAndSet(null);
                // disconnect() itself may block on a JDK socket monitor; never block the caller on it.
                if (connection != null) daemon(() -> {
                    try { connection.disconnect(); } catch (Throwable ignored) { /* no logging */ }
                }, "registration-disconnect").start();
            }
        }
    }

    private static int timeout(CallContext context) {
        return (int) Math.max(1, Math.min(Integer.MAX_VALUE, context.remainingMillis()));
    }
    private static Thread daemon(Runnable action, String name) {
        Thread thread = new Thread(action, name);
        thread.setDaemon(true);
        return thread;
    }
    private static final class SafeTransportException extends Exception {
        private static final long serialVersionUID = 1L;
        SafeTransportException() { super("HTTP transport failed", null, false, false); }
    }
}
