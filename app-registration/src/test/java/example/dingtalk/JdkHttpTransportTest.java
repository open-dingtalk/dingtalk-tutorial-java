package example.dingtalk;

import example.dingtalk.RegistrationClient.*;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** Entirely in-memory HttpURLConnection fakes; no local or production sockets. */
public class JdkHttpTransportTest {
    private static class FakeConnection extends HttpURLConnection {
        final ByteArrayOutputStream sent = new ByteArrayOutputStream();
        InputStream input = new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8));
        int responseStatus = 200;
        long length = -1;
        volatile boolean disconnected;
        boolean inputOpened;
        FakeConnection() throws Exception { super(new URL("https://example.invalid")); }
        @Override public void disconnect() { disconnected = true; }
        @Override public boolean usingProxy() { return false; }
        @Override public void connect() { }
        @Override public OutputStream getOutputStream() throws IOException { return sent; }
        @Override public int getResponseCode() throws IOException { return responseStatus; }
        @Override public long getContentLengthLong() { return length; }
        @Override public InputStream getInputStream() { inputOpened = true; return input; }
        int fixedLength() { return fixedContentLength; }
    }
    private interface Call { void run(CallContext context) throws Exception; }
    private static RegistrationException invoke(Call action, CancelToken token, long total, long request) {
        RegistrationClient client = new RegistrationClient((path, body, context) -> {
            action.run(context);
            return null; // Intentionally terminate after exercising exactly one transport call.
        }, RegistrationClient.SYSTEM_CLOCK, RegistrationClient.SYSTEM_WAITER);
        try {
            client.registerApp(new Options(null, null, null, total, request), token, qr -> { }, null);
            fail("Must stop");
            return null;
        } catch (RegistrationException e) { return e; }
    }

    @Test public void fixedOriginPostStreamingNoRedirectAndResponse() throws Exception {
        FakeConnection connection = new FakeConnection();
        AtomicInteger opens = new AtomicInteger();
        AtomicReference<Response> received = new AtomicReference<>();
        JdkHttpTransport transport = new JdkHttpTransport(url -> {
            assertEquals("https://oapi.dingtalk.com/app/registration/init", url.toString());
            opens.incrementAndGet();
            return connection;
        });
        byte[] bytes = "{\"source\":\"mock\"}".getBytes(StandardCharsets.UTF_8);
        RegistrationException e = invoke(context -> received.set(transport.post("/app/registration/init", bytes, context)),
                new CancelToken(), 10000, 1000);
        assertEquals(Code.PROTOCOL_ERROR, e.code);
        assertEquals(200, received.get().status);
        assertArrayEquals("{}".getBytes(StandardCharsets.UTF_8), received.get().body);
        assertEquals("POST", connection.getRequestMethod());
        assertEquals("application/json; charset=utf-8", connection.getRequestProperty("Content-Type"));
        assertEquals("application/json", connection.getRequestProperty("Accept"));
        assertFalse(connection.getInstanceFollowRedirects());
        assertFalse(connection.getUseCaches());
        assertEquals(bytes.length, connection.fixedLength());
        assertArrayEquals(bytes, connection.sent.toByteArray());
        assertTrue(connection.getConnectTimeout() > 0 && connection.getConnectTimeout() <= 1000);
        assertTrue(connection.getReadTimeout() > 0 && connection.getReadTimeout() <= 1000);
        assertTrue(connection.disconnected);
        assertEquals(1, opens.get());
    }

    @Test public void redirectsNeverFollowOrReadBody() throws Exception {
        for (int status : new int[]{301, 302, 303, 307, 308}) {
            FakeConnection connection = new FakeConnection();
            connection.responseStatus = status;
            AtomicInteger opens = new AtomicInteger();
            JdkHttpTransport nativeTransport = new JdkHttpTransport(url -> { opens.incrementAndGet(); return connection; });
            RegistrationClient client = new RegistrationClient(nativeTransport, RegistrationClient.SYSTEM_CLOCK, RegistrationClient.SYSTEM_WAITER);
            try {
                client.registerApp(new Options(), new CancelToken(), qr -> { }, null);
                fail("Redirect must fail");
            } catch (RegistrationException e) {
                assertEquals(Code.HTTP_ERROR, e.code);
                assertEquals(Integer.valueOf(status), e.httpStatus);
            }
            assertEquals(1, opens.get());
            assertFalse(connection.getInstanceFollowRedirects());
            assertFalse(connection.inputOpened);
        }
    }

    @Test public void responseBodyLimitWithAndWithoutContentLength() throws Exception {
        for (boolean declared : new boolean[]{true, false}) {
            FakeConnection connection = new FakeConnection();
            connection.input = new ByteArrayInputStream(new byte[RegistrationClient.MAX_RESPONSE_BYTES + 1]);
            if (declared) connection.length = RegistrationClient.MAX_RESPONSE_BYTES + 1;
            JdkHttpTransport transport = new JdkHttpTransport(url -> connection);
            RegistrationException e = invoke(context -> transport.post("/app/registration/init", new byte[0], context),
                    new CancelToken(), 10000, 1000);
            assertEquals(Code.PROTOCOL_ERROR, e.code);
            if (declared) assertFalse(connection.inputOpened);
            assertTrue(connection.disconnected);
        }
    }

    @Test public void exactBodyLimitAcceptedByTransport() throws Exception {
        FakeConnection connection = new FakeConnection();
        connection.input = new ByteArrayInputStream(new byte[RegistrationClient.MAX_RESPONSE_BYTES]);
        JdkHttpTransport transport = new JdkHttpTransport(url -> connection);
        AtomicReference<Response> response = new AtomicReference<>();
        invoke(context -> response.set(transport.post("/app/registration/init", new byte[0], context)),
                new CancelToken(), 10000, 1000);
        assertNotNull(response.get());
        assertEquals(RegistrationClient.MAX_RESPONSE_BYTES, response.get().body.length);
    }

    @Test public void rawExceptionsAreNotCausesAndInitNeverRetries() throws Exception {
        FakeConnection connection = new FakeConnection() {
            @Override public OutputStream getOutputStream() throws IOException {
                throw new IOException("private-secret https://private-url");
            }
        };
        AtomicInteger opens = new AtomicInteger();
        JdkHttpTransport transport = new JdkHttpTransport(url -> { opens.incrementAndGet(); return connection; });
        RegistrationException e = invoke(context -> transport.post("/app/registration/init", new byte[0], context),
                new CancelToken(), 10000, 1000);
        assertEquals(Code.INIT_OUTCOME_UNKNOWN, e.code);
        assertNull(e.getCause());
        assertFalse(e.toString().contains("private-"));
        assertEquals(1, opens.get());
    }

    @Test public void socketTimeoutMapsToUnknownInit() throws Exception {
        FakeConnection connection = new FakeConnection() {
            @Override public int getResponseCode() throws IOException { throw new SocketTimeoutException("private-secret"); }
        };
        JdkHttpTransport transport = new JdkHttpTransport(url -> connection);
        RegistrationException e = invoke(context -> transport.post("/app/registration/init", new byte[0], context),
                new CancelToken(), 10000, 1000);
        assertEquals(Code.INIT_OUTCOME_UNKNOWN, e.code);
        assertNull(e.getCause());
    }

    private static final class BlockingConnection extends FakeConnection {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch disconnectCalled = new CountDownLatch(1);
        BlockingConnection() throws Exception {
            input = new InputStream() {
                @Override public int read() {
                    entered.countDown();
                    // Deliberately uncooperative blocking I/O, including ignoring interruption.
                    boolean done = false;
                    while (!done) {
                        try { done = release.await(2, TimeUnit.SECONDS); }
                        catch (InterruptedException ignored) { /* simulate native blocking I/O */ }
                    }
                    return -1;
                }
            };
        }
        @Override public void disconnect() {
            disconnectCalled.countDown();
            // Simulate disconnect contending on a native/JDK I/O monitor.
            try { release.await(2, TimeUnit.SECONDS); }
            catch (InterruptedException ignored) { }
            disconnected = true;
        }
    }

    @Test(timeout = 5000) public void cancellingBlockedIoReturnsWithoutWaitingForDisconnect() throws Exception {
        BlockingConnection connection = new BlockingConnection();
        CancelToken token = new CancelToken();
        JdkHttpTransport transport = new JdkHttpTransport(url -> connection);
        AtomicReference<RegistrationException> result = new AtomicReference<>();
        Thread caller = new Thread(() -> result.set(invoke(
                context -> transport.post("/app/registration/init", new byte[0], context), token, 10000, 5000)));
        try {
            caller.start();
            assertTrue(connection.entered.await(2, TimeUnit.SECONDS));
            token.cancel();
            caller.join(1000);
            assertFalse("Caller must not wait for blocked disconnect", caller.isAlive());
            assertEquals(Code.ABORTED, result.get().code);
            assertTrue(connection.disconnectCalled.await(1, TimeUnit.SECONDS));
        } finally {
            token.cancel();
            connection.release.countDown();
            caller.join(1000);
        }
    }

    @Test(timeout = 5000) public void blockedIoHonorsRequestDeadlineWithoutSocketProgress() throws Exception {
        BlockingConnection connection = new BlockingConnection();
        JdkHttpTransport transport = new JdkHttpTransport(url -> connection);
        long started = System.nanoTime();
        try {
            RegistrationException e = invoke(context -> transport.post("/app/registration/init", new byte[0], context),
                    new CancelToken(), 10000, 100);
            assertEquals(Code.INIT_OUTCOME_UNKNOWN, e.code);
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 1500);
        } finally { connection.release.countDown(); }
    }

    @Test public void fetchRobotNameIsOnePlainPollThroughTheNativeTransport() throws Exception {
        FakeConnection connection = new FakeConnection();
        connection.input = new ByteArrayInputStream(("{\"errcode\":0,\"status\":\"SUCCESS\",\"client_id\":\"mock-id\","
                + "\"client_secret\":\"mock-secret\",\"robot_name\":\"renamed\"}").getBytes(StandardCharsets.UTF_8));
        AtomicReference<String> opened = new AtomicReference<>();
        AtomicInteger opens = new AtomicInteger();
        JdkHttpTransport transport = new JdkHttpTransport(url -> { opened.set(url.toString()); opens.incrementAndGet(); return connection; });
        String name = new RegistrationClient(transport, RegistrationClient.SYSTEM_CLOCK, RegistrationClient.SYSTEM_WAITER)
                .fetchRobotName("private-device", new CancelToken());
        assertEquals("renamed", name);
        assertEquals("https://oapi.dingtalk.com/app/registration/poll", opened.get());
        assertEquals(1, opens.get());
        assertEquals("POST", connection.getRequestMethod());
        assertEquals("{\"device_code\":\"private-device\"}", connection.sent.toString("UTF-8"));
        assertTrue(connection.getReadTimeout() > 0 && connection.getReadTimeout() <= 15000);
        assertTrue(connection.disconnected);
    }

    @Test public void arbitraryPathsRejectedBeforeOpeningConnection() {
        AtomicInteger opens = new AtomicInteger();
        JdkHttpTransport transport = new JdkHttpTransport(url -> { opens.incrementAndGet(); throw new IOException(); });
        RegistrationException e = invoke(context -> transport.post("https://other.invalid", new byte[0], context),
                new CancelToken(), 10000, 1000);
        assertEquals(Code.PROTOCOL_ERROR, e.code);
        assertEquals(0, opens.get());
    }
}
