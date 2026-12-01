package example.dingtalk;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.io.UnsupportedEncodingException;
import java.util.concurrent.TimeUnit;

/** Blocking registration flow. Instances are reusable; each call owns its own session. */
public final class RegistrationClient {
    public static final String ORIGIN = "https://oapi.dingtalk.com";
    public static final String SCOPE_GRANT_PAGE = "https://open-dev.dingtalk.com/page/scope";
    public static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    /** Maximum length of {@link Options#robotName} after trimming, in UTF-16 code units. */
    public static final int MAX_ROBOT_NAME_LENGTH = 64;
    /** Maximum length of {@link Options#welcomeMessage} after trimming, in Unicode code points. */
    public static final int MAX_WELCOME_MESSAGE_LENGTH = 499;
    private static final long MAX_DURATION_MS = Long.MAX_VALUE / 4;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

    public enum Code {
        INVALID_OPTIONS, ABORTED, TIMEOUT, REQUEST_TIMEOUT, INIT_OUTCOME_UNKNOWN,
        BEGIN_OUTCOME_UNKNOWN, TRANSPORT_ERROR, HTTP_ERROR, API_ERROR, PROTOCOL_ERROR,
        CALLBACK_ERROR, REGISTRATION_FAILED, SESSION_EXPIRED
    }

    public enum Status { WAITING, SCANNED, CREATING, SELECTING, PUBLISHING, APPROVING, SUCCESS, FAIL, EXPIRED }

    /** Contains only static, safe diagnostics; never wraps arbitrary exceptions. */
    public static final class RegistrationException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public final Code code;
        public final String stage;
        public final Integer httpStatus;
        public final BigDecimal serverCode;

