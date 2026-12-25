package tagpacks.magid.openai.pack;

import com.fasterxml.jackson.databind.JsonNode;
import com.zarterstein.magid.api.tags.BadTagAttributeException;
import com.zarterstein.magid.api.tags.TagException;
import com.zarterstein.magid.api.tags.TagProcessorResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import tagpacks.magid.openai.pack.utilities.Utilities;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code <oai-reply>} against the fake endpoint: the messages it sends, the answer it shows (whole or streamed), its
 * receivers, and what it does when the model can't answer.
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (human-supervised agentic implementation)
 */
class ReplyTagTest {

    private static final Pattern FENCED = Pattern.compile("(?s)<<<INPUT (\\w+)\n(.*)\nINPUT (\\w+)>>>");

    private final TagTestKit kit = new TagTestKit();

    @BeforeEach
    void freshCircuitBreaker() {
        ServerWideConfig.forgetEndpoints();
    }

    @AfterEach
    void stopEndpoint() {
        kit.stop();
        ServerWideConfig.forgetEndpoints();
    }

    private static Map<String, String> attrs(String... pairs) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) map.put(pairs[i], pairs[i + 1]);
        return map;
    }

    /** Configures a model on the fake endpoint, without retries. */
    private void configure(String... pairs) {
        Map<String, String> attributes = attrs("type", "local", "url", kit.url() + "/v1", "model", "m", "max-retries", "0");
        attributes.putAll(attrs(pairs));
        kit.run(new CfgTag(), TagTestKit.element("oai-cfg", attributes));
    }

    /** Runs {@code <oai-reply>} as in a description and returns its text. */
    private String reply(String... pairs) {
        return kit.run(new ReplyTag(), TagTestKit.element("oai-reply", attrs(pairs))).get(TagProcessorResult.TEXT);
    }

    /** The messages of the last request. */
    private JsonNode messages() throws Exception {
        return kit.lastRequest().json().path("messages");
    }

    @Nested
    @DisplayName("The messages")
    class Messages {

        @Test
        @DisplayName("System: the guideline, the persona's rule, then the fence's rule; user: the request between nonce markers")
        void guidelinePersonaFence() throws Exception {
            configure("guideline", "No markdown.");
            kit.symbols.put("^ai-persona/butler", "You are a butler.");

            reply("request", "Who are you?", "persona", "butler");

            JsonNode messages = messages();
            assertEquals(2, messages.size(), messages.toString());
            assertEquals("system", messages.get(0).path("role").asText());
            String system = messages.get(0).path("content").asText();
            assertTrue(system.startsWith("No markdown.; You are a butler.\n\n"), system);
            Matcher fenced = FENCED.matcher(messages.get(1).path("content").asText());
            assertTrue(fenced.matches(), messages.get(1).toString());
            assertEquals("Who are you?", fenced.group(2));
            assertEquals(fenced.group(1), fenced.group(3));
            assertTrue(system.contains("<<<INPUT " + fenced.group(1)), system);
        }

        @Test
        @DisplayName("Each reply has its own nonce")
        void freshNonce() throws Exception {
            configure();
            reply("request", "One");
            Matcher first = FENCED.matcher(messages().get(1).path("content").asText());
            reply("request", "Two");
            Matcher second = FENCED.matcher(messages().get(1).path("content").asText());

            assertTrue(first.matches() && second.matches());
            assertNotEquals(first.group(1), second.group(1));
        }

        @Test
        @DisplayName("fence=\"no\": the request as it is; no system message without guideline and persona")
        void unfenced() throws Exception {
            configure();

            reply("request", "Describe the hall.", "fence", "no");

            JsonNode messages = messages();
            assertEquals(1, messages.size(), messages.toString());
            assertEquals("user", messages.get(0).path("role").asText());
            assertEquals("Describe the hall.", messages.get(0).path("content").asText());
        }

        @Test
        @DisplayName("fence follows Magid's yes/no rule: \"false\" sends the request as it is")
        void unfencedByFalse() throws Exception {
            configure();

            reply("request", "Describe the hall.", "fence", "false");

            JsonNode messages = messages();
            assertEquals(1, messages.size(), messages.toString());
            assertEquals("Describe the hall.", messages.get(0).path("content").asText());
        }

        @Test
        @DisplayName("An undefined persona: the model answers without a role")
        void undefinedPersona() throws Exception {
            configure("guideline", "No markdown.");

            assertEquals("Hello.", reply("request", "Hi", "persona", "ghost", "fence", "no"));
            assertEquals("No markdown.", messages().get(0).path("content").asText());
        }

        @Test
        @DisplayName("temperature of the reply goes with its request; one that isn't a number is left out")
        void temperature() throws Exception {
            configure();
            reply("request", "Hi", "temperature", "0.3");
            assertEquals(0.3, kit.lastRequest().json().path("temperature").asDouble());

            reply("request", "Hi", "temperature", "hot");
            assertTrue(kit.lastRequest().json().path("temperature").isMissingNode(), kit.lastRequest().body());
        }
    }

    @Nested
    @DisplayName("A whole answer")
    class Whole {

        @Test
        @DisplayName("The answer is the text; the receivers get the text, SUCCESS and the time")
        void answerAndReceivers() {
            configure();
            kit.chatAnswer = "Good evening.";

            String text = reply("request", "Hi", "receiver", "$said", "status-receiver", "$how", "time-receiver", "$ms");

            assertEquals("Good evening.", text);
            assertEquals("Good evening.", kit.symbols.get("$said"));
            assertEquals("SUCCESS", kit.symbols.get("$how"));
            assertInstanceOf(Integer.class, kit.symbols.get("$ms"));
            assertTrue((Integer) kit.symbols.get("$ms") >= 0);
        }

        @Test
        @DisplayName("stream follows Magid's yes/no rule: \"false\" waits for the whole answer")
        void streamFalse() {
            configure();
            kit.stream = new TagTestKit.RecordingStream();

            assertEquals("Hello.", reply("request", "Hi", "stream", "false", "status-receiver", "$how"));
            assertEquals("SUCCESS", kit.symbols.get("$how"));
        }

        @Test
        @DisplayName("stream=\"no\": the whole answer even when the client takes streams")
        void streamNo() {
            configure();
            kit.stream = new TagTestKit.RecordingStream();

            assertEquals("Hello.", reply("request", "Hi", "stream", "no", "status-receiver", "$how"));
            assertEquals("SUCCESS", kit.symbols.get("$how"));
            assertNull(kit.stream.warmUp);
        }

        @Test
        @DisplayName("With a receiver the answer never streams: the receiver needs the text")
        void receiverDoesNotStream() {
            configure();
            kit.stream = new TagTestKit.RecordingStream();

            assertEquals("Hello.", reply("request", "Hi", "receiver", "$said"));
            assertEquals("Hello.", kit.symbols.get("$said"));
            assertFalse(kit.lastRequest().body().contains("\"stream\":true"), kit.lastRequest().body());
        }

        @Test
        @DisplayName("In an action the answer is narrated")
        void actionNarrates() {
            configure();
            ReplyTag tag = new ReplyTag();
            tag.bind(TagTestKit.element("oai-reply", attrs("request", "Hi")), kit.context);

            tag.execute();
            assertEquals(List.of("Hello."), kit.narrated);
        }

        @Test
        @DisplayName("In an action with a receiver the answer is stored, not narrated")
        void actionWithReceiverIsSilent() {
            configure();
            ReplyTag tag = new ReplyTag();
            tag.bind(TagTestKit.element("oai-reply", attrs("request", "Hi", "receiver", "$said")), kit.context);

            tag.execute();
            assertTrue(kit.narrated.isEmpty(), kit.narrated.toString());
            assertEquals("Hello.", kit.symbols.get("$said"));
        }
    }

    @Nested
    @DisplayName("A streamed answer")
    class Streamed {

        @Test
        @DisplayName("The text is the stream's placeholder; the warm-up shows, the pieces are appended, the stream ends with the whole")
        void streams() throws Exception {
            configure();
            kit.stream = new TagTestKit.RecordingStream();
            kit.tokens = List.of("Good ", "evening.");

            String text = reply("request", "Hi", "warm-up", "The butler thinks…", "status-receiver", "$how",
                    "time-receiver", "$ms");

            assertEquals(kit.stream.placeholder(), text);
            assertEquals("STREAMING", kit.symbols.get("$how"));
            assertInstanceOf(Integer.class, kit.symbols.get("$ms"));
            assertTrue(kit.stream.awaitEnd(), "the stream ends");
            assertEquals("The butler thinks…", kit.stream.warmUp);
            assertEquals(List.of("Good ", "evening."), kit.stream.appended);
            assertEquals("Good evening.", kit.stream.doneWith);
            assertTrue(kit.lastRequest().json().path("stream").asBoolean());
        }

        @Test
        @DisplayName("A stream whose endpoint fails ends with the fallback and counts against the circuit breaker")
        void streamFails() throws Exception {
            configure();
            kit.stream = new TagTestKit.RecordingStream();
            kit.chatStatus = 503;

            reply("request", "Hi", "fallback", "Silence.");

            assertTrue(kit.stream.awaitEnd(), "the stream ends");
            assertEquals("Silence.", kit.stream.failedWith);
            ServerWideConfig breaker = new ServerWideConfig(kit.context.pluginProps());
            breaker.reportFailed(kit.url() + "/v1");
            assertTrue(breaker.reportFailed(kit.url() + "/v1"), "the stream's failure was the first of three");
        }

        @Test
        @DisplayName("A client that takes no streams gets the whole answer")
        void noStreamsInClient() {
            configure();

            assertEquals("Hello.", reply("request", "Hi", "status-receiver", "$how"));
            assertEquals("SUCCESS", kit.symbols.get("$how"));
        }
    }

    @Nested
    @DisplayName("When the model can't answer")
    class Failing {

        @Test
        @DisplayName("A 5xx: the fallback, FAIL, the receiver gets the fallback")
        void serverError() {
            configure();
            kit.chatStatus = 500;

            assertEquals("Silence.", reply("request", "Hi", "fallback", "Silence.", "receiver", "$said",
                    "status-receiver", "$how", "time-receiver", "$ms"));
            assertEquals("Silence.", kit.symbols.get("$said"));
            assertEquals("FAIL", kit.symbols.get("$how"));
            assertInstanceOf(Integer.class, kit.symbols.get("$ms"));
        }

        @Test
        @DisplayName("Without fallback a failed reply shows nothing")
        void noFallback() {
            configure();
            kit.chatStatus = 500;

            assertEquals("", reply("request", "Hi"));
        }

        @Test
        @DisplayName("Failures in a row take the endpoint for dead: the next reply sends no request")
        void circuitBreaker() {
            configure();
            kit.chatStatus = 500;
            for (int i = 0; i < Constants.DEFAULT_PER_URL_ATTEMPTS; i++) reply("request", "Hi");
            int sent = kit.requests.size();
            kit.chatStatus = 200;

            assertEquals("Silence.", reply("request", "Hi", "fallback", "Silence."));
            assertEquals(sent, kit.requests.size());
        }

        @Test
        @DisplayName("A refused key (401) doesn't count against the circuit breaker")
        void refusalIsAlive() {
            configure();
            kit.chatStatus = 401;
            for (int i = 0; i < Constants.DEFAULT_PER_URL_ATTEMPTS + 1; i++) {
                assertEquals("No.", reply("request", "Hi", "fallback", "No."));
            }

            assertEquals(Constants.DEFAULT_PER_URL_ATTEMPTS + 1, kit.requests.size());
            assertFalse(new ServerWideConfig(kit.context.pluginProps()).isDead(kit.url() + "/v1"));
        }

        @Test
        @DisplayName("A 404: the model is NOT_FOUND, and later replies fail without a request")
        void modelNotFound() {
            configure();
            kit.chatStatus = 404;

            assertEquals("Gone.", reply("request", "Hi", "fallback", "Gone."));
            assertEquals("NOT_FOUND", Utilities.getModelAttribute(kit.context, "", Constants.STATUS_ATTR));
            int sent = kit.requests.size();
            assertEquals("Gone.", reply("request", "Hi", "fallback", "Gone."));
            assertEquals(sent, kit.requests.size());
        }

        @Test
        @DisplayName("A timeout: the fallback, and it counts against the circuit breaker")
        void timeout() {
            configure("timeout", "300ms");
            kit.delayMs = 1500;

            assertEquals("Late.", reply("request", "Hi", "fallback", "Late.", "status-receiver", "$how"));
            assertEquals("FAIL", kit.symbols.get("$how"));
            ServerWideConfig breaker = new ServerWideConfig(kit.context.pluginProps());
            breaker.reportFailed(kit.url() + "/v1");
            assertTrue(breaker.reportFailed(kit.url() + "/v1"), "the timeout was the first of three failures");
        }

        @Test
        @DisplayName("An empty answer: the fallback")
        void emptyAnswer() {
            configure();
            kit.chatAnswer = "";

            assertEquals("Silence.", reply("request", "Hi", "fallback", "Silence.", "status-receiver", "$how"));
            assertEquals("FAIL", kit.symbols.get("$how"));
        }

        @Test
        @DisplayName("A model that isn't usable (ERROR): the fallback, no request")
        void unusableModel() {
            kit.run(new CfgTag(), TagTestKit.element("oai-cfg", attrs("type", "generic", "model", "m")));

            assertEquals("Silence.", reply("request", "Hi", "fallback", "Silence.", "status-receiver", "$how"));
            assertEquals("FAIL", kit.symbols.get("$how"));
            assertTrue(kit.requests.isEmpty(), kit.requests.toString());
        }
    }

    @Nested
    @DisplayName("Author errors")
    class AuthorErrors {

        @Test
        @DisplayName("A model-id no <oai-cfg> set up stops the story")
        void unknownModelId() {
            configure();

            assertThrows(BadTagAttributeException.class, () -> reply("request", "Hi", "model-id", "nobody"));
        }

        @Test
        @DisplayName("No model-id and no default model stops the story")
        void noDefaultModel() {
            assertThrows(TagException.class, () -> reply("request", "Hi"));
        }

        @Test
        @DisplayName("Without request the tag stops the story")
        void missingRequest() {
            configure();

            assertThrows(TagException.class, () -> reply("fallback", "Silence."));
        }
    }
}
