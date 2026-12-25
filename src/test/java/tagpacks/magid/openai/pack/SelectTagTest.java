package tagpacks.magid.openai.pack;

import com.fasterxml.jackson.databind.JsonNode;
import com.zarterstein.magid.api.tags.BadTagAttributeException;
import com.zarterstein.magid.api.tags.MissingTagAttributeException;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import tagpacks.magid.openai.pack.utilities.Utilities;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code <oai-select>} against the fake endpoint: the request it sends, the answers it writes (all or nothing), what
 * it does when the model can't answer, and the author's mistakes it stops.
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (human-supervised agentic implementation)
 */
class SelectTagTest {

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

    private static TagElement option(String value, String when, String... more) {
        Map<String, String> attributes = attrs("value", value, "when", when);
        attributes.putAll(attrs(more));
        return TagTestKit.element("oai-option", attributes);
    }

    /** The usual options: worthy, unworthy. */
    private static List<TagElement> worthyOrNot() {
        return List.of(option("worthy", "they think of others"), option("unworthy", "they think of themselves"));
    }

    /** Runs {@code <oai-select>} with these attributes (receiver {@code $verdict} unless given) and children. */
    private void select(Map<String, String> attributes, List<TagElement> children) {
        Map<String, String> all = attrs("input", "I share my bread.", "rule", "Is the speaker worthy?",
                "receiver", "$verdict");
        all.putAll(attributes);
        kit.run(new SelectTag(), TagTestKit.element("oai-select", all, children.toArray(TagElement[]::new)));
    }

    private void select(List<TagElement> children) {
        select(Map.of(), children);
    }

    private static List<TagElement> with(List<TagElement> first, TagElement... more) {
        List<TagElement> all = new ArrayList<>(first);
        all.addAll(List.of(more));
        return all;
    }

    private JsonNode body() throws Exception {
        return kit.lastRequest().json();
    }

    @Nested
    @DisplayName("The request")
    class Requests {

        @Test
        @DisplayName("System: the rule, the categories and the keys; user: the input between nonce markers")
        void messages() throws Exception {
            configure();
            kit.chatAnswer = "{\"category\":\"worthy\"}";

            select(worthyOrNot());

            JsonNode messages = body().path("messages");
            assertEquals(2, messages.size(), messages.toString());
            String system = messages.get(0).path("content").asText();
            assertTrue(system.contains("Is the speaker worthy?"), system);
            assertTrue(system.contains("``worthy`` WHEN THIS IS MOST LIKELY: they think of others"), system);
            assertTrue(system.contains("Its keys, in this order: category"), system);
            Matcher fenced = FENCED.matcher(messages.get(1).path("content").asText());
            assertTrue(fenced.matches(), messages.get(1).toString());
            assertEquals("I share my bread.", fenced.group(2));
            assertEquals(fenced.group(1), fenced.group(3));
            assertTrue(system.contains("<<<INPUT " + fenced.group(1)), system);
        }

        @Test
        @DisplayName("The answer's JSON schema: category an enum of the values, then the flags and assessments, all required")
        void schema() throws Exception {
            configure();
            kit.chatAnswer = "{\"category\":\"worthy\",\"food\":true,\"mood\":\"calm\",\"anger\":3}";

            select(with(worthyOrNot(),
                    TagTestKit.element("oai-flag", attrs("name", "food", "when", "about food", "receiver", "$food")),
                    TagTestKit.element("oai-assess", attrs("name", "mood", "ask", "mood?", "one-of", "calm, angry",
                            "receiver", "$mood")),
                    TagTestKit.element("oai-assess", attrs("name", "anger", "ask", "how angry?", "min", "0", "max", "10",
                            "receiver", "$anger"))));

            JsonNode format = body().path("response_format");
            assertEquals("json_schema", format.path("type").asText(), format.toString());
            JsonNode schema = format.path("json_schema").path("schema");
            assertEquals("[\"worthy\",\"unworthy\"]", schema.path("properties").path("category").path("enum").toString());
            assertEquals("boolean", schema.path("properties").path("food").path("type").asText(), schema.toString());
            assertEquals("[\"calm\",\"angry\"]", schema.path("properties").path("mood").path("enum").toString());
            assertEquals("integer", schema.path("properties").path("anger").path("type").asText(), schema.toString());
            assertEquals("[\"category\",\"food\",\"mood\",\"anger\"]", schema.path("required").toString());
            assertFalse(format.path("json_schema").path("strict").asBoolean(false), format.toString());
        }