        private RegistrationException(Code code, String stage, Integer status, BigDecimal serverCode) {
            super(code.name() + " at " + stage, null, false, true);
            this.code = code;
            this.stage = stage;
            this.httpStatus = status;
            this.serverCode = serverCode;
        }
    }

    public interface QrCallback { void onQr(QrInfo qr); }
    public interface StatusCallback { void onStatus(Status status); }
    /** A short synchronous post-success notification; it never grants scopes or opens a browser. */
    public interface ScopeGrantCallback { void onScopeGrantReady(ScopeGrantInfo info); }
    public interface Clock {
        long monotonicMillis();
        long unixMillis();
    }
    public interface Waiter {
        /** Must obey context cancellation/deadlines and return after at most millis. */
        void await(long millis, CallContext context) throws Exception;
    }
    public interface Transport {
        /** One POST only. Must obey context and must not retry, redirect, or log bodies. */
        Response post(String path, byte[] body, CallContext context) throws Exception;
    }

    public static final class Options {
        public final String source;
        public final String mode;
        public final String outgoingUrl;
        public final long totalTimeoutMillis;
        public final long requestTimeoutMillis;
        /**
         * Optional robot name prefilled on the authorization page; the user may change it there.
         * null, or blank after trimming, means not provided. After trimming it may have at most
         * {@link #MAX_ROBOT_NAME_LENGTH} UTF-16 code units, otherwise INVALID_OPTIONS before any request.
         */
        public final String robotName;
        /**
         * Optional custom greeting text, sent as the top-level begin field {@code welcome_message}. Once the
         * application has been created/connected and published (or approved), the platform has the new robot send
         * it to the creator in a single chat. That send is a weak dependency on the server side: a failure is only
         * logged there and never changes the registration result. When not provided, the platform uses its
         * preconfigured text or default template.
         * null, or blank after trimming, means not provided. After trimming it may have at most
         * {@link #MAX_WELCOME_MESSAGE_LENGTH} Unicode code points (an emoji counts as one), otherwise
         * INVALID_OPTIONS before any request. Independent of {@link #robotName}; both may be given.
         */
        public final String welcomeMessage;
        /** Optional post-success scope guidance callback; null preserves the previous registration behavior. */
        public final ScopeGrantCallback onScopeGrantReady;

        public Options() { this(null, "STREAM", null, TimeUnit.HOURS.toMillis(2), 15000); }
        public Options(String source, String mode, String outgoingUrl,
                       long totalTimeoutMillis, long requestTimeoutMillis) {
            this(source, mode, outgoingUrl, totalTimeoutMillis, requestTimeoutMillis, null);
        }
        public Options(String source, String mode, String outgoingUrl,
                       long totalTimeoutMillis, long requestTimeoutMillis, String robotName) {
            this(source, mode, outgoingUrl, totalTimeoutMillis, requestTimeoutMillis, robotName, null);
        }
        public Options(String source, String mode, String outgoingUrl, long totalTimeoutMillis, long requestTimeoutMillis,
                       String robotName, String welcomeMessage) {
            this(source, mode, outgoingUrl, totalTimeoutMillis, requestTimeoutMillis, robotName, welcomeMessage, null);
        }
        /** Adds optional scope guidance after success while preserving robotName and welcomeMessage. */
        public Options(String source, String mode, String outgoingUrl, long totalTimeoutMillis, long requestTimeoutMillis,
                       String robotName, String welcomeMessage, ScopeGrantCallback onScopeGrantReady) {
            this.source = source;
            this.mode = mode;
            this.outgoingUrl = outgoingUrl;
            this.totalTimeoutMillis = totalTimeoutMillis;
            this.requestTimeoutMillis = requestTimeoutMillis;
            this.robotName = robotName;
            this.welcomeMessage = welcomeMessage;
            this.onScopeGrantReady = onScopeGrantReady;
        }
        /** Copy of these options with another robot name; null means not provided. Keeps all other options. */
        public Options withRobotName(String robotName) {
            return new Options(source, mode, outgoingUrl, totalTimeoutMillis, requestTimeoutMillis, robotName, welcomeMessage,
                    onScopeGrantReady);
        }
        /** Copy of these options with another welcome message; null means not provided. Keeps all other options. */
        public Options withWelcomeMessage(String welcomeMessage) {
            return new Options(source, mode, outgoingUrl, totalTimeoutMillis, requestTimeoutMillis, robotName, welcomeMessage,
                    onScopeGrantReady);
        }
        /** Copy with a scope guidance callback; null disables it and leaves all other options unchanged. */
        public Options withScopeGrantReady(ScopeGrantCallback callback) {
            return new Options(source, mode, outgoingUrl, totalTimeoutMillis, requestTimeoutMillis, robotName, welcomeMessage,
                    callback);
        }
        @Override public String toString() { return "Options[redacted]"; }
    }

    public static final class QrInfo {
        public final String url;
        public final String verificationUri;
        public final String userCode;
        public final long expiresIn;
        public final long expiresAt;
        private QrInfo(String url, String verificationUri, String userCode, long expiresIn, long expiresAt) {
            this.url = url;
            this.verificationUri = verificationUri;
            this.userCode = userCode;
            this.expiresIn = expiresIn;
            this.expiresAt = expiresAt;
        }
        @Override public String toString() { return "QrInfo[redacted]"; }
    }

    /** Scope-page location only: no secret, device code, scope list, or operator identity. */
    public static final class ScopeGrantInfo {
        public final String clientId;
        public final String source;
        public final String url;
        private ScopeGrantInfo(String clientId, String source, String url) {
            this.clientId = clientId;
            this.source = source;
            this.url = url;
        }
        @Override public String toString() { return "ScopeGrantInfo[redacted]"; }
    }

    public static final class Credentials {
        public final String clientId;
        public final String clientSecret;
        public final String agentId;
        public final String robotCode;
        public final String unifiedAppId;
        public final String mode;
        /**
         * Published, effective robot name exactly as returned by the server on SUCCESS; null when the
         * response did not carry it. It is not derived from the requested defaultRobotName.
         */
        public final String robotName;
        /** Staff ID of the user who completed authorization; null when absent, JSON null, or blank. */
        public final String userId;
        /** Corp ID of the organization that owns the application; null when absent, JSON null, or blank. */
        public final String corpId;
        /**
         * Device code of the finished session; always present. It is session-sensitive like the secrets (see
         * {@link RegistrationClient#fetchRobotName}): never print or log it. The default toString() redacts it
         * with the rest of the object, and it never appears in any exception.
         */
        public final String deviceCode;
        private Credentials(String clientId, String clientSecret, String agentId, String robotCode,
                            String unifiedAppId, String mode, String robotName, String userId, String corpId,
                            String deviceCode) {
            this.clientId = clientId;
            this.clientSecret = clientSecret;
            this.agentId = agentId;
            this.robotCode = robotCode;
            this.unifiedAppId = unifiedAppId;
            this.mode = mode;
            this.robotName = robotName;
            this.userId = userId;
            this.corpId = corpId;
            this.deviceCode = deviceCode;
        }
        @Override public String toString() { return "Credentials[redacted]"; }
    }

    public static final class Response {
        public final int status;
        public final byte[] body;
        public Response(int status, byte[] body) { this.status = status; this.body = body; }
        @Override public String toString() { return "Response[redacted]"; }
    }

    /** Passed to transports/waiters; all times are in the injected clock's monotonic domain. */
    public static final class CallContext {
        public final long deadlineMillis;
        private final long sessionDeadline;
        private final Clock clock;
        private final CancelToken token;
        private final String stage;
        private CallContext(long deadline, long sessionDeadline, Clock clock, CancelToken token, String stage) {
            this.deadlineMillis = deadline;
            this.sessionDeadline = sessionDeadline;
            this.clock = clock;
            this.token = token;
            this.stage = stage;
        }
        public void check() {
            if (token.isCancelled() || Thread.currentThread().isInterrupted()) throw error(Code.ABORTED, stage);
            long now = clock.monotonicMillis();
            if (now >= sessionDeadline) throw error(Code.TIMEOUT, stage);
            if (now >= deadlineMillis) throw error(Code.REQUEST_TIMEOUT, stage);
        }
        public long remainingMillis() {
            check();
            return deadlineMillis - clock.monotonicMillis();
        }
        /** For transport-detected socket timeouts (distinct from unknown network failures). */
        public RegistrationException requestTimeout() { return error(Code.REQUEST_TIMEOUT, stage); }
        public RegistrationException protocolError() { return error(Code.PROTOCOL_ERROR, stage); }
    }

    public static final Clock SYSTEM_CLOCK = new Clock() {
        public long monotonicMillis() { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime()); }
        public long unixMillis() { return System.currentTimeMillis(); }
    };
    public static final Waiter SYSTEM_WAITER = new Waiter() {
        public void await(long millis, CallContext context) throws InterruptedException {
            long start = SYSTEM_CLOCK.monotonicMillis();
            while (SYSTEM_CLOCK.monotonicMillis() - start < millis) {
                context.check();
                long left = millis - (SYSTEM_CLOCK.monotonicMillis() - start);
                if (left > 0) Thread.sleep(Math.max(1, Math.min(25, Math.min(left, context.remainingMillis()))));
            }
            context.check();
        }
    };

    private final Transport transport;
    private final Clock clock;
    private final Waiter waiter;

    public RegistrationClient() { this(new JdkHttpTransport(), SYSTEM_CLOCK, SYSTEM_WAITER); }
    public RegistrationClient(Transport transport, Clock clock, Waiter waiter) {
        if (transport == null || clock == null || waiter == null) throw error(Code.INVALID_OPTIONS, "validate");
        this.transport = transport;
        this.clock = clock;
        this.waiter = waiter;
    }

    /**
     * Build a scope supplement page link for an existing internal enterprise application. This performs no I/O,
     * opens no browser and grants no permission. The platform page computes missing scopes and handles approval.
     * A null source is omitted; any non-null source is preserved exactly, including the empty string.
     */
    public static String buildScopeGrantLink(String clientId, String source) {
        if (clientId == null || clientId.trim().isEmpty()) throw error(Code.INVALID_OPTIONS, "validate");
        String url = SCOPE_GRANT_PAGE + "?clientId=" + query(clientId.trim());
        return source == null ? url : url + "&source=" + query(source);
    }

    private static String query(String value) {
        try { return URLEncoder.encode(value, "UTF-8"); }
        catch (UnsupportedEncodingException impossible) { throw new AssertionError(impossible); }
    }

    public Credentials registerApp(Options options, CancelToken token, QrCallback onQr, StatusCallback onStatus) {
        validate(options, token, onQr);
        String mode = options.mode == null ? "STREAM" : options.mode;
        long totalDeadline = add(clock.monotonicMillis(), options.totalTimeoutMillis);
        CallContext initContext = context(totalDeadline, totalDeadline, token, "init");
        initContext.check();
        ObjectNode initBody = JSON.createObjectNode();
        if (options.source != null) initBody.put("source", options.source);
        long initStarted = clock.monotonicMillis();
        JsonNode init = request("init", initBody, totalDeadline, options, token);
        String nonce = requiredString(init, "nonce", "init");
        long nonceDeadline = add(initStarted, seconds(init, "expires_in", "init"));
        initContext.check();
        if (clock.monotonicMillis() >= nonceDeadline) throw error(Code.TIMEOUT, "init");

        ObjectNode beginBody = JSON.createObjectNode().put("nonce", nonce).put("mode", mode);
        if (options.outgoingUrl != null) beginBody.put("outgoing_url", options.outgoingUrl);
        String robotName = trimmedRobotName(options);
        if (robotName != null) beginBody.put("settings", settings(robotName));
        // Top-level field, not inside settings; Jackson escapes the text like any other JSON string.
        String welcomeMessage = trimmedWelcomeMessage(options);
        if (welcomeMessage != null) beginBody.put("welcome_message", welcomeMessage);
        long beginStarted = clock.monotonicMillis();
        // Recheck immediately before handing the nonce to the transport.
        if (beginStarted >= nonceDeadline) throw error(Code.TIMEOUT, "begin");
        JsonNode begin = request("begin", beginBody, totalDeadline, options.requestTimeoutMillis, token, nonceDeadline);
        String deviceCode = requiredString(begin, "device_code", "begin");
        String userCode = requiredString(begin, "user_code", "begin");
        String verificationUri = requiredString(begin, "verification_uri", "begin");
        String completeUri = requiredString(begin, "verification_uri_complete", "begin");
        if (!httpsUrl(verificationUri) || !httpsUrl(completeUri)) throw error(Code.PROTOCOL_ERROR, "begin");
        long deviceDeadline = add(beginStarted, seconds(begin, "expires_in", "begin"));
        long interval = seconds(begin, "interval", "begin");
        long deadline = Math.min(totalDeadline, deviceDeadline);
        CallContext callbackContext = context(deadline, deadline, token, "callback");
        callbackContext.check();
        long remaining = Math.max(0, deadline - clock.monotonicMillis());
        QrInfo qr = new QrInfo(completeUri, verificationUri, userCode, remaining / 1000,
                add(clock.unixMillis(), remaining));
        notifyQr(onQr, qr);
        callbackContext.check();

        Status lastStatus = null;
        for (;;) {
            CallContext pollContext = context(deadline, deadline, token, "poll");
            waitInterval(interval, pollContext);
            ObjectNode pollBody = JSON.createObjectNode().put("device_code", deviceCode);
            JsonNode poll = request("poll", pollBody, deadline, options, token);
            Status status;
            try { status = Status.valueOf(requiredString(poll, "status", "poll")); }
            catch (IllegalArgumentException e) { throw error(Code.PROTOCOL_ERROR, "poll"); }
            Credentials credentials = status == Status.SUCCESS ? credentials(poll, mode, deviceCode) : null;
            if (status != lastStatus && onStatus != null) {
                callbackContext.check();
                try { onStatus.onStatus(status); }
                catch (Throwable ignored) { throw error(Code.CALLBACK_ERROR, "callback"); }
                callbackContext.check();
            }
            lastStatus = status;
            pollContext.check();
            if (status == Status.SUCCESS) {
                String source = options.source != null && !options.source.trim().isEmpty() ? options.source : null;
                if (options.onScopeGrantReady != null && (options.source == null || source != null)) {
                    ScopeGrantInfo info = new ScopeGrantInfo(credentials.clientId, source,
                            buildScopeGrantLink(credentials.clientId, source));
                    try { options.onScopeGrantReady.onScopeGrantReady(info); }
                    catch (Throwable ignored) { throw error(Code.CALLBACK_ERROR, "callback"); }
                    callbackContext.check();
                }
                return credentials;
            }
            if (status == Status.FAIL) throw error(Code.REGISTRATION_FAILED, "poll");
            if (status == Status.EXPIRED) throw error(Code.SESSION_EXPIRED, "poll");
        }
    }

    /**
     * Read-only follow-up on a finished registration, with the default per-request timeout of 15000 ms.
     * @see #fetchRobotName(String, long, CancelToken)
     */
    public String fetchRobotName(String deviceCode, CancelToken token) {
        return fetchRobotName(deviceCode, 15000, token);
    }

    /**
     * Read-only follow-up on a finished registration: sends exactly one {@code POST /app/registration/poll}
     * for the session's device code and returns the robot's <em>current</em> name exactly as the server
     * reports it (the user may have renamed it in the console), or null when the response carries no usable
     * name. No init, no begin, no retry. The device code is valid for 7200 s after begin; afterwards the
     * server answers FAIL or EXPIRED, reported as SESSION_EXPIRED. Any other non-SUCCESS status, including
     * intermediate ones, is PROTOCOL_ERROR. HTTP, errcode and JSON validation match the poll stage of
     * {@link #registerApp}. Credentials repeated in that response are discarded: neither the return value nor
     * any exception carries the device code or any credential.
     * @throws RegistrationException INVALID_OPTIONS (blank device code, null token, unusable timeout) or
     *         ABORTED (already cancelled) at stage validate, before any request; otherwise at stage poll:
     *         HTTP_ERROR, API_ERROR, PROTOCOL_ERROR, SESSION_EXPIRED, TRANSPORT_ERROR, REQUEST_TIMEOUT, ABORTED.
     */
    public String fetchRobotName(String deviceCode, long requestTimeoutMillis, CancelToken token) {
        if (deviceCode == null || deviceCode.trim().isEmpty() || token == null
                || requestTimeoutMillis <= 0 || requestTimeoutMillis > MAX_DURATION_MS)
            throw error(Code.INVALID_OPTIONS, "validate");
        if (token.isCancelled() || Thread.currentThread().isInterrupted()) throw error(Code.ABORTED, "validate");
        ObjectNode pollBody = JSON.createObjectNode().put("device_code", deviceCode);
        JsonNode poll = singleRequest("poll", pollBody, requestTimeoutMillis, token);
        Status status;
        try { status = Status.valueOf(requiredString(poll, "status", "poll")); }
        catch (IllegalArgumentException e) { throw error(Code.PROTOCOL_ERROR, "poll"); }
        if (status == Status.SUCCESS) return returnedRobotName(poll);
        // The session is over either way; its failure reason is not re-reported here.
        if (status == Status.FAIL || status == Status.EXPIRED) throw error(Code.SESSION_EXPIRED, "poll");
        throw error(Code.PROTOCOL_ERROR, "poll");
    }

    private void waitInterval(long interval, CallContext context) {
        long target = add(clock.monotonicMillis(), interval);
        while (clock.monotonicMillis() < target) {
            context.check();
            try { waiter.await(Math.min(target - clock.monotonicMillis(), context.remainingMillis()), context); }
            catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                throw error(Code.ABORTED, "poll");
            } catch (RegistrationException e) { throw e; }
            catch (Throwable ignored) { throw error(Code.TRANSPORT_ERROR, "poll"); }
        }
        context.check();
    }

    private JsonNode request(String stage, ObjectNode body, long deadline, Options options, CancelToken token) {
        return request(stage, body, deadline, options.requestTimeoutMillis, token, Long.MAX_VALUE);
    }
    /** One request bounded only by its own per-request timeout: no session or nonce deadline. */
    private JsonNode singleRequest(String stage, ObjectNode body, long requestTimeoutMillis, CancelToken token) {
        return request(stage, body, Long.MAX_VALUE, requestTimeoutMillis, token, Long.MAX_VALUE);
    }

    private JsonNode request(String stage, ObjectNode body, long deadline, long requestTimeoutMillis, CancelToken token,
                             long nonceDeadline) {
        CallContext context = context(Math.min(deadline, add(clock.monotonicMillis(), requestTimeoutMillis)),
                deadline, token, stage);
        context.check();
        Response response;
        try {
            byte[] bytes = JSON.writeValueAsBytes(body);
            context.check();
            if ("begin".equals(stage) && clock.monotonicMillis() >= nonceDeadline)
                throw error(Code.TIMEOUT, "begin");
            response = transport.post("/app/registration/" + stage, bytes, context);
            context.check();
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
            throw error(Code.ABORTED, stage);
        } catch (RegistrationException e) {
            checkAfterFailure(context, stage);
            if (e.code == Code.REQUEST_TIMEOUT) throw uncertain(stage, Code.REQUEST_TIMEOUT);
            // Never trust arbitrary exception contents/stages from an injected implementation.
            throw error(e.code, stage);
        } catch (Throwable ignored) {
            checkAfterFailure(context, stage);
            throw uncertain(stage, Code.TRANSPORT_ERROR);
        }
        if (response == null) throw error(Code.PROTOCOL_ERROR, stage);
        if (response.status < 200 || response.status >= 300)
            throw new RegistrationException(Code.HTTP_ERROR, stage, response.status, null);
        if (response.body == null || response.body.length > MAX_RESPONSE_BYTES) throw error(Code.PROTOCOL_ERROR, stage);
        JsonNode root;
        try { root = JSON.readTree(response.body); }
        catch (Exception ignored) { throw error(Code.PROTOCOL_ERROR, stage); }
        if (root == null || !root.isObject()) throw error(Code.PROTOCOL_ERROR, stage);
        JsonNode errcode = root.get("errcode");
        if (errcode == null || !errcode.isNumber()) throw error(Code.PROTOCOL_ERROR, stage);
        if (errcode.decimalValue().compareTo(BigDecimal.ZERO) != 0)
            throw new RegistrationException(Code.API_ERROR, stage, null, errcode.decimalValue());
        return root;
    }

    private static void checkAfterFailure(CallContext context, String stage) {
        try { context.check(); }
        catch (RegistrationException timing) {
            if (timing.code == Code.REQUEST_TIMEOUT) throw uncertain(stage, Code.REQUEST_TIMEOUT);
            throw timing;
        }
    }

    private static Credentials credentials(JsonNode root, String requestedMode, String deviceCode) {
        String returnedMode = optionalString(root, "mode", "poll");
        if (returnedMode == null && "STREAM".equals(requestedMode) && !root.has("mode")) returnedMode = "STREAM";
        if (!requestedMode.equals(returnedMode)) throw error(Code.PROTOCOL_ERROR, "poll");
        return new Credentials(requiredString(root, "client_id", "poll"), requiredString(root, "client_secret", "poll"),
                optionalString(root, "agent_id", "poll"), optionalString(root, "robot_code", "poll"),
                optionalString(root, "unified_app_id", "poll"), returnedMode, returnedRobotName(root),
                optionalNonBlankString(root, "user_id"), optionalNonBlankString(root, "corp_id"), deviceCode);
    }
    /** Optional identity from the server, never derived from the session code or any other field. */
    private static String optionalNonBlankString(JsonNode root, String name) {
        JsonNode value = root.get(name);
        if (value == null || value.isNull()) return null;
        String text = optionalString(root, name, "poll");
        return text.trim().isEmpty() ? null : text;
    }
    /**
     * Robot name reported on SUCCESS, returned as is. Absent, JSON null or blank means null;
     * any other JSON type is a protocol error, like the other optional string fields.
     */
    private static String returnedRobotName(JsonNode root) {
        JsonNode value = root.get("robot_name");
        if (value == null || value.isNull()) return null;
        if (!value.isTextual()) throw error(Code.PROTOCOL_ERROR, "poll");
        String name = value.textValue();
        return name.trim().isEmpty() ? null : name;
    }

    private static void validate(Options options, CancelToken token, QrCallback callback) {
        if (options == null || token == null || callback == null) throw error(Code.INVALID_OPTIONS, "validate");
        if (options.totalTimeoutMillis <= 0 || options.totalTimeoutMillis > MAX_DURATION_MS
                || options.requestTimeoutMillis <= 0 || options.requestTimeoutMillis > MAX_DURATION_MS)
            throw error(Code.INVALID_OPTIONS, "validate");
        String mode = options.mode == null ? "STREAM" : options.mode;
        if (!("STREAM".equals(mode) || "HTTPS".equals(mode))) throw error(Code.INVALID_OPTIONS, "validate");
        if ("HTTPS".equals(mode) ? !httpsUrl(options.outgoingUrl) : options.outgoingUrl != null)
            throw error(Code.INVALID_OPTIONS, "validate");
        String robotName = trimmedRobotName(options);
        if (robotName != null && robotName.length() > MAX_ROBOT_NAME_LENGTH)
            throw error(Code.INVALID_OPTIONS, "validate");
        String welcomeMessage = trimmedWelcomeMessage(options);
        // The server counts Unicode code points, not UTF-16 code units: one emoji is one.
        if (welcomeMessage != null && welcomeMessage.codePointCount(0, welcomeMessage.length()) > MAX_WELCOME_MESSAGE_LENGTH)
            throw error(Code.INVALID_OPTIONS, "validate");
        if (token.isCancelled() || Thread.currentThread().isInterrupted()) throw error(Code.ABORTED, "validate");
    }
    /** Requested robot name after trimming; null when not provided or blank. */
    private static String trimmedRobotName(Options options) {
        if (options.robotName == null) return null;
        String trimmed = options.robotName.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
    /** Requested welcome message after trimming; null when not provided or blank. */
    private static String trimmedWelcomeMessage(Options options) {
        if (options.welcomeMessage == null) return null;
        String trimmed = options.welcomeMessage.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
    /** The protocol carries settings as a JSON *string*; Jackson performs all escaping. */
    private static String settings(String robotName) {
        return JSON.createObjectNode().put("defaultRobotName", robotName).toString();
    }
    private static boolean httpsUrl(String text) {
        if (text == null) return false;
        try {
            URI uri = new URI(text);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && !uri.getHost().isEmpty() && uri.getRawUserInfo() == null
                    && (uri.getPort() == -1 || (uri.getPort() > 0 && uri.getPort() <= 65535));
        } catch (Exception ignored) { return false; }
    }
    private static String requiredString(JsonNode root, String name, String stage) {
        String value = optionalString(root, name, stage);
        if (value == null || value.trim().isEmpty()) throw error(Code.PROTOCOL_ERROR, stage);
        return value;
    }
    private static String optionalString(JsonNode root, String name, String stage) {
        JsonNode value = root.get(name);
        if (value == null) return null;
        if (!value.isTextual()) throw error(Code.PROTOCOL_ERROR, stage);
        return value.textValue();
    }
    private static long seconds(JsonNode root, String name, String stage) {
        JsonNode value = root.get(name);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()
                || value.longValue() <= 0 || value.longValue() > MAX_DURATION_MS / 1000)
            throw error(Code.PROTOCOL_ERROR, stage);
        return value.longValue() * 1000;
    }
    private static void notifyQr(QrCallback callback, QrInfo qr) {
        try { callback.onQr(qr); }
        catch (Throwable ignored) { throw error(Code.CALLBACK_ERROR, "callback"); }
    }
    private CallContext context(long deadline, long sessionDeadline, CancelToken token, String stage) {
        return new CallContext(deadline, sessionDeadline, clock, token, stage);
    }
    private static long add(long base, long delta) {
        return base > Long.MAX_VALUE - delta ? Long.MAX_VALUE : base + delta;
    }
    private static RegistrationException uncertain(String stage, Code otherwise) {
        if ("init".equals(stage)) return error(Code.INIT_OUTCOME_UNKNOWN, stage);
        if ("begin".equals(stage)) return error(Code.BEGIN_OUTCOME_UNKNOWN, stage);
        return error(otherwise, stage);
    }
    private static RegistrationException error(Code code, String stage) {
        return new RegistrationException(code, stage, null, null);
    }
}
