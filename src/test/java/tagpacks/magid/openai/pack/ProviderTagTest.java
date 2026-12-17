package tagpacks.magid.openai.pack;

import com.zarterstein.magid.api.tags.BadTagAttributeException;
import com.zarterstein.magid.api.tags.MissingTagAttributeException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code <oai-provider>}: what it reads from its attributes and where it keeps the provider. How a provider's requests
 * are addressed is tested through the models built on it ({@link ConfigTagTest}).
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (human-supervised agentic implementation)
 */
class ProviderTagTest {

    private final TagTestKit kit = new TagTestKit();

    @AfterEach
    void stopEndpoint() {
        kit.stop();
    }

    /** Runs {@code <oai-provider>} with these attributes and returns the provider it kept. */
    private Provider provide(Map<String, String> attributes) {
        kit.run(new ProviderTag(), TagTestKit.element("oai-provider", attributes));
        return (Provider) kit.story.get(Constants.PROVIDER_PREFIX + attributes.get("id"));
    }

    @Test
    @DisplayName("Without type and url: OpenAI at https://api.openai.com/v1, kept under its id")
    void openAiByDefault() {
        Provider provider = provide(Map.of("id", "p"));

        assertNotNull(provider, "precondition: the provider is kept as magid-openai-pack/provider/p");
        assertEquals(ProviderType.OPENAI, provider.type());
        assertEquals("https://api.openai.com/v1", provider.url());
        assertTrue(provider.usable());
        assertNull(provider.key());
    }

    @Test
    @DisplayName("Each type is read by its name")
    void eachTypeByName() {
        for (ProviderType type : ProviderType.values()) {
            Provider provider = provide(Map.of("id", "p", "type", type.xmlName(), "url", "https://example.com/v1"));
            assertEquals(type, provider.type(), type.xmlName());
        }
    }

    @Test
    @DisplayName("An unknown type stops the story and lists the types")
    void unknownType() {
        BadTagAttributeException e = assertThrows(BadTagAttributeException.class,
                () -> provide(Map.of("id", "p", "type", "bedrock", "url", "https://example.com")));

        assertTrue(e.getMessage().contains("microsoft-foundry"), e.getMessage());
    }

    @Test
    @DisplayName("Without id the tag stops the story")
    void missingId() {
        assertThrows(MissingTagAttributeException.class, () -> provide(Map.of("url", "https://example.com")));
    }

    @Test
    @DisplayName("A trailing slash of the url is dropped")
    void trailingSlash() {
        assertEquals("https://example.com/v1",
                provide(Map.of("id", "p", "type", "generic", "url", "https://example.com/v1/")).url());
    }

    @Test
    @DisplayName("Every type but openai needs a url: without one, the provider is kept with its problem")
    void urlRequiredBeyondOpenAi() {
        Provider provider = provide(Map.of("id", "p", "type", "azure"));

        assertFalse(provider.usable());
        assertTrue(provider.problem().contains("url"), provider.problem());
    }

    @Test
    @DisplayName("A url that isn't an http(s) address is a problem")
    void urlNotHttp() {
        Provider provider = provide(Map.of("id", "p", "type", "generic", "url", "ftp://example.com"));

        assertFalse(provider.usable());
    }

    @Test
    @DisplayName("api-version is kept for Azure and ignored for other types")
    void apiVersionAzureOnly() {
        assertEquals("2024-10-21", provide(Map.of("id", "p", "type", "azure", "url", "https://r.openai.azure.com",
                "api-version", "2024-10-21")).apiVersion());
        assertEquals("", provide(Map.of("id", "p", "type", "generic", "url", "https://example.com",
                "api-version", "2024-10-21")).apiVersion());
    }

    @Test
    @DisplayName("timeout and max-retries are read; without them the pack's settings count, else 30 s and 2")
    void timeoutAndRetries() {
        Provider own = provide(Map.of("id", "p", "timeout", "10s", "max-retries", "0"));
        assertEquals(Duration.ofSeconds(10), own.timeout());
        assertEquals(0, own.maxRetries());

        Provider defaults = provide(Map.of("id", "p"));
        assertEquals(Duration.ofSeconds(30), defaults.timeout());
        assertEquals(2, defaults.maxRetries());

        kit.settings.put(Constants.CFGK_QUERY_TIMEOUT, "45000");
        kit.settings.put(Constants.CFGK_QUERY_MAX_RETRIES, "5");
        Provider fromSettings = provide(Map.of("id", "p"));
        assertEquals(Duration.ofSeconds(45), fromSettings.timeout());
        assertEquals(5, fromSettings.maxRetries());
    }

    @Test
    @DisplayName("A timeout or max-retries that can't be read falls back to the default")
    void unreadableTimeoutAndRetries() {
        Provider provider = provide(Map.of("id", "p", "timeout", "soon", "max-retries", "-1"));

        assertEquals(Duration.ofSeconds(30), provider.timeout());
        assertEquals(2, provider.maxRetries());
    }

    @Test
    @DisplayName("The key is resolved from the pack's settings, and the provider's text doesn't show it")
    void keyResolvedAndHidden() {
        kit.settings.put("main", "secret-123");
        Provider provider = provide(Map.of("id", "p", "api-key", "main"));

        assertEquals("secret-123", provider.key().secret());
        assertEquals("api.openai.com", provider.key().host());
        assertFalse(provider.toString().contains("secret-123"), provider.toString());
    }

    @Test
    @DisplayName("A second provider with the same id replaces the first")
    void sameIdReplaces() {
        provide(Map.of("id", "p", "type", "generic", "url", "https://one.example"));
        Map<String, String> second = new HashMap<>(Map.of("id", "p", "type", "generic", "url", "https://two.example"));

        assertEquals("https://two.example", provide(second).url());
    }
}