        @Test
        @DisplayName("OpenAI and Azure get the schema strict: no key beyond the required ones")
        void strictSchema() throws Exception {
            configure("type", "azure");
            kit.chatAnswer = "{\"category\":\"worthy\"}";

            select(worthyOrNot());

            JsonNode jsonSchema = body().path("response_format").path("json_schema");
            assertTrue(jsonSchema.path("strict").asBoolean(false), jsonSchema.toString());
            assertFalse(jsonSchema.path("schema").path("additionalProperties").asBoolean(true), jsonSchema.toString());
            assertEquals("worthy", kit.symbols.get("$verdict"));
        }

        @Test
        @DisplayName("Cold and short: temperature 0, seed 0, max_tokens 256 on a local endpoint")
        void decodingLocal() throws Exception {
            configure("temperature", "0.9");
            kit.chatAnswer = "{\"category\":\"worthy\"}";

            select(worthyOrNot());

            JsonNode body = body();
            assertEquals(0.0, body.path("temperature").asDouble(-1), body.toString());
            assertEquals(0, body.path("seed").asInt(-1), body.toString());
            assertEquals(256, body.path("max_tokens").asInt(), body.toString());
            assertTrue(body.path("max_completion_tokens").isMissingNode(), body.toString());
        }

        @Test
        @DisplayName("On other endpoints the limit is max_completion_tokens, which reasoning models accept")
        void decodingOthers() throws Exception {
            configure("type", "generic");
            kit.chatAnswer = "{\"category\":\"worthy\"}";

            select(worthyOrNot());

            JsonNode body = body();
            assertEquals(256, body.path("max_completion_tokens").asInt(), body.toString());
            assertTrue(body.path("max_tokens").isMissingNode(), body.toString());
        }

        @Test
        @DisplayName("The default option adds a line telling the model what to pick when none fits")
        void defaultOption() throws Exception {
            configure();
            kit.chatAnswer = "{\"category\":\"unsure\"}";

            select(with(worthyOrNot(), option("unsure", "you can't tell", "default", "yes")));

            String system = body().path("messages").get(0).path("content").asText();
            assertTrue(system.contains("If none fits, choose: unsure."), system);
            assertEquals("unsure", kit.symbols.get("$verdict"));
        }

        @Test
        @DisplayName("default follows Magid's yes/no rule: \"1\" makes the option the default")
        void defaultOptionByOne() throws Exception {
            configure();
            kit.chatAnswer = "{\"category\":\"unsure\"}";

            select(with(worthyOrNot(), option("unsure", "you can't tell", "default", "1")));

            String system = body().path("messages").get(0).path("content").asText();
            assertTrue(system.contains("If none fits, choose: unsure."), system);
        }

        @Test
        @DisplayName("The rule may be an <oai-rule> child instead of the attribute")
        void ruleChild() throws Exception {
            configure();
            kit.chatAnswer = "{\"category\":\"worthy\"}";
            Map<String, String> noRule = attrs("input", "Hello", "receiver", "$verdict");

            kit.run(new SelectTag(), TagTestKit.element("oai-select", noRule,
                    with(worthyOrNot(), TagTestKit.element("oai-rule", "Judge kindness.", Map.of()))
                            .toArray(TagElement[]::new)));

            String system = body().path("messages").get(0).path("content").asText();
            assertTrue(system.contains("Judge kindness."), system);
        }
    }

    @Nested
    @DisplayName("The answer")
    class Answers {

        @Test
        @DisplayName("A valid answer writes the category, the flag and the assessments to their receivers")
        void valid() {
            configure();
            kit.chatAnswer = "{\"category\":\"unworthy\",\"food\":true,\"mood\":\"angry\",\"anger\":7,\"share\":0.25}";

            select(with(worthyOrNot(),
                    TagTestKit.element("oai-flag", attrs("name", "food", "when", "about food", "receiver", "$food")),
                    TagTestKit.element("oai-assess", attrs("name", "mood", "ask", "mood?", "one-of", "calm, angry",
                            "receiver", "$mood")),
                    TagTestKit.element("oai-assess", attrs("name", "anger", "ask", "how angry?", "min", "0", "max", "10",
                            "receiver", "$anger")),
                    TagTestKit.element("oai-assess", attrs("name", "share", "ask", "how much?", "type", "float",
                            "min", "0", "max", "1", "receiver", "$share"))));

            assertEquals("unworthy", kit.symbols.get("$verdict"));
            assertEquals(true, kit.symbols.get("$food"));
            assertEquals("angry", kit.symbols.get("$mood"));
            assertEquals(7L, kit.symbols.get("$anger"));
            assertEquals(0.25, kit.symbols.get("$share"));
        }

