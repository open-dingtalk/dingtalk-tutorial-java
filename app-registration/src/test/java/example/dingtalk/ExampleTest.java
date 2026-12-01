package example.dingtalk;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;

import static org.junit.Assert.*;

public class ExampleTest {
    private static final String[] SECRETS = {"mock-secret", "mock-nonce", "mock-device", "mock-user",
            "mock-agent", "mock-robot-code", "mock-app", "verification_uri", "example.invalid"};
    private static final String WELCOME_LINE =
            "Welcome message (mock; as the mock server received it in the begin request): ";
    private static final String SCOPE_LINE = "Scope grant guidance (mock; not opened or authorized): "
            + "https://open-dev.dingtalk.com/page/scope?clientId=mock-id&source=mock-source";
    private static final String RENAMED_LINE =
            "Robot name now (mock; from an extra read-only poll, simulated and not returned by a real server): ";

    private static String output(String... args) throws Exception {
        return captured(() -> Example.main(args));
    }
    /** Runs the action with stdout captured and stderr untouched; returns stdout. */
    private static String captured(Runnable action) throws Exception {
        PrintStream original = System.out;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (PrintStream stream = new PrintStream(bytes, true, "UTF-8")) {
            System.setOut(stream);
            action.run();
        } finally { System.setOut(original); }
        return bytes.toString("UTF-8");
    }
    private static void assertNoSecrets(String text) {
        for (String secret : SECRETS) assertFalse(text, text.contains(secret));
    }
    /** Runs main with stdout and stderr captured separately; returns {stdout, stderr}. */
    private static String[] outputAndError(String... args) throws Exception {
        PrintStream originalOut = System.out, originalErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream(), err = new ByteArrayOutputStream();
        try (PrintStream outStream = new PrintStream(out, true, "UTF-8");
             PrintStream errStream = new PrintStream(err, true, "UTF-8")) {
            System.setOut(outStream);
            System.setErr(errStream);
            Example.main(args);
        } finally { System.setOut(originalOut); System.setErr(originalErr); }
        return new String[]{out.toString("UTF-8"), err.toString("UTF-8")};
    }

    @Test public void noArgumentsOnlyShowsHelp() throws Exception {
        String text = output();
        assertTrue(text.contains("Usage:"));
        assertTrue(text.contains("--mock"));
        assertTrue(text.contains("--run"));
        assertTrue(text.contains("--robot-name"));
        assertTrue(text.contains("--welcome-message"));
        assertFalse(text.contains("Status:"));
    }

    @Test public void mockIsOfflineAndDoesNotPrintCredentialsOrSessionCodes() throws Exception {
        String text = output("--mock");
        assertTrue(text.contains("offline"));
        assertTrue(text.contains("Status: WAITING"));
        assertTrue(text.contains("Status: SCANNED"));
        assertTrue(text.contains("Status: SUCCESS"));
        assertTrue(text.contains("Registration completed (mock)"));
        assertTrue(text.contains("Robot name (mock): MOCK 机器人"));
        assertTrue(text.contains(SCOPE_LINE));
        assertTrue(text.contains("not opened or authorized"));
        assertTrue(text.contains(RENAMED_LINE + "MOCK 机器人（已改名）\n"));
        assertFalse(text.contains("Welcome message"));
        assertNoSecrets(text);
    }

    @Test public void mockWithRobotNameAndWelcomeMessagePrintsScopeGuidanceWithoutLeakingSecrets() throws Exception {
        String text = output("--mock", "--robot-name", "灵跃", "--welcome-message", "你好");
        assertTrue(text.contains(SCOPE_LINE));
        assertTrue(text.contains("Welcome message (mock"));
        assertTrue(text.contains("Robot name (mock): 灵跃"));
        assertNoSecrets(text);
    }

    @Test public void mockWithRobotNamePrintsItAsMockAndNothingSensitive() throws Exception {
        String text = output("--mock", "--robot-name", "灵跃");
        assertTrue(text.contains("Status: SUCCESS"));
        assertTrue(text.contains("Registration completed (mock)"));
        assertTrue(text.contains("Robot name (mock): 灵跃"));
        assertFalse(text.contains("MOCK 机器人"));
        assertNoSecrets(text);
        // The flag may come first, and special characters survive the settings JSON-string round trip.
        String special = "\"quoted\" \\ slash \n <>& 😀";
        String other = output("--robot-name", special, "--mock");
        assertTrue(other.contains("Robot name (mock): " + special));
        assertNoSecrets(other);
        // Blank names are "not provided", so the mock server falls back to its fixed name.
        assertTrue(output("--mock", "--robot-name", "   ").contains("Robot name (mock): MOCK 机器人"));
    }

    @Test public void mockRejectsOverlongRobotNameWithASafeSingleLine() throws Exception {
        StringBuilder name = new StringBuilder();
        while (name.length() <= RegistrationClient.MAX_ROBOT_NAME_LENGTH) name.append("mock-secret ");
        String[] streams = outputAndError("--mock", "--robot-name", name.toString());
        assertEquals("", streams[0]);
        assertEquals("Registration stopped (mock): INVALID_OPTIONS (validate)", streams[1].trim());
        assertNoSecrets(streams[0] + streams[1]);
    }

