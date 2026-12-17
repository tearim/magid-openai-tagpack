package tagpacks.magid.openai.pack;

import com.fasterxml.jackson.databind.JsonNode;
import com.zarterstein.magid.api.tags.BadTagAttributeException;
import com.zarterstein.magid.api.tags.MissingTagAttributeException;
import com.zarterstein.magid.api.tags.TagException;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import tagpacks.magid.openai.pack.utilities.Utilities;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code <oai-config>}: the status it sets, where it keeps the models, and the requests those models send to the fake
 * endpoint: their path, query, headers and model name, for each type of endpoint.
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (human-supervised agentic implementation)
 */
class ConfigTagTest {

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

    /** Runs {@code <oai-config>} with these attributes and returns the model's status. */
    private String configure(Map<String, String> attributes) {
        kit.run(new ConfigTag(), TagTestKit.element("oai-config", attributes));
        return Utilities.getModelAttribute(kit.context, attributes.getOrDefault("id", ""), Constants.STATUS_ATTR);
    }

    /** Runs {@code <oai-provider>} with these attributes. */
    private void provide(Map<String, String> attributes) {
        kit.run(new ProviderTag(), TagTestKit.element("oai-provider", attributes));
    }

    /** Attributes in their order, from pairs. */
    private static Map<String, String> attrs(String... pairs) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) map.put(pairs[i], pairs[i + 1]);
        return map;
    }

    /** Asks the configured model once and returns the request it sent. */
    private TagTestKit.Request ask(String modelId) {
        ChatModel model = Utilities.getModel(kit.context, modelId);
        assertNotNull(model, "precondition: the model is built");
        assertEquals("Hello.", model.chat("Hi"));
        return kit.lastRequest();
    }

    @Nested
    @DisplayName("Requests, per type of endpoint")
    class Requests {

        @Test
        @DisplayName("generic: <url>/chat/completions, the model by name, the key as a bearer token")
        void generic() throws Exception {
            kit.settings.put("k", "127.0.0.1;secret-123");
            assertEquals("OK_STREAMING", configure(attrs("type", "generic", "url", kit.url() + "/v1",
                    "api-key", "k", "model", "llama-3.1-8b", "max-retries", "0")));

            TagTestKit.Request request = ask("");
            assertEquals("POST", request.method());
            assertEquals("/v1/chat/completions", request.path());
            assertNull(request.query());
            assertEquals("Bearer secret-123", request.headers().get("authorization"));
            assertNull(request.headers().get("api-key"));
            assertEquals("llama-3.1-8b", request.json().path("model").asText());
        }

        @Test
        @DisplayName("local without a key: no authorization header at all")
        void localWithoutKey() {
            configure(attrs("type", "local", "url", kit.url() + "/v1", "model", "qwen", "max-retries", "0"));

            TagTestKit.Request request = ask("");
            assertEquals("/v1/chat/completions", request.path());
            assertNull(request.headers().get("authorization"));
            assertNull(request.headers().get("api-key"));
        }

        @Test
        @DisplayName("azure without api-version: the v1 API, <url>/openai/v1, the key in api-key, the deployment as model")
        void azureV1() throws Exception {
            kit.settings.put("az", "127.0.0.1;az-secret");
            configure(attrs("type", "azure", "url", kit.url(), "api-key", "az", "model", "gpt-4o",
                    "deployment", "my-gpt4o", "max-retries", "0"));

            TagTestKit.Request request = ask("");
            assertEquals("/openai/v1/chat/completions", request.path());
            assertNull(request.query());
            assertEquals("az-secret", request.headers().get("api-key"));
            assertNull(request.headers().get("authorization"));
            assertEquals("my-gpt4o", request.json().path("model").asText());
        }

        @Test
        @DisplayName("azure with a url that has a path: the url as written")
        void azureUrlWithPath() {
            configure(attrs("type", "azure", "url", kit.url() + "/custom/v1", "model", "gpt-4o", "max-retries", "0"));

            assertEquals("/custom/v1/chat/completions", ask("").path());
        }

        @Test
        @DisplayName("azure with api-version: <url>/openai/deployments/<deployment>, ?api-version=…")
        void azureDated() {
            configure(attrs("type", "azure", "url", kit.url(), "model", "gpt-4o", "deployment", "dep1",
                    "api-version", "2024-10-21", "max-retries", "0"));

            TagTestKit.Request request = ask("");
            assertEquals("/openai/deployments/dep1/chat/completions", request.path());
            assertEquals("api-version=2024-10-21", request.query());
        }

        @Test
        @DisplayName("azure without deployment: the model's name is the deployment")
        void azureModelAsDeployment() throws Exception {
            configure(attrs("type", "azure", "url", kit.url(), "model", "gpt-4o", "max-retries", "0"));

            assertEquals("gpt-4o", ask("").json().path("model").asText());
        }

        @Test
        @DisplayName("microsoft-foundry: addressed and keyed like azure")
        void foundry() {
            kit.settings.put("f", "127.0.0.1;f-secret");
            configure(attrs("type", "microsoft-foundry", "url", kit.url(), "api-key", "f", "model", "gpt-4o",
                    "max-retries", "0"));

            TagTestKit.Request request = ask("");
            assertEquals("/openai/v1/chat/completions", request.path());
            assertEquals("f-secret", request.headers().get("api-key"));
        }

        @Test
        @DisplayName("The streaming twin sends to the same place, with the same key, and asks for a stream")
        void streamingTwin() throws Exception {
            kit.settings.put("k", "127.0.0.1;secret-123");
            kit.tokens = java.util.List.of("Hel", "lo.");
            configure(attrs("type", "generic", "url", kit.url() + "/v1", "api-key", "k", "model", "m"));
            StreamingChatModel streaming = Utilities.getStreamingModel(kit.context, "");
            assertNotNull(streaming, "precondition: the streaming twin is built");

            CompletableFuture<String> done = new CompletableFuture<>();
            streaming.chat("Hi", new StreamingChatResponseHandler() {
                @Override public void onPartialResponse(String partialResponse) { }
                @Override public void onCompleteResponse(ChatResponse response) { done.complete(response.aiMessage().text()); }
                @Override public void onError(Throwable error) { done.completeExceptionally(error); }
            });

            assertEquals("Hello.", done.get(5, TimeUnit.SECONDS));
            TagTestKit.Request request = kit.lastRequest();
            assertEquals("/v1/chat/completions", request.path());
            assertEquals("Bearer secret-123", request.headers().get("authorization"));
            assertTrue(request.json().path("stream").asBoolean(), request.body());
        }

        @Test
        @DisplayName("temperature goes with every request; one that isn't a number is left out")
        void temperature() throws Exception {
            configure(attrs("type", "local", "url", kit.url(), "model", "m", "temperature", "0.4", "max-retries", "0"));
            assertEquals(0.4, ask("").json().path("temperature").asDouble());

            configure(attrs("type", "local", "url", kit.url(), "model", "m", "temperature", "warm", "max-retries", "0"));
            JsonNode body = ask("").json();
            assertTrue(body.path("temperature").isMissingNode(), body.toString());
        }

        @Test
        @DisplayName("reasoning-effort goes with every request as reasoning_effort; without it, none is sent")
        void reasoningEffort() throws Exception {
            configure(attrs("type", "local", "url", kit.url(), "model", "m", "reasoning-effort", "none", "max-retries", "0"));
            assertEquals("none", ask("").json().path("reasoning_effort").asText());

            configure(attrs("type", "local", "url", kit.url(), "model", "m", "max-retries", "0"));
            JsonNode body = ask("").json();
            assertTrue(body.path("reasoning_effort").isMissingNode(), body.toString());
        }

        @Test
        @DisplayName("max-retries: a failing request is sent max-retries + 1 times")
        void retries() {
            kit.chatStatus = 500;
            configure(attrs("type", "local", "url", kit.url(), "model", "m", "max-retries", "1"));

            assertThrows(RuntimeException.class, () -> Utilities.getModel(kit.context, "").chat("Hi"));
            assertEquals(2, kit.requests.size());
        }
    }

    @Nested
    @DisplayName("Providers")
    class Providers {

        @Test
        @DisplayName("Two models share one provider, each sends its own model name")
        void sharedProvider() throws Exception {
            provide(attrs("id", "p", "type", "local", "url", kit.url() + "/v1", "max-retries", "0"));
            assertEquals("OK_STREAMING", configure(attrs("provider", "p", "model", "small", "id", "a")));
            assertEquals("OK_STREAMING", configure(attrs("provider", "p", "model", "big", "id", "b")));

            assertEquals("small", ask("a").json().path("model").asText());
            assertEquals("big", ask("b").json().path("model").asText());
        }

        @Test
        @DisplayName("The configuration's deployment wins over the provider's")
        void deploymentOfConfigWins() throws Exception {
            provide(attrs("id", "p", "type", "azure", "url", kit.url(), "deployment", "prov-dep", "max-retries", "0"));
            configure(attrs("provider", "p", "model", "gpt-4o", "id", "a"));
            configure(attrs("provider", "p", "model", "gpt-4o", "id", "b", "deployment", "own-dep"));

            assertEquals("prov-dep", ask("a").json().path("model").asText());
            assertEquals("own-dep", ask("b").json().path("model").asText());
        }

        @Test
        @DisplayName("An endpoint attribute next to provider stops the story")
        void endpointAttributeWithProvider() {
            provide(attrs("id", "p", "type", "local", "url", kit.url()));

            BadTagAttributeException e = assertThrows(BadTagAttributeException.class,
                    () -> configure(attrs("provider", "p", "model", "m", "timeout", "5s")));
            assertTrue(e.getMessage().contains("timeout"), e.getMessage());
        }

        @Test
        @DisplayName("A provider that didn't run stops the story")
        void unknownProvider() {
            BadTagAttributeException e = assertThrows(BadTagAttributeException.class,
                    () -> configure(attrs("provider", "nobody", "model", "m")));
            assertTrue(e.getMessage().contains("nobody"), e.getMessage());
        }
    }

    @Nested
    @DisplayName("Status")
    class Status {

        @Test
        @DisplayName("A usable endpoint: OK_STREAMING, both models built, the settings kept")
        void okStreaming() {
            assertEquals("OK_STREAMING", configure(attrs("type", "local", "url", kit.url(), "model", "m", "id", "clerk",
                    "guideline", "No markdown.", "receiver", "$st")));

            assertNotNull(Utilities.getModel(kit.context, "clerk"));
            assertNotNull(Utilities.getStreamingModel(kit.context, "clerk"));
            assertEquals("OK_STREAMING", kit.symbols.get("$st"));
            assertEquals("No markdown.", Utilities.getModelAttribute(kit.context, "clerk", Constants.GUIDELINE_ATTR));
            assertEquals("m", Utilities.getModelAttribute(kit.context, "clerk", Constants.MODEL_NAME));
            assertEquals(kit.url(), Utilities.getModelAttribute(kit.context, "clerk", Constants.ENDPOINT_URL));
        }

        @Test
        @DisplayName("Configuring sends no request")
        void noRequestOnConfig() {
            configure(attrs("type", "local", "url", kit.url(), "model", "m"));

            assertTrue(kit.requests.isEmpty(), kit.requests.toString());
        }

        @Test
        @DisplayName("A provider without a usable url: ERROR, no model built, the receiver gets ERROR")
        void errorWithoutUrl() {
            assertEquals("ERROR", configure(attrs("type", "generic", "model", "m", "receiver", "$st")));

            assertNull(Utilities.getModel(kit.context, ""));
            assertEquals("ERROR", kit.symbols.get("$st"));
        }

        @Test
        @DisplayName("required with ERROR stops the story and says why")
        void requiredError() {
            TagException e = assertThrows(TagException.class,
                    () -> configure(attrs("type", "generic", "model", "m", "required", "yes")));
            assertTrue(e.getMessage().contains("url"), e.getMessage());
        }

        @Test
        @DisplayName("An endpoint taken for dead: NOT_FOUND; after <oai-reset-model-info>, OK_STREAMING again")
        void deadEndpoint() {
            ServerWideConfig breaker = new ServerWideConfig(kit.context.pluginProps());
            for (int i = 0; i < Constants.DEFAULT_PER_URL_ATTEMPTS; i++) breaker.reportFailed(kit.url());

            assertEquals("NOT_FOUND", configure(attrs("type", "local", "url", kit.url(), "model", "m")));
            assertNull(Utilities.getModel(kit.context, ""));
            assertThrows(TagException.class,
                    () -> configure(attrs("type", "local", "url", kit.url(), "model", "m", "required", "yes")));

            kit.run(new ResetModelInfoTag(), TagTestKit.element("oai-reset-model-info", Map.of("url", kit.url() + "/")));
            assertEquals("OK_STREAMING", configure(attrs("type", "local", "url", kit.url(), "model", "m")));
        }

        @Test
        @DisplayName("A configuration that fails replaces the working model of the same id")
        void failedConfigRemovesModel() {
            configure(attrs("type", "local", "url", kit.url(), "model", "m", "id", "x"));
            assertNotNull(Utilities.getModel(kit.context, "x"), "precondition: the first configuration built the model");

            configure(attrs("type", "generic", "model", "m", "id", "x"));
            assertNull(Utilities.getModel(kit.context, "x"));
            assertNull(Utilities.getStreamingModel(kit.context, "x"));
        }
    }

    @Nested
    @DisplayName("Where the model lives, and author errors")
    class Placement {

        @Test
        @DisplayName("stash-in=\"caller\": the model in the caller's stash, its status in the session's")
        void callerStash() {
            configure(attrs("type", "local", "url", kit.url(), "model", "m", "id", "c", "stash-in", "caller"));

            assertNull(kit.story.get(Utilities.modelKey("c")));
            assertNotNull(Utilities.getModel(kit.context, "caller:c"));
            assertEquals("OK_STREAMING", kit.story.get(Utilities.settingKey("c", Constants.STATUS_ATTR)));
        }

        @Test
        @DisplayName("Without model the tag stops the story")
        void missingModel() {
            assertThrows(MissingTagAttributeException.class, () -> configure(attrs("type", "local", "url", kit.url())));
        }

        @Test
        @DisplayName("A stash-in other than story or caller stops the story")
        void badStashIn() {
            assertThrows(BadTagAttributeException.class,
                    () -> configure(attrs("type", "local", "url", kit.url(), "model", "m", "stash-in", "disk")));
        }

        @Test
        @DisplayName("An id that names a place stops the story")
        void idWithPlace() {
            assertThrows(BadTagAttributeException.class,
                    () -> configure(attrs("type", "local", "url", kit.url(), "model", "m", "id", "caller:x")));
        }
    }
}