        @Test
        @DisplayName("A category that is no option's value writes nothing")
        void unknownCategory() {
            configure();
            kit.chatAnswer = "{\"category\":\"maybe\"}";

            select(worthyOrNot());

            assertFalse(kit.symbols.containsKey("$verdict"), kit.symbols.toString());
        }

        @Test
        @DisplayName("One value out of range writes nothing at all, not even the category")
        void allOrNothing() {
            configure();
            kit.chatAnswer = "{\"category\":\"worthy\",\"food\":false,\"anger\":11}";

            select(with(worthyOrNot(),
                    TagTestKit.element("oai-flag", attrs("name", "food", "when", "about food", "receiver", "$food")),
                    TagTestKit.element("oai-assess", attrs("name", "anger", "ask", "how angry?", "min", "0", "max", "10",
                            "receiver", "$anger"))));

            assertTrue(kit.symbols.isEmpty(), kit.symbols.toString());
        }

        @Test
        @DisplayName("An answer that isn't JSON, or has a key too many, writes nothing")
        void notJson() {
            configure();
            kit.chatAnswer = "worthy";
            select(worthyOrNot());
            assertFalse(kit.symbols.containsKey("$verdict"), kit.symbols.toString());

            kit.chatAnswer = "{\"category\":\"worthy\",\"extra\":1}";
            select(worthyOrNot());
            assertFalse(kit.symbols.containsKey("$verdict"), kit.symbols.toString());
        }

        @Test
        @DisplayName("time-receiver gets the call's time in whole milliseconds")
        void time() {
            configure();
            kit.chatAnswer = "{\"category\":\"worthy\"}";
            kit.delayMs = 50;

            select(Map.of("time-receiver", "$ms"), worthyOrNot());

            Object ms = kit.symbols.get("$ms");
            assertInstanceOf(Integer.class, ms);
            assertTrue((Integer) ms >= 50, String.valueOf(ms));
        }

        @Test
        @DisplayName("debug-info on a dev server puts the time and the raw answer into debug-receiver")
        void debug() {
            configure();
            kit.devMode = true;
            kit.chatAnswer = "{\"category\":\"worthy\"}";

            select(Map.of("debug-info", "yes", "debug-receiver", "$dbg"), worthyOrNot());

            assertTrue(String.valueOf(kit.symbols.get("$dbg")).endsWith("ms: {\"category\":\"worthy\"}"),
                    String.valueOf(kit.symbols.get("$dbg")));
        }

        @Test
        @DisplayName("debug-info outside a dev server is ignored")
        void debugOutsideDevMode() {
            configure();
            kit.chatAnswer = "{\"category\":\"worthy\"}";

            select(Map.of("debug-info", "yes", "debug-receiver", "$dbg"), worthyOrNot());

            assertFalse(kit.symbols.containsKey("$dbg"), kit.symbols.toString());
        }
    }

    @Nested
    @DisplayName("When the model can't answer")
    class Failing {

        @Test
        @DisplayName("A failing request writes nothing; the time is still written")
        void serverError() {
            configure();
            kit.chatStatus = 500;

            select(Map.of("time-receiver", "$ms"), worthyOrNot());

            assertFalse(kit.symbols.containsKey("$verdict"), kit.symbols.toString());
            assertTrue(kit.symbols.containsKey("$ms"), kit.symbols.toString());
        }

        @Test
        @DisplayName("After the endpoint is taken for dead, the tag stops the story without a request")
        void deadEndpoint() {
            kit.settings.put("per-url-attempts", "1");
            configure();
            kit.chatStatus = 500;
            select(worthyOrNot());
            int sent = kit.requests.size();

            TagException e = assertThrows(TagException.class, () -> select(worthyOrNot()));
            assertTrue(e.getMessage().contains("taken for dead"), e.getMessage());
            assertEquals(sent, kit.requests.size());
        }

        @Test
        @DisplayName("A refused key (401) doesn't count against the endpoint")
        void authenticationIsNotDown() {
            kit.settings.put("per-url-attempts", "1");
            configure();
            kit.chatStatus = 401;
            select(worthyOrNot());

            kit.chatStatus = 200;
            kit.chatAnswer = "{\"category\":\"worthy\"}";
            select(worthyOrNot());
            assertEquals("worthy", kit.symbols.get("$verdict"));
        }