    @Test public void mockWithRobotNameAndWelcomeMessagePrintsBothAndTheRenamedName() throws Exception {
        String text = output("--mock", "--robot-name", "灵跃", "--welcome-message", "你好");
        assertTrue(text.contains("Status: SUCCESS"));
        assertTrue(text.contains("Registration completed (mock)"));
        assertTrue(text.contains("Robot name (mock): 灵跃\n"));
        assertTrue(text.contains(WELCOME_LINE + "你好\n"));
        assertTrue(text.contains(RENAMED_LINE + "灵跃（已改名）\n"));
        assertFalse(text.contains("MOCK 机器人"));
        assertNoSecrets(text);
        // Both flags may come first and in either order; the mock server sees the trimmed text.
        String other = output("--welcome-message", "  你好  ", "--robot-name", "灵跃", "--mock");
        assertTrue(other.contains(WELCOME_LINE + "你好\n"));
        assertFalse(other.contains("你好  "));
        assertTrue(other.contains("Robot name (mock): 灵跃\n"));
        assertNoSecrets(other);
        // Blank text is "not provided": nothing to show, the extra poll still reports the default name renamed.
        String blank = output("--mock", "--welcome-message", "   ");
        assertFalse(blank.contains("Welcome message"));
        assertTrue(blank.contains(RENAMED_LINE + "MOCK 机器人（已改名）\n"));
        assertNoSecrets(blank);
    }

    @Test public void mockRejectsOverlongWelcomeMessageWithASafeSingleLine() throws Exception {
        StringBuilder text = new StringBuilder();
        while (text.codePointCount(0, text.length()) <= RegistrationClient.MAX_WELCOME_MESSAGE_LENGTH)
            text.append("mock-secret ");
        String[] streams = outputAndError("--mock", "--welcome-message", text.toString());
        assertEquals("", streams[0]);
        assertEquals("Registration stopped (mock): INVALID_OPTIONS (validate)", streams[1].trim());
        assertNoSecrets(streams[0] + streams[1]);
        // 499 code points pass and reach the mock server trimmed; nothing reaches stderr.
        StringBuilder ok = new StringBuilder();
        while (ok.length() < RegistrationClient.MAX_WELCOME_MESSAGE_LENGTH) ok.append('a');
        String[] passed = outputAndError("--mock", "--welcome-message", "  " + ok + "  ");
        assertEquals("", passed[1]);
        assertTrue(passed[0].contains(WELCOME_LINE + ok + "\n"));
        assertNoSecrets(passed[0]);
    }

    @Test public void welcomeMessageFlagIsAcceptedAnywhereForMockAndRun() {
        Example.CommandLine c = Example.parse(new String[]{"--mock", "--welcome-message", "你好"});
        assertNotNull(c);
        assertFalse(c.run);
        assertEquals("你好", c.welcomeMessage);
        assertNull(c.robotName);
        c = Example.parse(new String[]{"--welcome-message", "你好", "--mock"});
        assertNotNull(c);
        assertFalse(c.run);
        assertEquals("你好", c.welcomeMessage);
        c = Example.parse(new String[]{"--run", "--welcome-message", "你好"});
        assertNotNull(c);
        assertTrue(c.run);
        assertEquals("STREAM", c.mode);
        assertNull(c.outgoingUrl);
        assertEquals("你好", c.welcomeMessage);
        String url = "https://cb.example.invalid/x";
        for (String[] args : new String[][]{{"--run", "HTTPS", url, "--robot-name", "灵跃", "--welcome-message", "你好"},
                {"--welcome-message", "你好", "--run", "HTTPS", url, "--robot-name", "灵跃"},
                {"--run", "--robot-name", "灵跃", "HTTPS", url, "--welcome-message", "你好"}}) {
            c = Example.parse(args);
            assertNotNull(String.join(" ", args), c);
            assertTrue(c.run);
            assertEquals("HTTPS", c.mode);
            assertEquals(url, c.outgoingUrl);
            assertEquals("灵跃", c.robotName);
            assertEquals("你好", c.welcomeMessage);
        }
    }

    @Test public void welcomeMessageFlagNeedsExactlyOneValue() throws Exception {
        for (String[] args : new String[][]{{"--mock", "--welcome-message"}, {"--run", "--welcome-message"},
                {"--welcome-message"}, {"--welcome-message", "x"}, {"--mock", "--welcome-message", "a", "--welcome-message", "b"},
                {"--run", "STREAM", "--welcome-message"}}) assertNull(String.join(" ", args), Example.parse(args));
        for (String[] args : new String[][]{{"--mock", "--welcome-message"}, {"--mock", "--welcome-message", "a", "--welcome-message", "b"}})
            assertTrue(output(args).startsWith("Usage:"));
        // The value is whatever follows the flag, even when it looks like another flag.
        Example.CommandLine c = Example.parse(new String[]{"--mock", "--welcome-message", "--robot-name"});
        assertNotNull(c);
        assertFalse(c.run);
        assertEquals("--robot-name", c.welcomeMessage);
        assertNull(c.robotName);
    }

