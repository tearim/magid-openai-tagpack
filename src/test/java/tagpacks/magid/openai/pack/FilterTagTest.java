package tagpacks.magid.openai.pack;

import com.fasterxml.jackson.databind.JsonNode;
import com.zarterstein.magid.api.tags.BadTagAttributeException;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code <oai-filter>} against the fake endpoint: the questions it asks, the choices it shows and hides, its counts,
 * and what it does when the answer can't be used.
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (human-supervised agentic implementation)
 */
class FilterTagTest {

    private final TagTestKit kit = new TagTestKit();

    @BeforeEach
    void storyAndModel() {
        ServerWideConfig.forgetEndpoints();
        // the current scene (hall): login hidden, wire shown; another scene (cellar): vault shown
        kit.scenes.put("hall", new HashMap<>(Map.of("login", true, "wire", false)));
        kit.scenes.put("cellar", new HashMap<>(Map.of("vault", false)));
        kit.run(new ConfigTag(), TagTestKit.element("oai-config",
                attrs("type", "local", "url", kit.url() + "/v1", "model", "m", "max-retries", "0")));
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

    private static TagElement forChoice(String... pairs) {
        return TagTestKit.element("oai-for-choice", attrs(pairs));
    }

    /** The bank's three choices: login (show), wire (show or hide), vault@cellar (hide, with the counts). */
    private static List<TagElement> bank() {
        return List.of(
                forChoice("target", "login", "show-when", "they need help signing in"),
                forChoice("target", "wire", "show-when", "they want to send money", "hide-when", "a sanctioned payee"),
                forChoice("target", "vault@cellar", "hide-when", "they are in a hurry", "receiver", "$doors"));
    }

    private void filter(List<TagElement> children) {
        kit.run(new FilterTag(), TagTestKit.element("oai-filter",
                attrs("input", "I can't sign in, quick!", "rule", "Triage the message."),
                children.toArray(TagElement[]::new)));
    }

    @Test
    @DisplayName("One question per pair of texts, keyed c1…, never a choice's key; neither always offered, last")
    void questions() throws Exception {
        kit.chatAnswer = "{\"c1\":\"neither\",\"c2\":\"neither\",\"c3\":\"neither\"}";

        filter(bank());

        JsonNode body = kit.lastRequest().json();
        String system = body.path("messages").get(0).path("content").asText();
        assertTrue(system.contains("``c2``:\n  'show' WHEN: they want to send money\n  'hide' WHEN: a sanctioned payee\n"
                + "  'neither' WHEN: " + FilterTag.NEITHER_WHEN), system);
        assertFalse(system.contains("vault") || system.contains("cellar") || system.contains("login"), system);
        JsonNode properties = body.path("response_format").path("json_schema").path("schema").path("properties");
        assertEquals("[\"show\",\"neither\"]", properties.path("c1").path("enum").toString());
        assertEquals("[\"hide\",\"neither\"]", properties.path("c3").path("enum").toString());
    }

    @Test
    @DisplayName("Two choices with the same texts share one question")
    void sharedQuestion() throws Exception {
        kit.chatAnswer = "{\"c1\":\"show\"}";

        filter(List.of(forChoice("target", "login", "show-when", "help"),
                forChoice("target", "wire", "show-when", "help")));

        JsonNode schema = kit.lastRequest().json().path("response_format").path("json_schema").path("schema");
        assertEquals("[\"c1\"]", schema.path("required").toString());
        assertFalse(kit.scenes.get("hall").get("login"));
        assertFalse(kit.scenes.get("hall").get("wire"));
    }

    @Test
    @DisplayName("show shows, hide hides, neither leaves the choice as it was; the counts go to the receiver")
    void showHideNeither() {
        kit.chatAnswer = "{\"c1\":\"show\",\"c2\":\"neither\",\"c3\":\"hide\"}";

        filter(bank());

        assertFalse(kit.scenes.get("hall").get("login"));
        assertFalse(kit.scenes.get("hall").get("wire"));
        assertTrue(kit.scenes.get("cellar").get("vault"));
        assertEquals("1,0,1;;0,1,0", kit.symbols.get("$doors"));
    }

    @Test
    @DisplayName("An answer that isn't one of a question's values changes nothing, not even the flags")
    void invalidAnswer() {
        kit.chatAnswer = "{\"c1\":\"hide\",\"c2\":\"show\",\"c3\":\"hide\",\"urgent\":true}";

        filter(List.of(bank().get(0), bank().get(1), bank().get(2),
                TagTestKit.element("oai-flag", attrs("name", "urgent", "when", "in a hurry", "receiver", "$urgent"))));

        assertTrue(kit.scenes.get("hall").get("login"));
        assertFalse(kit.scenes.get("cellar").get("vault"));
        assertTrue(kit.symbols.isEmpty(), kit.symbols.toString());
    }

    @Test
    @DisplayName("A failing request changes nothing")
    void failing() {
        kit.chatStatus = 500;

        filter(bank());

        assertTrue(kit.scenes.get("hall").get("login"));
        assertFalse(kit.scenes.get("cellar").get("vault"));
        assertFalse(kit.symbols.containsKey("$doors"));
    }

    @Test
    @DisplayName("A target that names no choice, or a for-choice with neither text, stops the story")
    void badTargets() {
        assertThrows(BadTagAttributeException.class,
                () -> filter(List.of(forChoice("target", "nowhere", "show-when", "x"))));
        assertThrows(BadTagAttributeException.class,
                () -> filter(List.of(forChoice("target", "vault@attic", "show-when", "x"))));
        assertThrows(BadTagAttributeException.class, () -> filter(List.of(forChoice("target", "login"))));
        assertTrue(kit.requests.isEmpty());
    }

    @Test
    @DisplayName("No for-choice, or a flag named like a question's key, stops the story")
    void structure() {
        assertThrows(TagException.class, () -> filter(List.of()));
        assertThrows(TagException.class, () -> filter(List.of(forChoice("target", "login", "show-when", "x"),
                TagTestKit.element("oai-flag", attrs("name", "c1", "when", "w", "receiver", "$f")))));
    }
}