        @Test
        @DisplayName("A missing model (404) makes it NOT_FOUND, and the next decision stops the story")
        void modelNotFound() {
            configure();
            kit.chatStatus = 404;
            select(worthyOrNot());

            assertEquals("NOT_FOUND", Utilities.getModelAttribute(kit.context, "", Constants.STATUS_ATTR));
            TagException e = assertThrows(TagException.class, () -> select(worthyOrNot()));
            assertTrue(e.getMessage().contains("NOT_FOUND"), e.getMessage());
        }

        @Test
        @DisplayName("A model whose provider can't work (ERROR) stops the story")
        void unusableModel() {
            configure("url", "not-a-url");

            TagException e = assertThrows(TagException.class, () -> select(worthyOrNot()));
            assertTrue(e.getMessage().contains("ERROR"), e.getMessage());
            assertTrue(kit.requests.isEmpty());
        }

        @Test
        @DisplayName("Without a configured model the tag stops the story")
        void noModel() {
            assertThrows(TagException.class, () -> select(worthyOrNot()));
        }
    }

    @Nested
    @DisplayName("The author's mistakes")
    class AuthorErrors {

        @BeforeEach
        void model() {
            configure();
            kit.chatAnswer = "{\"category\":\"worthy\"}";
        }

        @Test
        @DisplayName("No receiver")
        void noReceiver() {
            Map<String, String> attributes = attrs("input", "x", "rule", "r");
            assertThrows(MissingTagAttributeException.class, () -> kit.run(new SelectTag(),
                    TagTestKit.element("oai-select", attributes, worthyOrNot().toArray(TagElement[]::new))));
        }

        @Test
        @DisplayName("No option")
        void noOption() {
            assertThrows(TagException.class, () -> select(List.of()));
        }

        @Test
        @DisplayName("Two options with the same value, or two defaults")
        void duplicateOptions() {
            assertThrows(BadTagAttributeException.class,
                    () -> select(with(worthyOrNot(), option("worthy", "again"))));
            assertThrows(BadTagAttributeException.class, () -> select(List.of(
                    option("a", "x", "default", "yes"), option("b", "y", "default", "yes"))));
        }

        @Test
        @DisplayName("No rule, or both the attribute and the child")
        void rules() {
            assertThrows(TagException.class, () -> select(Map.of("rule", ""), worthyOrNot()));
            assertThrows(TagException.class, () -> select(
                    with(worthyOrNot(), TagTestKit.element("oai-rule", "Another rule.", Map.of()))));
        }

        @Test
        @DisplayName("A flag named category, or two children with one name")
        void names() {
            assertThrows(BadTagAttributeException.class, () -> select(with(worthyOrNot(),
                    TagTestKit.element("oai-flag", attrs("name", "category", "when", "w", "receiver", "$c")))));
            assertThrows(BadTagAttributeException.class, () -> select(with(worthyOrNot(),
                    TagTestKit.element("oai-flag", attrs("name", "n", "when", "w", "receiver", "$a")),
                    TagTestKit.element("oai-assess", attrs("name", "n", "ask", "a", "min", "0", "max", "1",
                            "receiver", "$b")))));
        }

        @Test
        @DisplayName("An assessment with a bad range or type")
        void badAssessment() {
            assertThrows(BadTagAttributeException.class, () -> select(with(worthyOrNot(),
                    TagTestKit.element("oai-assess", attrs("name", "a", "ask", "a", "min", "5", "max", "1",
                            "receiver", "$a")))));
            assertThrows(BadTagAttributeException.class, () -> select(with(worthyOrNot(),
                    TagTestKit.element("oai-assess", attrs("name", "a", "ask", "a", "min", "0", "max", "1",
                            "type", "big", "receiver", "$a")))));
            assertThrows(BadTagAttributeException.class, () -> select(with(worthyOrNot(),
                    TagTestKit.element("oai-assess", attrs("name", "a", "ask", "a", "one-of", "only",
                            "receiver", "$a")))));
        }

        @Test
        @DisplayName("A child the tag doesn't take")
        void unknownChild() {
            TagException e = assertThrows(TagException.class,
                    () -> select(with(worthyOrNot(), TagTestKit.element("oai-optoin", Map.of()))));
            assertTrue(e.getMessage().contains("oai-option"), e.getMessage());
        }
    }
}
