package example.dingtalk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Explicit opt-in only. Tests never exercise the --run path of this entry point. */
public final class Example {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MOCK_ROBOT_NAME = "MOCK 机器人";
    private static final String RENAMED_SUFFIX = "（已改名）";

    private Example() { }

    /** Parsed command line; mode and outgoingUrl are only meaningful when run is true. */
    static final class CommandLine {
        final boolean run;
        final String mode;
        final String outgoingUrl;
        final String robotName;
        final String welcomeMessage;
        CommandLine(boolean run, String mode, String outgoingUrl, String robotName, String welcomeMessage) {
            this.run = run;
            this.mode = mode;
            this.outgoingUrl = outgoingUrl;
            this.robotName = robotName;
            this.welcomeMessage = welcomeMessage;
        }
    }

    /**
     * Documented usage plus one optional --robot-name <name> and one optional --welcome-message <text> anywhere;
     * null means "show help".
     */
    static CommandLine parse(String[] args) {
        String robotName = null;
        String welcomeMessage = null;
        List<String> positional = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            // The value is whatever argument follows, even if it looks like another flag.
            if ("--robot-name".equals(args[i])) {
                if (robotName != null || i + 1 >= args.length) return null;
                robotName = args[++i];
            } else if ("--welcome-message".equals(args[i])) {
                if (welcomeMessage != null || i + 1 >= args.length) return null;
                welcomeMessage = args[++i];
            } else positional.add(args[i]);
        }
        int n = positional.size();
        if (n == 1 && "--mock".equals(positional.get(0))) return new CommandLine(false, null, null, robotName, welcomeMessage);
        if (n == 0 || !"--run".equals(positional.get(0)) || n > 3
                || (n > 1 && !"STREAM".equals(positional.get(1)) && !"HTTPS".equals(positional.get(1)))) return null;
        return new CommandLine(true, n > 1 ? positional.get(1) : "STREAM", n > 2 ? positional.get(2) : null, robotName,
                welcomeMessage);
    }

    public static void main(String[] args) {
        CommandLine command = parse(args);
        if (command == null) {
            System.out.println("Usage: --mock | --run [STREAM | HTTPS <outgoing-https-url>] [--robot-name <name>] [--welcome-message <text>]");
            System.out.println("No arguments: help only. --mock: offline. --run: explicit production registration.");
            return;
        }
        if (!command.run) {
            mock(command.robotName, command.welcomeMessage);
            return;
        }
        printRunNotices(command);
        CancelToken token = new CancelToken();
        Thread shutdown = new Thread(token::cancel, "registration-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdown);
        try {
            RegistrationClient.Credentials credentials = new RegistrationClient().registerApp(
                    new RegistrationClient.Options(null, command.mode, command.outgoingUrl, 7200000, 15000,
                            command.robotName, command.welcomeMessage, scope -> {
                        System.out.println("Scope grant guidance (manual only; not opened or authorized): " + scope.url);
                    }),
                    token, qr -> {
                        // Intentional display to the current user, not telemetry.
                        // In a hosted app replace this with a private UI.
                        System.out.println("Open this link privately; do not forward it or collect it in logs:");
                        System.out.println(qr.url);
                        System.out.println("Effective local verification window (seconds): " + qr.expiresIn);
                    }, status -> System.out.println("Status: " + status.name()));
            // Use credentials explicitly in your own secure code. Never print, persist, or connect here.
            if (credentials != null) {
                System.out.println("Registration completed.");
                // The robot name is not a secret, but only the server knows the effective name.
                if (credentials.robotName != null)
                    System.out.println("Robot name (effective, returned by the server): " + credentials.robotName);
                else
                    System.out.println("The server did not return a robot name; do not derive it from the requested name.");
                // Read-only follow-up, deliberately not sent by --run. The device code stays valid for 7200 s after
                // begin, so a host that wants the robot's *current* name (the user may rename it) calls
                //     new RegistrationClient().fetchRobotName(credentials.deviceCode, token)
                // which sends exactly one poll and returns the name or null. deviceCode is session-sensitive like the
                // secrets: never print or log it.
            }
        } catch (RegistrationClient.RegistrationException e) {
            System.err.println("Registration stopped: " + e.code + " (" + e.stage + ")");
        } finally {
            try { Runtime.getRuntime().removeShutdownHook(shutdown); }
            catch (IllegalStateException ignored) { /* JVM shutdown */ }
        }
    }

    /** Fixed safe text, printed before anything touches the network. */
    static void printRunNotices(CommandLine command) {
        System.out.println("WARNING: --run may create/connect an application and the platform may send a welcome message.");
        System.out.println("This example does not connect message channels or send messages itself. No secrets or session codes are printed.");
        if (command.robotName != null)
            System.out.println("--robot-name only prefills the name on the authorization page; the user may change it there.");
        if (command.welcomeMessage != null)
            System.out.println("--welcome-message: once the registration succeeds and the app is published (or approved), "
                    + "the platform has the new robot send this text to the creator; a failed send never changes the registration result.");
    }

    private static void mock(String robotName, String welcomeMessage) {
        final long[] now = {0};
        final int[] step = {0};
        final String[] publishedName = {MOCK_ROBOT_NAME};
        final String[] greetedWith = {null};
        String[] replies = {
                "{\"errcode\":0,\"nonce\":\"mock-nonce\",\"expires_in\":60}",
                "{\"errcode\":0,\"device_code\":\"mock-device\",\"user_code\":\"mock-user\","
                        + "\"verification_uri\":\"https://example.invalid/mock\","
                        + "\"verification_uri_complete\":\"https://example.invalid/mock?code=demo\",\"expires_in\":60,\"interval\":1}",
                "{\"errcode\":0,\"status\":\"WAITING\"}",
                "{\"errcode\":0,\"status\":\"SCANNED\"}",
                null, // SUCCESS is composed once the requested name is known.
                null // The extra read-only poll after registration: renamed meanwhile, credentials repeated like a real server.
        };
        RegistrationClient.Clock clock = new RegistrationClient.Clock() {
            public long monotonicMillis() { return now[0]; }
            public long unixMillis() { return 1700000000000L + now[0]; }
        };
        RegistrationClient client = new RegistrationClient((path, body, context) -> {
            context.check();
            if (path.endsWith("/begin")) {
                // Like the server: the requested default name is what gets published; welcome_message is a top-level field.
                JsonNode request = JSON.readTree(body);
                JsonNode settings = request.get("settings");
                if (settings != null && settings.isTextual())
                    publishedName[0] = JSON.readTree(settings.textValue()).path("defaultRobotName").asText();
                JsonNode welcome = request.get("welcome_message");
                if (welcome != null && welcome.isTextual()) greetedWith[0] = welcome.textValue();
            }
            int index = step[0]++;
            if (index >= replies.length) throw new IllegalStateException("No mock reply left");
            String reply = replies[index];
            if (index == 4) reply = JSON.createObjectNode().put("errcode", 0).put("status", "SUCCESS")
                    .put("client_id", "mock-id").put("client_secret", "mock-secret")
                    .put("robot_name", publishedName[0]).toString();
            else if (index == 5) reply = JSON.createObjectNode().put("errcode", 0).put("status", "SUCCESS")
                    .put("client_id", "mock-id").put("client_secret", "mock-secret").put("agent_id", "mock-agent")
                    .put("robot_code", "mock-robot-code").put("unified_app_id", "mock-app").put("mode", "STREAM")
                    .put("robot_name", publishedName[0] + RENAMED_SUFFIX).toString();
            return new RegistrationClient.Response(200, reply.getBytes(StandardCharsets.UTF_8));
        }, clock, (millis, context) -> {
            context.check();
            now[0] += millis;
            context.check();
        });
        CancelToken token = new CancelToken();
        RegistrationClient.Credentials credentials;
        try {
            credentials = client.registerApp(
                    new RegistrationClient.Options("mock-source", null, null, 7200000, 15000)
                            .withRobotName(robotName).withWelcomeMessage(welcomeMessage)
                            .withScopeGrantReady(scope -> System.out.println(
                                    "Scope grant guidance (mock; not opened or authorized): " + scope.url)), token,
                    qr -> System.out.println("Mock QR ready (offline; no browser or HTTP)."),
                    status -> System.out.println("Status: " + status.name()));
        } catch (RegistrationClient.RegistrationException e) {
            // e.g. --robot-name longer than RegistrationClient.MAX_ROBOT_NAME_LENGTH, or a --welcome-message
            // of 500+ code points.
            System.err.println("Registration stopped (mock): " + e.code + " (" + e.stage + ")");
            return;
        }
        System.out.println("Registration completed (mock). Credentials not printed.");
        if (credentials.robotName != null) System.out.println("Robot name (mock): " + credentials.robotName);
        else System.out.println("The mock server did not return a robot name.");
        if (greetedWith[0] != null)
            System.out.println("Welcome message (mock; as the mock server received it in the begin request): " + greetedWith[0]);
        // The device code is valid for 7200 s after begin, so polling again is a read-only way to learn the current
        // name. The mock answers like the real server: the renamed name, plus the credentials again (discarded).
        try {
            String current = client.fetchRobotName(credentials.deviceCode, token);
            System.out.println(current != null
                    ? "Robot name now (mock; from an extra read-only poll, simulated and not returned by a real server): " + current
                    : "Robot name now (mock; the extra read-only poll returned no name).");
        } catch (RegistrationClient.RegistrationException e) {
            System.err.println("Robot name lookup stopped (mock): " + e.code + " (" + e.stage + ")");
        }
    }
}
