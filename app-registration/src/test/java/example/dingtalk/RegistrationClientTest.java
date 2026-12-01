package example.dingtalk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import example.dingtalk.RegistrationClient.*;
import org.junit.Test;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;

import static org.junit.Assert.*;

public class RegistrationClientTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String INIT = "{\"errcode\":0,\"nonce\":\"private-nonce\",\"expires_in\":60}";
    private static final String BEGIN = "{\"errcode\":0,\"device_code\":\"private-device\",\"user_code\":\"private-user\","
            + "\"verification_uri\":\"https://example.invalid/verify\","
            + "\"verification_uri_complete\":\"https://example.invalid/verify?code=private-qr\",\"expires_in\":3600,\"interval\":1}";
    private static final String SUCCESS = "{\"errcode\":0,\"status\":\"SUCCESS\",\"client_id\":\"private-id\",\"client_secret\":\"private-secret\"}";
    private static final String SUCCESS_IDENTITIES = "{\"errcode\":0,\"status\":\"SUCCESS\",\"client_id\":\"private-id\","
            + "\"client_secret\":\"private-secret\",\"user_id\":\"private-user\",\"corp_id\":\"private-corp\"}";
    private static final QrCallback NO_QR = qr -> { };

    private static final class FakeClock implements Clock {
        long now = 1000;
        long wall = 1700000000000L;
        public long monotonicMillis() { return now; }
        public long unixMillis() { return wall; }
        void advance(long millis) { now += millis; wall += millis; }
    }
    private interface Action { Response run(CallContext context) throws Exception; }
    private static final class Fixture {
        final FakeClock clock = new FakeClock();
        final CancelToken token = new CancelToken();
        final Deque<Action> actions = new ArrayDeque<>();
        final List<String> paths = new ArrayList<>();
        final List<JsonNode> bodies = new ArrayList<>();
        final List<Long> starts = new ArrayList<>();
        final List<Long> waits = new ArrayList<>();
        final List<Status> statuses = new ArrayList<>();
        final List<QrInfo> qrs = new ArrayList<>();
        boolean inFlight;
        final Transport transport = (path, body, context) -> {
            context.check();
            assertFalse("No concurrent requests", inFlight);
            inFlight = true;
            try {
                paths.add(path);
                bodies.add(JSON.readTree(body));
                starts.add(clock.now);
                assertFalse("Unexpected request (retry?)", actions.isEmpty());
                Response response = actions.removeFirst().run(context);
                context.check();
                return response;
            } finally { inFlight = false; }
        };
        final Waiter waiter = (millis, context) -> {
            assertFalse(inFlight);
            waits.add(millis);
            context.check();
            clock.advance(millis);
            context.check();
        };
        RegistrationClient client() { return new RegistrationClient(transport, clock, waiter); }
        Fixture reply(String json) { return reply(json, 0); }
        Fixture reply(String json, long duration) {
            actions.add(context -> { clock.advance(duration); context.check(); return response(200, json); });
            return this;
        }
        Fixture standard() { return reply(INIT).reply(BEGIN).reply(SUCCESS); }
        Credentials run() { return run(new Options()); }
        Credentials run(Options options) { return client().registerApp(options, token, qrs::add, statuses::add); }
    }
    private static Response response(int status, String body) {
        return new Response(status, body.getBytes(StandardCharsets.UTF_8));
    }
    private static RegistrationException fails(Code code, String stage, Runnable action) {
        try { action.run(); fail("Expected " + code); return null; }
        catch (RegistrationException e) {
            assertEquals(code, e.code);
            assertEquals(stage, e.stage);
            assertNull(e.getCause());
            assertEquals(0, e.getSuppressed().length);
            return e;
        }
    }
    private static String state(String state) { return "{\"errcode\":0,\"status\":\"" + state + "\"}"; }
    private static Options opts(String mode, String url) { return new Options(null, mode, url, 7200000, 15000); }

    @Test public void streamSuccessAndExactBodies() {
        Fixture f = new Fixture().standard();
        Credentials credentials = f.run();
        assertEquals("private-id", credentials.clientId);
        assertEquals("private-secret", credentials.clientSecret);
        assertEquals("STREAM", credentials.mode);
        assertNull(credentials.agentId);
        assertEquals(Arrays.asList("/app/registration/init", "/app/registration/begin", "/app/registration/poll"), f.paths);
        assertEquals(0, f.bodies.get(0).size());
        assertEquals(2, f.bodies.get(1).size());
        assertEquals("private-nonce", f.bodies.get(1).get("nonce").asText());
        assertEquals("STREAM", f.bodies.get(1).get("mode").asText());
        assertEquals(1, f.bodies.get(2).size());
        assertEquals("private-device", f.bodies.get(2).get("device_code").asText());
        assertEquals(Arrays.asList(1000L), f.waits);
        assertEquals(1, f.qrs.size());
        assertEquals("https://example.invalid/verify?code=private-qr", f.qrs.get(0).url);
        assertEquals("https://example.invalid/verify", f.qrs.get(0).verificationUri);
        assertEquals("private-user", f.qrs.get(0).userCode);
        assertEquals(3600, f.qrs.get(0).expiresIn);
        assertEquals(1700003600000L, f.qrs.get(0).expiresAt);
        assertEquals(Arrays.asList(Status.SUCCESS), f.statuses);
        assertNull(credentials.userId);
        assertNull(credentials.corpId);
    }

    @Test public void successReturnsOptionalUserIdAndCorpIdWithoutDerivingThem() {
        Credentials result = successWith(",\"user_id\":\"  staff-007  \",\"corp_id\":\"org-001\"").run();
        assertEquals("  staff-007  ", result.userId);
        assertEquals("org-001", result.corpId);
        assertEquals("private-device", result.deviceCode);
        assertEquals("private-id", result.clientId);
    }

    @Test public void missingNullOrBlankUserIdAndCorpIdStayNull() {
        for (String fragment : Arrays.asList("", ",\"user_id\":null,\"corp_id\":null",
                ",\"user_id\":\"\",\"corp_id\":\"\"", ",\"user_id\":\"  \",\"corp_id\":\"\\t\\r\\n\"")) {
            Credentials result = successWith(fragment).run();
            assertNull(fragment, result.userId);
            assertNull(fragment, result.corpId);
        }
        assertEquals("staff-007", successWith(",\"user_id\":\"staff-007\"").run().userId);
        assertNull(successWith(",\"user_id\":\"staff-007\"").run().corpId);
        assertEquals("org-001", successWith(",\"corp_id\":\"org-001\"").run().corpId);
        assertNull(successWith(",\"corp_id\":\"org-001\"").run().userId);
    }

    @Test public void nonStringUserIdAndCorpIdArePollProtocolErrors() {
        for (String field : Arrays.asList("user_id", "corp_id")) {
            for (String value : Arrays.asList("123", "true", "{}", "[]")) {
                Fixture f = successWith(",\"" + field + "\":" + value);
                RegistrationException e = fails(Code.PROTOCOL_ERROR, "poll", f::run);
                assertTrue(f.statuses.isEmpty());
                assertSafe(e);
            }
        }
    }

    @Test public void nonSuccessUserIdAndCorpIdAreIgnoredAndSuccessToStringStaysRedacted() {
        Fixture f = new Fixture().reply(INIT).reply(BEGIN)
                .reply("{\"errcode\":0,\"status\":\"WAITING\",\"user_id\":123,\"corp_id\":{}}")
                .reply("{\"errcode\":0,\"status\":\"SCANNED\",\"user_id\":\"private-user\",\"corp_id\":\"private-corp\"}")
                .reply(SUCCESS_IDENTITIES);
        Credentials result = f.run();
        assertEquals("private-user", result.userId);
        assertEquals("private-corp", result.corpId);
        assertEquals("Credentials[redacted]", result.toString());
        assertFalse(result.toString().contains("private-user"));
        assertFalse(result.toString().contains("private-corp"));
        for (String terminal : Arrays.asList("FAIL", "EXPIRED")) {
            Fixture g = new Fixture().reply(INIT).reply(BEGIN)
                    .reply(state(terminal).replace("}", ",\"user_id\":\"private-user\",\"corp_id\":\"private-corp\"}"));
            RegistrationException e = fails("FAIL".equals(terminal)
                    ? Code.REGISTRATION_FAILED : Code.SESSION_EXPIRED, "poll", g::run);
            assertSafe(e);
        }
    }

    @Test public void httpsSuccessSourceAndStringIds() {
        Fixture f = new Fixture().reply(INIT).reply(BEGIN).reply(SUCCESS.replace("}",
                ",\"mode\":\"HTTPS\",\"agent_id\":\"00012\",\"robot_code\":\"r\",\"unified_app_id\":\"9007199254740993\"}"));
        String url = "https://callback.example.invalid/path?q=x";
        Credentials result = f.run(new Options("example", "HTTPS", url, 900000, 10000));
        assertEquals("00012", result.agentId);
        assertEquals("9007199254740993", result.unifiedAppId);
        assertEquals("r", result.robotCode);
        assertEquals("HTTPS", result.mode);
        assertEquals("example", f.bodies.get(0).get("source").asText());
        assertEquals(3, f.bodies.get(1).size());
        assertEquals(url, f.bodies.get(1).get("outgoing_url").asText());
    }

    @Test public void modeDefaultCanBeNull() {
        Fixture f = new Fixture().standard();
        assertEquals("STREAM", f.run(opts(null, null)).mode);
    }

    @Test public void invalidOptionsSendNoRequests() {
        List<Options> bad = Arrays.asList(null, opts("bad", null), opts("stream", null), opts("STREAM", "https://x.invalid"),
                opts("HTTPS", null), opts("HTTPS", "http://x.invalid"), opts("HTTPS", "https://user:secret@x.invalid"),
                opts("HTTPS", "https://user@x.invalid"), opts("HTTPS", "https:///path"), opts("HTTPS", "https://x.invalid:99999"),
                opts("HTTPS", "not a url"), opts("HTTPS", "https://x.invalid/\n"),
                new Options(null, null, null, 0, 1), new Options(null, null, null, -1, 1),
                new Options(null, null, null, 1, 0), new Options(null, null, null, Long.MAX_VALUE, 1));
        for (Options options : bad) {
            Fixture f = new Fixture();
            fails(Code.INVALID_OPTIONS, "validate", () -> f.run(options));
            assertTrue(f.paths.isEmpty());
        }
        Fixture f = new Fixture();
        fails(Code.INVALID_OPTIONS, "validate", () -> f.client().registerApp(new Options(), f.token, null, null));
        fails(Code.INVALID_OPTIONS, "validate", () -> f.client().registerApp(new Options(), null, NO_QR, null));
        fails(Code.INVALID_OPTIONS, "validate", () -> new RegistrationClient(null, f.clock, f.waiter));
        assertTrue(f.paths.isEmpty());
    }

    @Test public void preCancelledSendsNoRequests() {
        Fixture f = new Fixture();
        f.token.cancel();
        fails(Code.ABORTED, "validate", f::run);
        assertTrue(f.paths.isEmpty());
    }

    @Test public void allIntermediateStatesDuplicatesAndNonLinearTransitions() {
        Fixture f = new Fixture().reply(INIT).reply(BEGIN);
        for (String status : Arrays.asList("WAITING", "WAITING", "SCANNED", "CREATING", "SELECTING", "SELECTING", "CREATING", "PUBLISHING", "APPROVING"))
            f.reply(state(status), 200);
        f.reply(SUCCESS, 200);
        f.run();
        assertEquals(Arrays.asList(Status.WAITING, Status.SCANNED, Status.CREATING, Status.SELECTING,
                Status.CREATING, Status.PUBLISHING, Status.APPROVING, Status.SUCCESS), f.statuses);
        assertEquals(12, f.paths.size());
        for (int i = 3; i < f.starts.size(); i++) assertEquals(1200, (long) f.starts.get(i) - f.starts.get(i - 1));
        assertEquals(1, f.qrs.size());
    }

    @Test public void terminalFailuresNotifyBeforeThrowing() {
        for (String status : Arrays.asList("FAIL", "EXPIRED")) {
            Fixture f = new Fixture().reply(INIT).reply(BEGIN).reply(state(status));
            fails("FAIL".equals(status) ? Code.REGISTRATION_FAILED : Code.SESSION_EXPIRED, "poll", f::run);
            assertEquals(Arrays.asList(Status.valueOf(status)), f.statuses);
            assertEquals(3, f.paths.size());
        }
    }

    @Test public void unknownAndMalformedStatesNeverNotify() {
        for (String body : Arrays.asList(state("NEW"), state("waiting"), "{\"errcode\":0}", "{\"errcode\":0,\"status\":false}")) {
            Fixture f = new Fixture().reply(INIT).reply(BEGIN).reply(body);
            fails(Code.PROTOCOL_ERROR, "poll", f::run);
            assertTrue(f.statuses.isEmpty());
        }
    }

    @Test public void invalidCredentialsAndModesDoNotEmitSuccess() {
        List<String> bad = Arrays.asList(SUCCESS.replace("private-secret", ""), SUCCESS.replace("\"client_secret\":\"private-secret\"", "\"client_secret\":null"),
                SUCCESS.replace("\"client_id\":\"private-id\",", ""), SUCCESS.replace("private-id", "  "),
                SUCCESS.replace("}", ",\"agent_id\":123}"), SUCCESS.replace("}", ",\"robot_code\":false}"),
                SUCCESS.replace("}", ",\"unified_app_id\":null}"), SUCCESS.replace("}", ",\"mode\":null}"),
                SUCCESS.replace("}", ",\"mode\":\"HTTPS\"}"), SUCCESS.replace("}", ",\"mode\":\"BAD\"}"));
        for (String body : bad) {
            Fixture f = new Fixture().reply(INIT).reply(BEGIN).reply(body);
            fails(Code.PROTOCOL_ERROR, "poll", f::run);
            assertTrue(f.statuses.isEmpty());
        }
        for (String body : Arrays.asList(SUCCESS, SUCCESS.replace("}", ",\"mode\":\"STREAM\"}"))) {
            Fixture f = new Fixture().reply(INIT).reply(BEGIN).reply(body);
            fails(Code.PROTOCOL_ERROR, "poll", () -> f.run(opts("HTTPS", "https://example.invalid/callback")));
            assertTrue(f.statuses.isEmpty());
        }
    }

    @Test public void qrCallbackFailureSanitizedAndOnlyOnce() {
        Fixture f = new Fixture().standard();
        RegistrationException e = fails(Code.CALLBACK_ERROR, "callback", () -> f.client().registerApp(new Options(), f.token,
                qr -> { f.qrs.add(qr); throw new IllegalStateException("private-secret " + qr.url); }, null));
        assertEquals(1, f.qrs.size());
        assertEquals(2, f.paths.size());
        assertSafe(e);
    }

    @Test public void stateCallbackFailureStopsFlow() {
        Fixture f = new Fixture().reply(INIT).reply(BEGIN).reply(state("WAITING")).reply(SUCCESS);
        RegistrationException e = fails(Code.CALLBACK_ERROR, "callback", () -> f.client().registerApp(new Options(), f.token,
                NO_QR, status -> { throw new RuntimeException("private-secret"); }));
        assertEquals(3, f.paths.size());
        assertSafe(e);
    }

    @Test public void callbackCancellationRechecked() {
        Fixture f = new Fixture().standard();
        fails(Code.ABORTED, "callback", () -> f.client().registerApp(new Options(), f.token, qr -> f.token.cancel(), null));
        assertEquals(2, f.paths.size());
    }

    @Test public void callbackConsumesTotalBudget() {
        Fixture f = new Fixture().standard();
        fails(Code.TIMEOUT, "callback", () -> f.client().registerApp(new Options(null, null, null, 1000, 15000), f.token,
                qr -> f.clock.advance(1000), null));
        assertEquals(2, f.paths.size());
        assertTrue(f.statuses.isEmpty());
    }

    @Test public void callbackConsumesDeviceTtl() {
        Fixture f = new Fixture().reply(INIT).reply(BEGIN.replace("3600", "1")).reply(SUCCESS);
        fails(Code.TIMEOUT, "callback", () -> f.client().registerApp(new Options(), f.token, qr -> f.clock.advance(1000), null));
        assertEquals(2, f.paths.size());
    }

    @Test public void successCallbackCancellationAndBudgetAreRechecked() {
        Fixture a = new Fixture().standard();
        fails(Code.ABORTED, "callback", () -> a.client().registerApp(new Options(), a.token, NO_QR, status -> a.token.cancel()));
        Fixture b = new Fixture().standard();
        fails(Code.TIMEOUT, "callback", () -> b.client().registerApp(new Options(null, null, null, 2000, 15000), b.token,
                NO_QR, status -> b.clock.advance(1000)));
    }

    @Test public void nonceTtlStartsBeforeInitRequest() {
        Fixture f = new Fixture().reply(INIT.replace("60", "1"), 1000).reply(BEGIN);
        fails(Code.TIMEOUT, "init", f::run);
        assertEquals(1, f.paths.size());
    }

    @Test public void nonceRecheckedImmediatelyBeforeSendingBegin() {
        final long[] ticks = {0};
        final int[] requests = {0};
        Clock clock = new Clock() {
            public long monotonicMillis() { ticks[0] += 100; return ticks[0]; }
            public long unixMillis() { return 1700000000000L; }
        };
        RegistrationClient client = new RegistrationClient((path, body, context) -> {
            requests[0]++;
            return response(200, INIT.replace("60", "1"));
        }, clock, (millis, context) -> fail("No waits expected"));
        fails(Code.TIMEOUT, "begin", () -> client.registerApp(new Options(), new CancelToken(), NO_QR, null));
        assertEquals(1, requests[0]);
    }

    @Test public void deviceTtlStartsBeforeBeginRequestAndRoundsDown() {
        Fixture f = new Fixture().reply(INIT, 300).reply(BEGIN.replace("3600", "3"), 1200).reply(SUCCESS);
        f.run();
        assertEquals(1, f.qrs.get(0).expiresIn);
        assertEquals(1700000003300L, f.qrs.get(0).expiresAt);
        assertEquals(3500L, (long) f.starts.get(2));
    }

    @Test public void deviceExpiredDuringBeginDoesNotNotifyQr() {
        Fixture f = new Fixture().reply(INIT).reply(BEGIN.replace("3600", "1"), 1000);
        fails(Code.TIMEOUT, "callback", f::run);
        assertTrue(f.qrs.isEmpty());
        assertEquals(2, f.paths.size());
    }

    @Test public void totalBudgetCanBeLongerThanDefault() {
        Fixture f = new Fixture().reply(INIT).reply(BEGIN.replace("3600", "20000").replace("\"interval\":1", "\"interval\":8000")).reply(SUCCESS);
        f.run(new Options(null, null, null, 10000000, 15000));
        assertEquals(8000000L, (long) f.waits.get(0));
    }

    @Test public void shorterTotalBudgetWinsOverDeviceTtl() {
        Fixture f = new Fixture().standard();
        fails(Code.TIMEOUT, "poll", () -> f.run(new Options(null, null, null, 500, 15000)));
        assertEquals(0, f.qrs.get(0).expiresIn);
        assertEquals(1700000000500L, f.qrs.get(0).expiresAt);
        assertEquals(2, f.paths.size());
        assertTrue(f.statuses.isEmpty());
    }

    @Test public void deviceBudgetWinsOverLongerTotal() {
        Fixture f = new Fixture().reply(INIT).reply(BEGIN.replace("3600", "1")).reply(SUCCESS);
        fails(Code.TIMEOUT, "poll", f::run);
        assertEquals(2, f.paths.size());
        assertTrue(f.statuses.isEmpty());
    }

    @Test public void wallClockChangesDoNotAffectDeadlines() {
        Fixture f = new Fixture().standard();
        f.client().registerApp(new Options(), f.token, qr -> f.clock.wall = 1, null);
        assertEquals(3, f.paths.size());
    }

    @Test public void cancellationDuringWaitDoesNotPoll() {
        Fixture f = new Fixture().standard();
        Waiter cancelWait = (millis, context) -> { f.token.cancel(); context.check(); };
        fails(Code.ABORTED, "poll", () -> new RegistrationClient(f.transport, f.clock, cancelWait)
                .registerApp(new Options(), f.token, NO_QR, null));
        assertEquals(2, f.paths.size());
    }

    @Test public void interruptedWaitPreservesInterrupt() {
        Fixture f = new Fixture().standard();
        try {
            fails(Code.ABORTED, "poll", () -> new RegistrationClient(f.transport, f.clock,
                    (millis, context) -> { throw new InterruptedException("private-secret"); })
                    .registerApp(new Options(), f.token, NO_QR, null));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally { Thread.interrupted(); }
    }

    @Test public void cancellingAnyRequestPreservesAborted() {
        for (int stage = 0; stage < 3; stage++) {
            Fixture f = new Fixture();
            if (stage > 0) f.reply(INIT);
            if (stage > 1) f.reply(BEGIN);
            f.actions.add(context -> { f.token.cancel(); context.check(); return null; });
            fails(Code.ABORTED, Arrays.asList("init", "begin", "poll").get(stage), f::run);
            assertEquals(stage + 1, f.paths.size());
        }
    }

    @Test public void totalTimeoutDuringAnyRequestPreservesTimeout() {
        for (int stage = 0; stage < 3; stage++) {
            Fixture f = new Fixture();
            if (stage > 0) f.reply(INIT);
            if (stage > 1) f.reply(BEGIN);
            f.actions.add(context -> { f.clock.advance(3000); context.check(); return null; });
            fails(Code.TIMEOUT, Arrays.asList("init", "begin", "poll").get(stage),
                    () -> f.run(new Options(null, null, null, 3000, 15000)));
            assertEquals(stage + 1, f.paths.size());
        }
    }

    @Test public void transportErrorsNeverRetryAndUnknownOutcomeForInitBegin() {
        Code[] expected = {Code.INIT_OUTCOME_UNKNOWN, Code.BEGIN_OUTCOME_UNKNOWN, Code.TRANSPORT_ERROR};
        for (int stage = 0; stage < 3; stage++) {
            Fixture f = new Fixture();
            if (stage > 0) f.reply(INIT);
            if (stage > 1) f.reply(BEGIN);
            f.actions.add(context -> { throw new IOException("private-secret https://example.invalid/?private-nonce"); });
            f.reply(SUCCESS);
            RegistrationException e = fails(expected[stage], Arrays.asList("init", "begin", "poll").get(stage), f::run);
            assertSafe(e);
            assertEquals(stage + 1, f.paths.size());
        }
    }

    @Test public void requestTimeoutNeverRetriesAndInitBeginAreUnknown() {
        Code[] expected = {Code.INIT_OUTCOME_UNKNOWN, Code.BEGIN_OUTCOME_UNKNOWN, Code.REQUEST_TIMEOUT};
        for (int stage = 0; stage < 3; stage++) {
            Fixture f = new Fixture();
            if (stage > 0) f.reply(INIT);
            if (stage > 1) f.reply(BEGIN);
            f.actions.add(context -> { f.clock.advance(100); context.check(); return null; });
            fails(expected[stage], Arrays.asList("init", "begin", "poll").get(stage),
                    () -> f.run(new Options(null, null, null, 10000, 100)));
            assertEquals(stage + 1, f.paths.size());
        }
    }

    @Test public void explicitSocketTimeoutClassification() {
        Fixture f = new Fixture().reply(INIT).reply(BEGIN);
        f.actions.add(context -> { throw context.requestTimeout(); });
        fails(Code.REQUEST_TIMEOUT, "poll", f::run);
    }

    @Test public void httpErrorsWinOverJsonAndNeverRetry() {
        for (int stage = 0; stage < 3; stage++) {
            for (int status : Arrays.asList(302, 400, 429, 500)) {
                Fixture f = new Fixture();
                if (stage > 0) f.reply(INIT);
                if (stage > 1) f.reply(BEGIN);
                f.actions.add(context -> response(status, "private-secret"));
                RegistrationException e = fails(Code.HTTP_ERROR, Arrays.asList("init", "begin", "poll").get(stage), f::run);
                assertEquals(Integer.valueOf(status), e.httpStatus);
                assertEquals(stage + 1, f.paths.size());
                assertSafe(e);
            }
        }
    }

    @Test public void apiErrorsStopAllStagesWithoutEchoingErrmsg() {
        for (int stage = 0; stage < 3; stage++) {
            Fixture f = new Fixture();
            if (stage > 0) f.reply(INIT);
            if (stage > 1) f.reply(BEGIN);
            f.reply("{\"errcode\":42,\"errmsg\":\"private-secret private-nonce\"}");
            RegistrationException e = fails(Code.API_ERROR, Arrays.asList("init", "begin", "poll").get(stage), f::run);
            assertEquals("42", e.serverCode.toPlainString());
            assertEquals(stage + 1, f.paths.size());
            assertSafe(e);
        }
    }

    @Test public void malformedJsonObjectAndErrcodeRejectedAtAllStages() {
        List<String> bodies = Arrays.asList("not JSON private-secret", "[]", "null", "1", "{}", "{\"errcode\":false}",
                "{\"errcode\":true}", "{\"errcode\":\"0\"}", "{\"errcode\":null}", "{\"errcode\":0} {}",
                "{\"errcode\":0,\"errcode\":42}", "{\"errcode\":NaN}", "{\"errcode\":1e9999999999}");
        for (int stage = 0; stage < 3; stage++) {
            for (String body : bodies) {
                Fixture f = new Fixture();
                if (stage > 0) f.reply(INIT);
                if (stage > 1) f.reply(BEGIN);
                f.reply(body);
                RegistrationException e = fails(Code.PROTOCOL_ERROR, Arrays.asList("init", "begin", "poll").get(stage), f::run);
                assertSafe(e);
                assertEquals(stage + 1, f.paths.size());
            }
        }
    }

    @Test public void numericZeroNotOnlyIntegerZero() {
        Fixture f = new Fixture().reply(INIT.replace("\"errcode\":0", "\"errcode\":0.0")).reply(BEGIN).reply(SUCCESS);
        f.run();
    }

    @Test public void invalidInitFields() {
        for (String body : Arrays.asList(INIT.replace("private-nonce", " "), INIT.replace("\"nonce\":\"private-nonce\",", ""),
                INIT.replace("\"private-nonce\"", "4"), INIT.replace("60", "0"), INIT.replace("60", "-1"),
                INIT.replace("60", "1.5"), INIT.replace("60", "\"60\""), INIT.replace("60", "true"),
                INIT.replace("60", "9223372036854775808"))) {
            Fixture f = new Fixture().reply(body);
            fails(Code.PROTOCOL_ERROR, "init", f::run);
            assertEquals(1, f.paths.size());
        }
    }

    @Test public void invalidBeginFieldsAndUnsafeUris() throws Exception {
        for (String field : Arrays.asList("device_code", "user_code", "verification_uri", "verification_uri_complete", "expires_in", "interval")) {
            for (String replacement : Arrays.asList("null", "false", "\"\"")) {
                JsonNode root = JSON.readTree(BEGIN);
                ((com.fasterxml.jackson.databind.node.ObjectNode) root).set(field, JSON.readTree(replacement));
                Fixture f = new Fixture().reply(INIT).reply(root.toString());
                fails(Code.PROTOCOL_ERROR, "begin", f::run);
                assertTrue(f.qrs.isEmpty());
            }
            JsonNode root = JSON.readTree(BEGIN);
            ((com.fasterxml.jackson.databind.node.ObjectNode) root).remove(field);
            Fixture f = new Fixture().reply(INIT).reply(root.toString());
            fails(Code.PROTOCOL_ERROR, "begin", f::run);
        }
        for (String field : Arrays.asList("verification_uri", "verification_uri_complete")) {
            for (String uri : Arrays.asList("http://example.invalid", "https://u:p@example.invalid", "https://u@example.invalid", "https:///x", "bad")) {
                com.fasterxml.jackson.databind.node.ObjectNode root = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(BEGIN);
                root.put(field, uri);
                Fixture f = new Fixture().reply(INIT).reply(root.toString());
                fails(Code.PROTOCOL_ERROR, "begin", f::run);
            }
        }
        for (String value : Arrays.asList("0", "-1", "1.5", "9223372036854775807")) {
            Fixture f = new Fixture().reply(INIT).reply(BEGIN.replace("\"interval\":1", "\"interval\":" + value));
            fails(Code.PROTOCOL_ERROR, "begin", f::run);
        }
    }

    @Test public void nullAndOversizeTransportResponsesRejected() {
        for (Response reply : Arrays.asList(null, new Response(200, null), new Response(200, new byte[RegistrationClient.MAX_RESPONSE_BYTES + 1]))) {
            Fixture f = new Fixture();
            f.actions.add(context -> reply);
            fails(Code.PROTOCOL_ERROR, "init", f::run);
        }
    }

    @Test public void malformedUtf8IsProtocolError() {
        Fixture f = new Fixture();
        byte[] prefix = "{\"errcode\":0,\"nonce\":\"".getBytes(StandardCharsets.UTF_8);
        byte[] suffix = "\",\"expires_in\":60}".getBytes(StandardCharsets.UTF_8);
        byte[] bytes = new byte[prefix.length + 1 + suffix.length];
        System.arraycopy(prefix, 0, bytes, 0, prefix.length);
        bytes[prefix.length] = (byte) 0xff;
        System.arraycopy(suffix, 0, bytes, prefix.length + 1, suffix.length);
        f.actions.add(context -> new Response(200, bytes));
        fails(Code.PROTOCOL_ERROR, "init", f::run);
    }

    @Test public void interruptedCallerSendsNoRequest() {
        Fixture f = new Fixture();
        try {
            Thread.currentThread().interrupt();
            fails(Code.ABORTED, "validate", f::run);
            assertTrue(f.paths.isEmpty());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally { Thread.interrupted(); }
    }

    @Test public void defaultStringRepresentationsAndErrorsAreRedacted() {
        Fixture f = new Fixture().standard();
        Credentials result = f.run();
        for (Object value : Arrays.asList(result, f.qrs.get(0), new Options("private-source", "HTTPS", "https://private-url", 10000, 100),
                response(200, "private-secret"))) {
            assertFalse(value.toString().contains("private-"));
        }
        RegistrationException e = fails(Code.INVALID_OPTIONS, "validate", () -> f.run(opts("private-secret", null)));
        assertSafe(e);
        try { e.initCause(new Exception("private-secret")); fail("Cause must be sealed"); }
        catch (IllegalStateException expected) { assertNull(e.getCause()); }
        e.addSuppressed(new Exception("private-secret"));
        assertEquals(0, e.getSuppressed().length);
    }

    // ---- robot name: begin request ----------------------------------------------------------

    private static Options robot(String name) { return new Options(null, null, null, 7200000, 15000, name); }
    /** settings must be a JSON *string* holding exactly one key, defaultRobotName. */
    private static JsonNode settings(JsonNode beginBody) throws IOException {
        assertTrue(beginBody.has("settings") && beginBody.get("settings").isTextual());
        JsonNode parsed = JSON.readTree(beginBody.get("settings").textValue());
        assertEquals(1, parsed.size());
        assertTrue(parsed.has("defaultRobotName"));
        return parsed;
    }

    @Test public void optionsKeepOldConstructorsAndWithRobotNameCopiesTheRest() {
        assertNull(new Options().robotName);
        Options five = new Options("s", "HTTPS", "https://example.invalid/cb", 900000, 10000);
        assertNull(five.robotName);
        Options six = new Options("s", "HTTPS", "https://example.invalid/cb", 900000, 10000, "灵跃");
        assertEquals("灵跃", six.robotName);
        Options copy = five.withRobotName("灵跃");
        assertNotSame(five, copy);
        assertEquals("s", copy.source);
        assertEquals("HTTPS", copy.mode);
        assertEquals("https://example.invalid/cb", copy.outgoingUrl);
        assertEquals(900000, copy.totalTimeoutMillis);
        assertEquals(10000, copy.requestTimeoutMillis);
        assertEquals("灵跃", copy.robotName);
        assertNull(five.robotName);
        assertNull(new Options().withRobotName(null).robotName);
    }

    @Test public void robotNameSentAsTrimmedJsonStringSettings() throws Exception {
        Fixture f = new Fixture().standard();
        Credentials result = f.run(robot("  灵跃  "));
        assertEquals(3, f.bodies.get(1).size());
        assertEquals("private-nonce", f.bodies.get(1).get("nonce").textValue());
        assertEquals("STREAM", f.bodies.get(1).get("mode").textValue());
        assertEquals("{\"defaultRobotName\":\"灵跃\"}", f.bodies.get(1).get("settings").textValue());
        assertEquals("灵跃", settings(f.bodies.get(1)).get("defaultRobotName").textValue());
        assertFalse(f.bodies.get(1).has("welcome_message"));
        assertEquals(0, f.bodies.get(0).size());
        assertEquals(1, f.bodies.get(2).size());
        assertNull(result.robotName);
    }

    @Test public void robotNameCoexistsWithHttpsOutgoingUrl() throws Exception {
        String url = "https://callback.example.invalid/path?q=x";
        Fixture f = new Fixture().reply(INIT).reply(BEGIN).reply(SUCCESS.replace("}", ",\"mode\":\"HTTPS\"}"));
        Credentials result = f.run(new Options("example", "HTTPS", url, 900000, 10000, "灵跃"));
        assertEquals(4, f.bodies.get(1).size());
        assertEquals(url, f.bodies.get(1).get("outgoing_url").textValue());
        assertEquals("灵跃", settings(f.bodies.get(1)).get("defaultRobotName").textValue());
        assertEquals("HTTPS", result.mode);
    }

    @Test public void robotNameSpecialCharactersRoundTripOnTheWire() throws Exception {
        // BMP text travels as UTF-8; every quote, backslash and control character inside the
        // nested JSON text is escaped once more because settings itself is a string.
        String name = "引号\" 反斜杠\\ 换行\n 回车\r 制表\t <>& 灵跃 \u0001 </script>";
        String text = beginWire(robot(name));
        assertTrue(text, text.contains("\"settings\":\"{\\\"defaultRobotName\\\":\\\"引号\\\\\\\" 反斜杠\\\\\\\\ 换行\\\\n 回车\\\\r 制表\\\\t <>& 灵跃 \\\\u0001 </script>\\\"}\"}"));
        assertEquals(name, settings(JSON.readTree(text)).get("defaultRobotName").textValue());
        // Surrogate pairs (emoji) may be escaped as 😀 or sent raw; both decode identically.
        // Ends with a letter so that the specified trimming does not remove the trailing control characters.
        String emoji = "😀🤖 灵跃 \"'\\ \n\t\u0001 x";
        String other = beginWire(robot(emoji));
        assertEquals(emoji, settings(JSON.readTree(other)).get("defaultRobotName").textValue());
        assertEquals(JSON.writeValueAsString(JSON.createObjectNode().put("defaultRobotName", emoji)),
                JSON.readTree(other).get("settings").textValue());
    }
    /** Raw UTF-8 text of the begin request sent for the given options. */
    private static String beginWire(Options options) {
        final byte[][] wire = new byte[1][];
        Fixture f = new Fixture().standard();
        new RegistrationClient((path, body, context) -> {
            if (path.endsWith("/begin")) wire[0] = body;
            return f.transport.post(path, body, context);
        }, f.clock, f.waiter).registerApp(options, f.token, f.qrs::add, f.statuses::add);
        return new String(wire[0], StandardCharsets.UTF_8);
    }

    @Test public void robotNameLengthLimitCountsUtf16UnitsAfterTrimming() throws Exception {
        StringBuilder ascii = new StringBuilder();
        StringBuilder emoji = new StringBuilder();
        for (int i = 0; i < 65; i++) {
            ascii.append('a');
            if (i < 33) emoji.append("😀");
        }
        assertEquals(66, emoji.length());
        List<String> accepted = Arrays.asList(ascii.substring(0, 64), ascii.substring(0, 63), emoji.substring(0, 64),
                " \t" + ascii.substring(0, 64) + "\n ");
        for (String name : accepted) {
            Fixture f = new Fixture().standard();
            f.run(robot(name));
            assertEquals(name.trim(), settings(f.bodies.get(1)).get("defaultRobotName").textValue());
            assertEquals(3, f.paths.size());
        }
        List<String> rejected = Arrays.asList(ascii.toString(), emoji.toString(), ascii.substring(0, 63) + "😀",
                " " + ascii.substring(0, 64) + "b ");
        for (String name : rejected) {
            Fixture f = new Fixture();
            fails(Code.INVALID_OPTIONS, "validate", () -> f.run(robot(name)));
            assertTrue(f.paths.isEmpty());
        }
        assertEquals(64, RegistrationClient.MAX_ROBOT_NAME_LENGTH);
    }

    @Test public void blankRobotNameIsTreatedAsNotProvided() throws Exception {
        List<Options> blank = Arrays.asList(robot(null), robot(""), robot("   "), robot("\t\r\n "),
                new Options().withRobotName(""), new Options().withRobotName(null));
        for (Options options : blank) {
            Fixture f = new Fixture().standard();
            f.run(options);
            assertEquals(2, f.bodies.get(1).size());
            assertFalse(f.bodies.get(1).has("settings"));
        }
        Fixture f = new Fixture().reply(INIT).reply(BEGIN).reply(SUCCESS.replace("}", ",\"mode\":\"HTTPS\"}"));
        f.run(opts("HTTPS", "https://example.invalid/cb").withRobotName("  "));
        assertEquals(3, f.bodies.get(1).size());
        assertFalse(f.bodies.get(1).has("settings"));
    }

    // ---- robot name: poll response ------------------------------------------------------------

    private static Fixture successWith(String fragment) {
        return new Fixture().reply(INIT).reply(BEGIN).reply(SUCCESS.replace("}", fragment + "}"));
    }

    @Test public void robotNameReadFromSuccessResponseExactlyAsReturned() {
        Credentials result = successWith(",\"robot_name\":\"灵跃\",\"unknown_field\":{\"ignored\":true}").run();
        assertEquals("灵跃", result.robotName);
        assertEquals("private-id", result.clientId);
        assertEquals("private-secret", result.clientSecret);
        assertEquals("STREAM", result.mode);
        assertEquals("  灵跃  ", successWith(",\"robot_name\":\"  灵跃  \"").run().robotName);
        assertEquals("😀</b>", successWith(",\"robot_name\":\"😀</b>\"").run().robotName);
        Fixture f = successWith(",\"robot_name\":\"Changed on page\"");
        assertEquals("Changed on page", f.run(robot("灵跃")).robotName);
        assertEquals(Arrays.asList(Status.SUCCESS), f.statuses);
    }

    @Test public void robotNameAbsentNullOrBlankStaysNull() {
        for (String fragment : Arrays.asList("", ",\"robot_name\":null", ",\"robot_name\":\"\"", ",\"robot_name\":\"  \\t\\n\"",
                ",\"robot_name\":\" \"", ",\"robot_name\":null,\"agent_id\":\"1\"")) {
            Credentials result = successWith(fragment).run();
            assertNull(fragment, result.robotName);
            assertEquals("private-id", result.clientId);
        }
        Fixture f = new Fixture().reply(INIT).reply(BEGIN).reply(SUCCESS.replace("}", ",\"mode\":\"HTTPS\",\"robot_name\":null}"));
        Credentials result = f.run(opts("HTTPS", "https://example.invalid/cb"));
        assertNull(result.robotName);
        assertEquals("HTTPS", result.mode);
    }

    @Test public void robotNameOfWrongJsonTypeOrDuplicateIsProtocolError() {
        for (String fragment : Arrays.asList(",\"robot_name\":123", ",\"robot_name\":1.5", ",\"robot_name\":true",
                ",\"robot_name\":false", ",\"robot_name\":{}", ",\"robot_name\":[]", ",\"robot_name\":[\"a\"]",
                ",\"robot_name\":\"a\",\"robot_name\":\"b\"")) {
            Fixture f = successWith(fragment);
            fails(Code.PROTOCOL_ERROR, "poll", f::run);
            assertTrue(fragment, f.statuses.isEmpty());
            assertEquals(3, f.paths.size());
        }
    }

    @Test public void robotNameInNonSuccessResponsesIsIgnored() {
        Fixture f = new Fixture().reply(INIT).reply(BEGIN)
                .reply(state("WAITING").replace("}", ",\"robot_name\":\"not yet\"}"))
                .reply(state("SCANNED").replace("}", ",\"robot_name\":123}"))
                .reply(state("SCANNED").replace("}", ",\"robot_name\":null}"))
                .reply(SUCCESS);
        Credentials result = f.run(robot("requested"));
        assertNull(result.robotName);
        assertEquals(Arrays.asList(Status.WAITING, Status.SCANNED, Status.SUCCESS), f.statuses);
        assertEquals(6, f.paths.size());
        for (String terminal : Arrays.asList("FAIL", "EXPIRED")) {
            Fixture g = new Fixture().reply(INIT).reply(BEGIN)
                    .reply(state(terminal).replace("}", ",\"robot_name\":\"private-robot\"}"));
            RegistrationException e = fails("FAIL".equals(terminal) ? Code.REGISTRATION_FAILED : Code.SESSION_EXPIRED, "poll", g::run);
            assertSafe(e);
        }
    }

    @Test public void robotNameNeverLeaksThroughToStringOrErrors() {
        Credentials result = successWith(",\"robot_name\":\"private-robot\"").run(robot("private-robot"));
        assertEquals("private-robot", result.robotName);
        assertFalse(result.toString().contains("private-"));
        assertFalse(new Options("private-source", "HTTPS", "https://private-url", 10000, 100, "private-robot").toString().contains("private-"));
        assertFalse(new Options().withRobotName("private-robot").toString().contains("private-"));
        StringBuilder tooLong = new StringBuilder();
        while (tooLong.length() <= RegistrationClient.MAX_ROBOT_NAME_LENGTH) tooLong.append("private-robot ");
        Fixture f = new Fixture();
        RegistrationException e = fails(Code.INVALID_OPTIONS, "validate", () -> f.run(robot(tooLong.toString())));
        assertTrue(f.paths.isEmpty());
        assertSafe(e);
    }

    // ---- welcome message: begin request -------------------------------------------------------

    private static Options welcome(String text) { return new Options(null, null, null, 7200000, 15000, null, text); }

    @Test public void optionsKeepOldConstructorsAndCopiesKeepTheOtherOptionalField() {
        assertNull(new Options().welcomeMessage);
        Options five = new Options("s", "HTTPS", "https://example.invalid/cb", 900000, 10000);
        assertNull(five.welcomeMessage);
        Options six = new Options("s", "HTTPS", "https://example.invalid/cb", 900000, 10000, "灵跃");
        assertNull(six.welcomeMessage);
        Options seven = new Options("s", "HTTPS", "https://example.invalid/cb", 900000, 10000, "灵跃", "你好");
        assertEquals("灵跃", seven.robotName);
        assertEquals("你好", seven.welcomeMessage);
        Options renamed = seven.withRobotName("新名");
        assertNotSame(seven, renamed);
        assertEquals("新名", renamed.robotName);
        assertEquals("你好", renamed.welcomeMessage);
        Options regreeted = seven.withWelcomeMessage("欢迎");
        assertEquals("灵跃", regreeted.robotName);
        assertEquals("欢迎", regreeted.welcomeMessage);
        assertEquals("s", regreeted.source);
        assertEquals("HTTPS", regreeted.mode);
        assertEquals("https://example.invalid/cb", regreeted.outgoingUrl);
        assertEquals(900000, regreeted.totalTimeoutMillis);
        assertEquals(10000, regreeted.requestTimeoutMillis);
        Options onlyWelcome = five.withWelcomeMessage("你好");
        assertNull(onlyWelcome.robotName);
        assertEquals("你好", onlyWelcome.welcomeMessage);
        assertNull(onlyWelcome.withWelcomeMessage(null).welcomeMessage);
        assertNull(new Options().withRobotName("灵跃").welcomeMessage);
        // The raw value is kept; blank is judged when the options are used.
        assertEquals("", seven.withWelcomeMessage("").welcomeMessage);
        assertFalse(seven.toString().contains("你好"));
    }

    @Test public void welcomeMessageSentAsTrimmedTopLevelBeginFieldOutsideSettings() throws Exception {
        Fixture f = new Fixture().standard();
        f.run(welcome("  你好，欢迎接入！\n"));
        JsonNode begin = f.bodies.get(1);
        assertEquals(3, begin.size());
        assertTrue(begin.get("welcome_message").isTextual());
        assertEquals("你好，欢迎接入！", begin.get("welcome_message").textValue());
        assertFalse(begin.has("settings"));
        assertEquals(0, f.bodies.get(0).size());
        assertEquals(1, f.bodies.get(2).size());
        // Independent of the robot name: both travel, neither leaks into the other.
        String url = "https://callback.example.invalid/path?q=x";
        Fixture g = new Fixture().reply(INIT).reply(BEGIN).reply(SUCCESS.replace("}", ",\"mode\":\"HTTPS\"}"));
        g.run(new Options("example", "HTTPS", url, 900000, 10000, "  灵跃  ", "  你好  "));
        JsonNode both = g.bodies.get(1);
        assertEquals(5, both.size());
        assertEquals(url, both.get("outgoing_url").textValue());
        assertEquals("{\"defaultRobotName\":\"灵跃\"}", both.get("settings").textValue());
        assertEquals(1, settings(both).size());
        assertFalse(settings(both).has("welcome_message"));
        assertEquals("你好", both.get("welcome_message").textValue());
        // The robot name alone is still sent exactly as before.
        Fixture h = new Fixture().standard();
        h.run(robot("灵跃"));
        assertEquals(3, h.bodies.get(1).size());
        assertFalse(h.bodies.get(1).has("welcome_message"));
    }

    @Test public void welcomeMessageSpecialCharactersRoundTripOnTheWire() throws Exception {
        // A plain top-level JSON string: escaped once by Jackson, sent as UTF-8.
        String text = "引号\" 反斜杠\\ 换行\n 回车\r 制表\t <>& \u0001 </script> x";
        String wire = beginWire(welcome(text));
        assertTrue(wire, wire.contains("\"welcome_message\":\"引号\\\" 反斜杠\\\\ 换行\\n 回车\\r 制表\\t <>& \\u0001 </script> x\""));
        assertEquals(3, JSON.readTree(wire).size());
        assertEquals(text, JSON.readTree(wire).get("welcome_message").textValue());
        // Surrogate pairs (emoji) may be escaped as \ud83d or sent raw; both decode identically.
        String emoji = "😀🤖 你好 \"'\\ \n\t\u0001 x";
        assertEquals(emoji, JSON.readTree(beginWire(welcome(emoji))).get("welcome_message").textValue());
    }

    @Test public void welcomeMessageLengthLimitCountsCodePointsAfterTrimming() throws Exception {
        StringBuilder ascii = new StringBuilder();
        StringBuilder emoji = new StringBuilder();
        for (int i = 0; i < 500; i++) {
            ascii.append('a');
            if (i < 499) emoji.append("😀");
        }
        assertEquals(998, emoji.length());
        assertEquals(499, emoji.codePointCount(0, emoji.length()));
        List<String> accepted = Arrays.asList(ascii.substring(0, 499), ascii.substring(0, 498) + "😀", emoji.toString(),
                " \t" + ascii.substring(0, 499) + "\n ");
        for (String text : accepted) {
            Fixture f = new Fixture().standard();
            f.run(welcome(text));
            assertEquals(text.trim(), f.bodies.get(1).get("welcome_message").textValue());
            assertEquals(3, f.paths.size());
        }
        List<String> rejected = Arrays.asList(ascii.toString(), ascii.substring(0, 499) + "😀", emoji.toString() + "😀",
                " " + ascii.toString() + " ", emoji.toString() + "b");
        for (String text : rejected) {
            Fixture f = new Fixture();
            fails(Code.INVALID_OPTIONS, "validate", () -> f.run(welcome(text)));
            assertTrue(f.paths.isEmpty());
        }
        assertEquals(499, RegistrationClient.MAX_WELCOME_MESSAGE_LENGTH);
    }

    @Test public void blankWelcomeMessageIsTreatedAsNotProvided() throws Exception {
        List<Options> blank = Arrays.asList(welcome(null), welcome(""), welcome("   "), welcome("\t\r\n "),
                new Options().withWelcomeMessage(""), new Options().withWelcomeMessage(null));
        for (Options options : blank) {
            Fixture f = new Fixture().standard();
            f.run(options);
            assertEquals(2, f.bodies.get(1).size());
            assertFalse(f.bodies.get(1).has("welcome_message"));
        }
        Fixture f = new Fixture().standard();
        f.run(robot("灵跃").withWelcomeMessage("  "));
        assertEquals(3, f.bodies.get(1).size());
        assertEquals("灵跃", settings(f.bodies.get(1)).get("defaultRobotName").textValue());
        assertFalse(f.bodies.get(1).has("welcome_message"));
    }

    @Test public void welcomeMessageDoesNotChangeBeginFailureHandling() {
        Fixture f = new Fixture().reply(INIT).reply("{\"errcode\":40001,\"errmsg\":\"private-welcome\"}");
        RegistrationException e = fails(Code.API_ERROR, "begin", () -> f.run(welcome("private-welcome")));
        assertEquals("40001", e.serverCode.toPlainString());
        assertEquals(2, f.paths.size());
        assertSafe(e);
    }

    @Test public void welcomeMessageNeverLeaksThroughToStringOrErrors() {
        Options options = welcome("private-welcome").withRobotName("private-robot");
        assertEquals("private-welcome", options.welcomeMessage);
        assertFalse(options.toString().contains("private-"));
        StringBuilder tooLong = new StringBuilder();
        while (tooLong.codePointCount(0, tooLong.length()) <= RegistrationClient.MAX_WELCOME_MESSAGE_LENGTH)
            tooLong.append("private-welcome ");
        Fixture f = new Fixture();
        RegistrationException e = fails(Code.INVALID_OPTIONS, "validate", () -> f.run(welcome(tooLong.toString())));
        assertTrue(f.paths.isEmpty());
        assertSafe(e);
    }

    // ---- fetchRobotName: one read-only poll of a finished session -------------------------------

    private static final String PRIVATE_CODE = "private-device";
    /** SUCCESS reply of a later poll: credentials, IDs and mode are repeated and must be dropped. */
    private static String renamed(String robotNameField) {
        return "{\"errcode\":0,\"status\":\"SUCCESS\",\"client_id\":\"private-id\",\"client_secret\":\"private-secret\","
                + "\"agent_id\":\"private-agent\",\"robot_code\":\"private-robot-code\",\"unified_app_id\":\"private-app\","
                + "\"mode\":\"STREAM\"" + robotNameField + "}";
    }
    private static String fetchWith(String reply) {
        Fixture f = new Fixture().reply(reply);
        return f.client().fetchRobotName(PRIVATE_CODE, f.token);
    }

    @Test public void fetchRobotNameReturnsTheCurrentNameAndDropsRepeatedCredentials() {
        Fixture f = new Fixture().reply(renamed(",\"robot_name\":\"private-robot\""));
        assertEquals("private-robot", f.client().fetchRobotName(PRIVATE_CODE, f.token));
        assertEquals("  灵跃  ", fetchWith(renamed(",\"robot_name\":\"  灵跃  \"")));
        assertEquals("😀</b>", fetchWith(renamed(",\"robot_name\":\"😀</b>\"")));
        // Realistic flow: the device code comes from the finished registration, on the same client.
        Fixture g = new Fixture().standard();
        RegistrationClient client = g.client();
        Credentials credentials = client.registerApp(new Options(), g.token, g.qrs::add, g.statuses::add);
        assertEquals(PRIVATE_CODE, credentials.deviceCode);
        assertFalse(credentials.toString().contains("private-"));
        g.reply(renamed(",\"robot_name\":\"private-robot\""));
        assertEquals("private-robot", client.fetchRobotName(credentials.deviceCode, g.token));
        assertEquals(Arrays.asList("/app/registration/init", "/app/registration/begin", "/app/registration/poll",
                "/app/registration/poll"), g.paths);
        // The system clock (arbitrary nanoTime origin, possibly negative) works without a session deadline too.
        assertEquals("private-robot", new RegistrationClient((path, body, context) -> response(200,
                renamed(",\"robot_name\":\"private-robot\"")), RegistrationClient.SYSTEM_CLOCK, RegistrationClient.SYSTEM_WAITER)
                .fetchRobotName(PRIVATE_CODE, new CancelToken()));
    }

    @Test public void fetchRobotNameAbsentNullOrBlankNameIsNullAndOtherTypesAreProtocolErrors() {
        for (String field : Arrays.asList("", ",\"robot_name\":null", ",\"robot_name\":\"\"", ",\"robot_name\":\"  \\t\\n\"",
                ",\"robot_name\":\" \"", ",\"robot_name\":null,\"unknown_field\":{\"a\":[1]}")) {
            assertNull(field, fetchWith(renamed(field)));
        }
        for (String field : Arrays.asList(",\"robot_name\":123", ",\"robot_name\":1.5", ",\"robot_name\":true",
                ",\"robot_name\":false", ",\"robot_name\":{}", ",\"robot_name\":[]", ",\"robot_name\":[\"a\"]",
                ",\"robot_name\":\"a\",\"robot_name\":\"b\"")) {
            Fixture f = new Fixture().reply(renamed(field));
            fails(Code.PROTOCOL_ERROR, "poll", () -> f.client().fetchRobotName(PRIVATE_CODE, f.token));
            assertEquals(1, f.paths.size());
        }
    }

    @Test public void fetchRobotNameMapsFailAndExpiredToSessionExpiredAndOtherStatesToProtocolError() {
        for (String status : Arrays.asList("FAIL", "EXPIRED")) {
            Fixture f = new Fixture().reply(state(status).replace("}",
                    ",\"client_id\":\"private-id\",\"robot_name\":\"private-robot\"}"));
            RegistrationException e = fails(Code.SESSION_EXPIRED, "poll", () -> f.client().fetchRobotName(PRIVATE_CODE, f.token));
            assertEquals(1, f.paths.size());
            assertSafe(e);
        }
        for (String body : Arrays.asList(state("WAITING"), state("SCANNED"), state("CREATING"), state("SELECTING"),
                state("PUBLISHING"), state("APPROVING"), state("NEW"), state("success"),
                "{\"errcode\":0}", "{\"errcode\":0,\"status\":null}", "{\"errcode\":0,\"status\":false}",
                "{\"errcode\":0,\"status\":\" \"}", "{\"errcode\":0,\"status\":123}")) {
            Fixture f = new Fixture().reply(body);
            fails(Code.PROTOCOL_ERROR, "poll", () -> f.client().fetchRobotName(PRIVATE_CODE, f.token));
            assertEquals(1, f.paths.size());
        }
    }

    @Test public void fetchRobotNameSendsExactlyOnePollCarryingOnlyTheDeviceCode() throws Exception {
        final byte[][] wire = new byte[1][];
        Fixture f = new Fixture().reply(renamed(",\"robot_name\":\"private-robot\""));
        RegistrationClient client = new RegistrationClient((path, body, context) -> {
            if (wire[0] != null) fail("More than one request");
            wire[0] = body;
            return f.transport.post(path, body, context);
        }, f.clock, f.waiter);
        assertEquals("private-robot", client.fetchRobotName(PRIVATE_CODE, f.token));
        assertEquals(Arrays.asList("/app/registration/poll"), f.paths);
        assertEquals("{\"device_code\":\"private-device\"}", new String(wire[0], StandardCharsets.UTF_8));
        assertEquals(1, f.bodies.size());
        assertTrue(f.waits.isEmpty());
        assertTrue(f.statuses.isEmpty());
        assertTrue(f.qrs.isEmpty());
    }

    @Test public void fetchRobotNameValidatesItsArgumentsBeforeAnyRequest() {
        for (String code : new String[]{null, "", "   ", "\t\r\n"}) {
            Fixture f = new Fixture();
            fails(Code.INVALID_OPTIONS, "validate", () -> f.client().fetchRobotName(code, f.token));
            assertTrue(f.paths.isEmpty());
        }
        Fixture f = new Fixture();
        f.token.cancel();
        fails(Code.ABORTED, "validate", () -> f.client().fetchRobotName(PRIVATE_CODE, f.token));
        fails(Code.INVALID_OPTIONS, "validate", () -> f.client().fetchRobotName(PRIVATE_CODE, null));
        CancelToken token = new CancelToken();
        for (long timeout : new long[]{0, -1, Long.MAX_VALUE})
            fails(Code.INVALID_OPTIONS, "validate", () -> f.client().fetchRobotName(PRIVATE_CODE, timeout, token));
        try {
            Thread.currentThread().interrupt();
            fails(Code.ABORTED, "validate", () -> f.client().fetchRobotName(PRIVATE_CODE, token));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally { Thread.interrupted(); }
        assertTrue(f.paths.isEmpty());
    }

    @Test public void fetchRobotNameNeverRetriesAndClassifiesTransportFailures() {
        Fixture f = new Fixture();
        f.actions.add(context -> { throw new IOException("private-device private-secret"); });
        f.reply(renamed(",\"robot_name\":\"private-robot\""));
        RegistrationException e = fails(Code.TRANSPORT_ERROR, "poll", () -> f.client().fetchRobotName(PRIVATE_CODE, f.token));
        assertSafe(e);
        assertEquals(1, f.paths.size());
        Fixture g = new Fixture();
        g.actions.add(context -> { throw context.requestTimeout(); });
        g.reply(renamed(",\"robot_name\":\"private-robot\""));
        fails(Code.REQUEST_TIMEOUT, "poll", () -> g.client().fetchRobotName(PRIVATE_CODE, g.token));
        assertEquals(1, g.paths.size());
        // The default per-request timeout (15 s) bounds the single request, and so does an explicit one.
        Fixture h = new Fixture().reply(renamed(",\"robot_name\":\"private-robot\""), 15000);
        fails(Code.REQUEST_TIMEOUT, "poll", () -> h.client().fetchRobotName(PRIVATE_CODE, h.token));
        assertEquals(1, h.paths.size());
        Fixture i = new Fixture().reply(renamed(",\"robot_name\":\"private-robot\""), 100);
        fails(Code.REQUEST_TIMEOUT, "poll", () -> i.client().fetchRobotName(PRIVATE_CODE, 100, i.token));
        assertEquals(1, i.paths.size());
        Fixture j = new Fixture().reply(renamed(",\"robot_name\":\"private-robot\""), 100);
        assertEquals("private-robot", j.client().fetchRobotName(PRIVATE_CODE, 101, j.token));
        // Cancellation during the request stays ABORTED.
        Fixture k = new Fixture();
        k.actions.add(context -> { k.token.cancel(); context.check(); return null; });
        fails(Code.ABORTED, "poll", () -> k.client().fetchRobotName(PRIVATE_CODE, k.token));
        assertEquals(1, k.paths.size());
    }

    @Test public void fetchRobotNameValidatesHttpErrcodeAndJsonLikeThePollStage() {
        for (int status : Arrays.asList(302, 400, 429, 500)) {
            Fixture f = new Fixture();
            f.actions.add(context -> response(status, "private-device private-secret"));
            RegistrationException e = fails(Code.HTTP_ERROR, "poll", () -> f.client().fetchRobotName(PRIVATE_CODE, f.token));
            assertEquals(Integer.valueOf(status), e.httpStatus);
            assertSafe(e);
            assertEquals(1, f.paths.size());
        }
        Fixture f = new Fixture().reply("{\"errcode\":40014,\"errmsg\":\"private-device private-secret\"}");
        RegistrationException e = fails(Code.API_ERROR, "poll", () -> f.client().fetchRobotName(PRIVATE_CODE, f.token));
        assertEquals("40014", e.serverCode.toPlainString());
        assertSafe(e);
        assertEquals(1, f.paths.size());
        for (String body : Arrays.asList("not JSON private-secret", "[]", "null", "{}", "{\"errcode\":false}",
                "{\"errcode\":\"0\"}", "{\"errcode\":0} {}", "{\"errcode\":0,\"errcode\":0}")) {
            Fixture g = new Fixture().reply(body);
            fails(Code.PROTOCOL_ERROR, "poll", () -> g.client().fetchRobotName(PRIVATE_CODE, g.token));
            assertEquals(1, g.paths.size());
        }
        for (Response reply : Arrays.asList(null, new Response(200, null),
                new Response(200, new byte[RegistrationClient.MAX_RESPONSE_BYTES + 1]))) {
            Fixture g = new Fixture();
            g.actions.add(context -> reply);
            fails(Code.PROTOCOL_ERROR, "poll", () -> g.client().fetchRobotName(PRIVATE_CODE, g.token));
            assertEquals(1, g.paths.size());
        }
    }

    // ---- scope grant guidance: pure links and post-success callback ----------------------------

    @Test public void scopeGrantLinkUsesExactUtf8FormEncodingAndOptionalSource() {
        String base = "https://open-dev.dingtalk.com/page/scope";
        assertEquals(base + "?clientId=app+id", RegistrationClient.buildScopeGrantLink("  app id  ", null));
        assertEquals(base + "?clientId=%E5%BA%94%E7%94%A8%26A%3D1%23x%3Fy&source=",
                RegistrationClient.buildScopeGrantLink("应用&A=1#x?y", ""));
        assertEquals(base + "?clientId=app&source=%E4%B8%AD%E6%96%87+%26+%3D+%23+%3F+%F0%9F%98%80",
                RegistrationClient.buildScopeGrantLink("app", "中文 & = # ? 😀"));
        assertEquals(base + "?clientId=app&source=++", RegistrationClient.buildScopeGrantLink("app", "  "));
        assertFalse(RegistrationClient.buildScopeGrantLink("app", "source").contains("scopes"));
    }

    @Test public void invalidScopeGrantClientIdIsSafeAndNeedsNoTransport() {
        for (String clientId : new String[]{null, "", "  ", "\t\r\n"}) {
            RegistrationException e = fails(Code.INVALID_OPTIONS, "validate",
                    () -> RegistrationClient.buildScopeGrantLink(clientId, "private-source"));
            assertSafe(e);
        }
    }

    @Test public void optionsAddScopeCallbackWithoutChangingOldFormsOrOtherFields() {
        ScopeGrantCallback callback = info -> { };
        assertNull(new Options().onScopeGrantReady);
        assertNull(new Options("s", "STREAM", null, 1, 1).onScopeGrantReady);
        assertNull(new Options("s", "STREAM", null, 1, 1, "robot").onScopeGrantReady);
        Options seven = new Options("s", "STREAM", null, 1, 1, "robot", "welcome");
        assertNull(seven.onScopeGrantReady);
        Options eight = new Options("s", "HTTPS", "https://example.invalid/cb", 2, 1, "robot", "welcome", callback);
        assertSame(callback, eight.onScopeGrantReady);
        Options copy = eight.withScopeGrantReady(null);
        assertNull(copy.onScopeGrantReady);
        assertEquals("robot", copy.robotName);
        assertEquals("welcome", copy.welcomeMessage);
        assertSame(callback, seven.withScopeGrantReady(callback).withRobotName("new").onScopeGrantReady);
        assertSame(callback, seven.withScopeGrantReady(callback).withWelcomeMessage("new").onScopeGrantReady);
        assertEquals("robot", seven.withScopeGrantReady(callback).robotName);
        assertEquals("welcome", seven.withScopeGrantReady(callback).welcomeMessage);
        assertFalse(eight.toString().contains("private"));
    }

    @Test public void scopeGrantCallbackRunsOnceAfterSuccessfulStatusWithReturnedClientAndExactSource() {
        Fixture f = new Fixture().reply(INIT).reply(BEGIN)
                .reply(SUCCESS.replace("private-id", " 中文 id&=#?😀"));
        List<ScopeGrantInfo> infos = new ArrayList<>();
        List<String> order = new ArrayList<>();
        Options options = new Options("来源 &=#? 😀", null, null, 7200000, 15000, "robot", "welcome",
                info -> { order.add("scope"); infos.add(info); });
        f.client().registerApp(options, f.token, f.qrs::add, status -> { order.add(status.name()); f.statuses.add(status); });
        assertEquals(Arrays.asList("SUCCESS", "scope"), order);
        assertEquals(1, infos.size());
        assertEquals(" 中文 id&=#?😀", infos.get(0).clientId);
        assertEquals("来源 &=#? 😀", infos.get(0).source);
        assertEquals("https://open-dev.dingtalk.com/page/scope?clientId=%E4%B8%AD%E6%96%87+id%26%3D%23%3F%F0%9F%98%80"
                + "&source=%E6%9D%A5%E6%BA%90+%26%3D%23%3F+%F0%9F%98%80", infos.get(0).url);
        assertFalse(infos.get(0).url.contains("private-secret"));
        assertFalse(infos.get(0).url.contains("private-device"));
        assertEquals(3, f.paths.size());
    }

    @Test public void scopeGrantCallbackOmitsSourceWhenRegistrationDidNotProvideOne() {
        Fixture f = new Fixture().standard();
        List<ScopeGrantInfo> infos = new ArrayList<>();
        f.run(new Options().withScopeGrantReady(infos::add));
        assertEquals(1, infos.size());
        assertEquals("private-id", infos.get(0).clientId);
        assertNull(infos.get(0).source);
        assertEquals("https://open-dev.dingtalk.com/page/scope?clientId=private-id", infos.get(0).url);
    }

    @Test public void blankRegistrationSourceSuppressesScopeGrantCallback() {
        for (String source : new String[]{"", "   ", "\t\r\n"}) {
            Fixture f = new Fixture().standard();
            List<ScopeGrantInfo> infos = new ArrayList<>();
            Credentials result = f.run(new Options(source, null, null, 7200000, 15000).withScopeGrantReady(infos::add));
            assertEquals("private-id", result.clientId);
            assertEquals(source, f.bodies.get(0).get("source").textValue());
            assertTrue(infos.isEmpty());
            assertEquals(Arrays.asList(Status.SUCCESS), f.statuses);
        }
    }

    @Test public void scopeGrantCallbackIsNeverCalledBeforeCompleteSuccess() {
        List<ScopeGrantInfo> infos = new ArrayList<>();
        Options options = new Options().withScopeGrantReady(infos::add);
        for (String body : Arrays.asList(state("WAITING"), state("FAIL"), state("EXPIRED"),
                SUCCESS.replace("private-secret", ""))) {
            Fixture f = new Fixture().reply(INIT).reply(BEGIN).reply(body);
            if (body.equals(state("WAITING"))) {
                f.reply(SUCCESS);
                f.run(options);
                assertEquals(1, infos.size());
            } else {
                try { f.run(options); fail("Expected registration failure"); }
                catch (RegistrationException expected) { }
            }
            assertEquals(body.equals(state("WAITING")) ? 1 : 0, infos.size());
            infos.clear();
        }
        Fixture malformed = new Fixture().standard();
        List<ScopeGrantInfo> beforeSuccess = new ArrayList<>();
        malformed.client().registerApp(new Options().withScopeGrantReady(info -> {
            beforeSuccess.add(info);
            assertEquals(Arrays.asList(Status.SUCCESS), malformed.statuses);
        }), malformed.token, NO_QR, malformed.statuses::add);
        assertEquals(1, beforeSuccess.size());
    }

    @Test public void scopeGrantCallbackFailuresAreSanitizedAndCancellationAndBudgetRechecked() {
        Fixture f = new Fixture().standard();
        RegistrationException e = fails(Code.CALLBACK_ERROR, "callback", () -> f.run(
                new Options().withScopeGrantReady(info -> { throw new AssertionError("private-secret " + info.url); })));
        assertSafe(e);
        assertEquals(Arrays.asList(Status.SUCCESS), f.statuses);
        Fixture cancelled = new Fixture().standard();
        fails(Code.ABORTED, "callback", () -> cancelled.run(new Options().withScopeGrantReady(info -> cancelled.token.cancel())));
        Fixture expired = new Fixture().standard();
        fails(Code.TIMEOUT, "callback", () -> expired.run(new Options(null, null, null, 2000, 15000)
                .withScopeGrantReady(info -> expired.clock.advance(1000))));
    }

    private static void assertSafe(RegistrationException e) {
        StringWriter text = new StringWriter();
        e.printStackTrace(new PrintWriter(text));
        assertFalse(text.toString(), text.toString().contains("private-"));
        assertFalse(text.toString(), text.toString().contains("https://"));
    }
}
