package tagpacks.magid.openai.pack;

import com.zarterstein.magid.api.tags.TagException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tagpacks.magid.openai.pack.utilities.ApiKey;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The API key rules, through {@code <oai-provider>}: a named key from the pack's settings, bound to one host, sent
 * over https only (except to this machine), never in a message.
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (human-supervised agentic implementation)
 */
class ApiKeyTest {

    private static final String RISK = "i-know-that-i-might-leak-api-key-publicly-and-i-am-willing-to-take-the-risk";

    private final TagTestKit kit = new TagTestKit();

    @AfterEach
    void stopEndpoint() {
        kit.stop();
    }

    private Provider provide(String... pairs) {
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("id", "p");
        for (int i = 0; i < pairs.length; i += 2) attributes.put(pairs[i], pairs[i + 1]);
        kit.run(new ProviderTag(), TagTestKit.element("oai-provider", attributes));
        return (Provider) kit.story.get(Constants.PROVIDER_PREFIX + "p");
    }

    @Test
    @DisplayName("A key without a host is for api.openai.com, and goes there")
    void keyWithoutHostForOpenAi() {
        kit.settings.put("main", "sk-123");

        assertEquals("Bearer sk-123", provide("api-key", "main").headers().get("Authorization"));
    }

    @Test
    @DisplayName("A key without a host doesn't go to another host")
    void keyWithoutHostElsewhere() {
        kit.settings.put("main", "sk-123");

        TagException e = assertThrows(TagException.class,
                () -> provide("type", "generic", "url", "https://api.groq.com/openai/v1", "api-key", "main"));
        assertTrue(e.getMessage().contains("API KEY NOT SENT"), e.getMessage());
        assertFalse(e.getMessage().contains("sk-123"), e.getMessage());
    }

    @Test
    @DisplayName("A key for one host goes to that host only: a look-alike host is another host")
    void keyForItsHostOnly() {
        kit.settings.put("groq", "api.groq.com;gsk-1");

        assertNotNull(provide("type", "generic", "url", "https://api.groq.com/openai/v1", "api-key", "groq").key());
        assertThrows(TagException.class,
                () -> provide("type", "generic", "url", "https://api.groq.com.evil.net/v1", "api-key", "groq"));
        assertThrows(TagException.class,
                () -> provide("type", "generic", "url", "https://api.groq.com@evil.net/v1", "api-key", "groq"));
    }

    @Test
    @DisplayName("Over http a key goes only to this machine")
    void httpOnlyToThisMachine() {
        kit.settings.put("lan", "192.168.1.5;k");
        kit.settings.put("me", "localhost;k");

        TagException e = assertThrows(TagException.class,
                () -> provide("type", "local", "url", "http://192.168.1.5:1234/v1", "api-key", "lan"));
        assertTrue(e.getMessage().contains("https"), e.getMessage());
        assertNotNull(provide("type", "local", "url", "http://localhost:1234/v1", "api-key", "me").key());
    }

    @Test
    @DisplayName("A name the settings don't have looks like a pasted key: the story stops, the message doesn't repeat it")
    void unknownNameLooksLikeLeak() {
        TagException e = assertThrows(TagException.class, () -> provide("api-key", "sk-proj-pasted"));

        assertTrue(e.getMessage().contains("POSSIBLE API KEY LEAKAGE"), e.getMessage());
        assertFalse(e.getMessage().contains("sk-proj-pasted"), e.getMessage());
    }

    @Test
    @DisplayName("On a dev server the risk attribute lets a key stand in the story")
    void rawKeyOnDevServer() {
        kit.devMode = true;

        assertEquals("sk-raw", provide("api-key", "sk-raw", RISK, "tRuEeE!").key().secret());
    }

    @Test
    @DisplayName("The risk attribute is refused off a dev server, and with another value")
    void rawKeyRefused() {
        assertThrows(TagException.class, () -> provide("api-key", "sk-raw", RISK, "tRuEeE!"));
        kit.devMode = true;
        assertThrows(TagException.class, () -> provide("api-key", "sk-raw", RISK, "yes"));
    }

    @Test
    @DisplayName("A value with an empty key or a host that is more than a host is misconfigured")
    void misconfigured() {
        kit.settings.put("empty", "api.openai.com;");
        kit.settings.put("url", "https://api.openai.com;sk-1");

        assertTrue(assertThrows(TagException.class, () -> provide("api-key", "empty")).getMessage()
                .contains("MISCONFIGURED"));
        TagException e = assertThrows(TagException.class, () -> provide("api-key", "url"));
        assertTrue(e.getMessage().contains("MISCONFIGURED"), e.getMessage());
        assertFalse(e.getMessage().contains("sk-1"), e.getMessage());
    }

    @Test
    @DisplayName("A provider whose url is unusable resolves no key: nothing could be sent")
    void noKeyForUnusableUrl() {
        Provider provider = provide("type", "generic", "api-key", "never-looked-up");

        assertFalse(provider.usable());
        assertNull(provider.key());
    }

    @Test
    @DisplayName("hostOf reads the host as Java's HTTP client does, in lower case")
    void hostOf() {
        assertEquals("evil.net", ApiKey.hostOf("https://api.openai.com@evil.net/v1"));
        assertEquals("api.openai.com", ApiKey.hostOf("HTTPS://API.OpenAI.com:443/v1"));
        assertNull(ApiKey.hostOf("ftp://api.openai.com"));
        assertNull(ApiKey.hostOf("not a url"));
    }

    @Test
    @DisplayName("A key record's text names the host, never the key")
    void recordHidesKey() {
        assertFalse(new ApiKey.ApiKeyRecord("h", "sk-secret").toString().contains("sk-secret"));
    }
}