    @Test public void runNoticesExplainTheWelcomeMessageWithoutPrintingSecrets() throws Exception {
        String plain = captured(() -> Example.printRunNotices(Example.parse(new String[]{"--run"})));
        assertTrue(plain.contains("WARNING"));
        assertTrue(plain.contains("welcome message"));
        assertFalse(plain.contains("--welcome-message"));
        assertFalse(plain.contains("--robot-name"));
        assertNoSecrets(plain);
        String withText = captured(() -> Example.printRunNotices(
                Example.parse(new String[]{"--run", "--robot-name", "灵跃", "--welcome-message", "mock-secret"})));
        assertTrue(withText.contains("--robot-name"));
        assertTrue(withText.contains("--welcome-message"));
        assertTrue(withText.contains("registration succeeds"));
        assertTrue(withText.contains("creator"));
        // The text itself is not echoed, and neither is anything sensitive.
        assertFalse(withText.contains("mock-secret"));
        assertNoSecrets(withText);
    }

    @Test public void robotNameFlagIsAcceptedAnywhereForMockAndRun() {
        Example.CommandLine c = Example.parse(new String[]{"--mock", "--robot-name", "灵跃"});
        assertNotNull(c);
        assertFalse(c.run);
        assertEquals("灵跃", c.robotName);
        c = Example.parse(new String[]{"--robot-name", "灵跃", "--mock"});
        assertNotNull(c);
        assertFalse(c.run);
        assertEquals("灵跃", c.robotName);
        c = Example.parse(new String[]{"--run", "--robot-name", "灵跃"});
        assertNotNull(c);
        assertTrue(c.run);
        assertEquals("STREAM", c.mode);
        assertNull(c.outgoingUrl);
        assertEquals("灵跃", c.robotName);
        String url = "https://cb.example.invalid/x";
        for (String[] args : new String[][]{{"--run", "HTTPS", url, "--robot-name", "灵跃"},
                {"--run", "--robot-name", "灵跃", "HTTPS", url}, {"--robot-name", "灵跃", "--run", "HTTPS", url}}) {
            c = Example.parse(args);
            assertNotNull(c);
            assertTrue(c.run);
            assertEquals("HTTPS", c.mode);
            assertEquals(url, c.outgoingUrl);
            assertEquals("灵跃", c.robotName);
        }
        c = Example.parse(new String[]{"--run", "STREAM", "--robot-name", "灵跃"});
        assertNotNull(c);
        assertTrue(c.run);
        assertEquals("STREAM", c.mode);
        assertNull(c.outgoingUrl);
    }

    @Test public void legacyFormsAreUnchangedWithoutRobotName() {
        Example.CommandLine mock = Example.parse(new String[]{"--mock"});
        assertNotNull(mock);
        assertFalse(mock.run);
        assertNull(mock.robotName);
        assertNull(mock.welcomeMessage);
        Example.CommandLine run = Example.parse(new String[]{"--run"});
        assertNotNull(run);
        assertTrue(run.run);
        assertEquals("STREAM", run.mode);
        assertNull(run.outgoingUrl);
        assertNull(run.robotName);
        assertNull(run.welcomeMessage);
        // Still left to the client to reject, exactly like before.
        Example.CommandLine noUrl = Example.parse(new String[]{"--run", "HTTPS"});
        assertNotNull(noUrl);
        assertEquals("HTTPS", noUrl.mode);
        assertNull(noUrl.outgoingUrl);
        Example.CommandLine badMode = Example.parse(new String[]{"--run", "STREAM", "https://x.invalid"});
        assertNotNull(badMode);
        assertEquals("STREAM", badMode.mode);
        assertEquals("https://x.invalid", badMode.outgoingUrl);
    }

    @Test public void robotNameFlagNeedsExactlyOneValue() throws Exception {
        for (String[] args : new String[][]{{"--mock", "--robot-name"}, {"--run", "--robot-name"}, {"--robot-name"},
                {"--robot-name", "x"}, {"--mock", "--robot-name", "a", "--robot-name", "b"},
                {"--run", "STREAM", "--robot-name"}}) assertNull(String.join(" ", args), Example.parse(args));
        for (String[] args : new String[][]{{"--mock", "--robot-name"}, {"--mock", "--robot-name", "a", "--robot-name", "b"}})
            assertTrue(output(args).startsWith("Usage:"));
        // The value is whatever follows the flag, even when it looks like another flag.
        Example.CommandLine c = Example.parse(new String[]{"--mock", "--robot-name", "--run"});
        assertNotNull(c);
        assertFalse(c.run);
        assertEquals("--run", c.robotName);
    }

    @Test public void unknownFlagsOnlyShowHelp() throws Exception {
        assertTrue(output("--unknown").startsWith("Usage:"));
        assertTrue(output("--live").startsWith("Usage:"));
        assertTrue(output("--mock", "extra").startsWith("Usage:"));
        assertTrue(output("--robot-name").startsWith("Usage:"));
        assertTrue(output("--welcome-message").startsWith("Usage:"));
    }
}
