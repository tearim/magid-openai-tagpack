package tagpacks.magid.openai.pack;

import com.zarterstein.magid.api.tags.MissingTagAttributeException;
import com.zarterstein.magid.api.tags.TagProcessorResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code <oai-persona>}: the rule goes to the reference {@code ^ai-persona/<id>}, and nothing is printed.
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (human-supervised agentic implementation)
 */
class PersonaTagTest {

    private final TagTestKit kit = new TagTestKit();

    @AfterEach
    void stopEndpoint() {
        kit.stop();
    }

    @Test
    @DisplayName("The rule is kept as ^ai-persona/<id>")
    void ruleIsKeptUnderTheId() {
        kit.run(new PersonaTag(), TagTestKit.element("oai-persona",
                Map.of("id", "butler", "rule", "You are a butler.")));

        assertEquals("You are a butler.", kit.symbols.get("^ai-persona/butler"));
    }

    @Test
    @DisplayName("A second persona with the same id replaces the rule")
    void sameIdReplacesTheRule() {
        kit.run(new PersonaTag(), TagTestKit.element("oai-persona", Map.of("id", "butler", "rule", "Old rule.")));
        kit.run(new PersonaTag(), TagTestKit.element("oai-persona", Map.of("id", "butler", "rule", "New rule.")));

        assertEquals("New rule.", kit.symbols.get("^ai-persona/butler"));
    }

    @Test
    @DisplayName("The tag prints nothing and narrates nothing")
    void printsNothing() {
        Map<String, String> result = kit.run(new PersonaTag(), TagTestKit.element("oai-persona",
                Map.of("id", "butler", "rule", "You are a butler.")));

        assertEquals(TagProcessorResult.emptyMapWithTextField(), result);
        assertTrue(kit.narrated.isEmpty(), kit.narrated.toString());
    }

    @Test
    @DisplayName("Without id the tag stops the story and names the attribute")
    void missingId() {
        MissingTagAttributeException e = assertThrows(MissingTagAttributeException.class,
                () -> kit.run(new PersonaTag(), TagTestKit.element("oai-persona", Map.of("rule", "You are a butler."))));

        assertTrue(e.getMessage().contains("id"), e.getMessage());
        assertTrue(kit.symbols.isEmpty(), kit.symbols.toString());
    }

    @Test
    @DisplayName("Without rule the tag stops the story and names the attribute")
    void missingRule() {
        MissingTagAttributeException e = assertThrows(MissingTagAttributeException.class,
                () -> kit.run(new PersonaTag(), TagTestKit.element("oai-persona", Map.of("id", "butler"))));

        assertTrue(e.getMessage().contains("rule"), e.getMessage());
        assertTrue(kit.symbols.isEmpty(), kit.symbols.toString());
    }
}
