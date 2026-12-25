package tagpacks.magid.openai.pack;

import com.zarterstein.magid.api.som.ChoiceInterface;
import com.zarterstein.magid.api.som.SceneInterface;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.zarterstein.magid.api.access.AccessLevel;
import com.zarterstein.magid.api.access.Caller;
import com.zarterstein.magid.api.access.CallerStash;
import com.zarterstein.magid.api.expressions.EvaluatorInterface;
import com.zarterstein.magid.api.packs.PluginPropsInterface;
import com.zarterstein.magid.api.packs.PluginResources;
import com.zarterstein.magid.api.som.StoryObjectModel;
import com.zarterstein.magid.api.streams.TagStream;
import com.zarterstein.magid.api.streams.TagStreams;
import com.zarterstein.magid.api.symbols.SymbolPinax;
import com.zarterstein.magid.api.tags.MagidTag;
import com.zarterstein.magid.api.tags.StoryObjectStash;
import com.zarterstein.magid.api.tags.TagContext;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagNode;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * What a tag's unit test needs around the tag: a fake OpenAI-compatible endpoint, and a story to run in.
 * <p>
 * The endpoint ({@link HttpServer}, on a free local port, {@link #url()}) answers {@code POST …/chat/completions}
 * with {@link #chatAnswer}, whole or, when the request asks for a stream, as server-sent events ({@link #tokens}),
 * and records every request ({@link #requests}). The story is a {@link TagContext} whose symbols, narrated texts and
 * pack settings ({@link #settings}) the test can read and set.
 * </p>
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (human-supervised agentic implementation, after magid-ollama-pack's test kit)
 */
final class TagTestKit {

    /** Objects in a map: both the session's stash and the caller's. */
    static final class MapStash implements StoryObjectStash, CallerStash {
        final Map<String, Object> objects = new HashMap<>();

        @Override public Object get(String key) { return objects.get(key); }
        @Override public boolean has(String key) { return objects.containsKey(key); }
        @Override public void put(String key, Object value) { if (value == null) objects.remove(key); else objects.put(key, value); }
        @Override public Object computeIfAbsent(String key, Supplier<?> factory) { return objects.computeIfAbsent(key, k -> factory.get()); }
        @Override public void remove(String key) { objects.remove(key); }
        @Override public Set<String> keys() { return Set.copyOf(objects.keySet()); }
        @Override public void clear() { objects.clear(); }
        @Override public String storyId() { return "test/test.xml"; }
        @Override public String packId() { return Constants.PACK_ID; }
        @Override public CallerStash at(String packId) { return this; }
        @Override public CallerStash at(String storyId, String packId) { return this; }
    }

    /** An open stream that records what it is given, and lets a test wait for its end. */
    static final class RecordingStream implements TagStream {
        final List<String> appended = new CopyOnWriteArrayList<>();
        volatile String warmUp;
        volatile String doneWith;
        volatile String failedWith;
        private final CountDownLatch ended = new CountDownLatch(1);

        @Override public String id() { return "s1"; }
        @Override public boolean isOpen() { return ended.getCount() > 0; }
        @Override public boolean isCancelled() { return false; }
        @Override public void warmUp(String text) { warmUp = text; }
        @Override public void append(String text) { appended.add(text); }
        @Override public void done(String wholeText) { doneWith = wholeText; ended.countDown(); }
        @Override public void fail(String fallback) { failedWith = fallback; ended.countDown(); }

        /** Waits until the stream is done or failed. @return {@code false} if it is still open after five seconds */
        boolean awaitEnd() throws InterruptedException {
            return ended.await(5, TimeUnit.SECONDS);
        }
    }

    /** No expressions: every text is taken as it stands. */
    private static final EvaluatorInterface PLAIN_TEXT = new EvaluatorInterface() {
        @Override public boolean isEnabled() { return false; }
        @Override public boolean hasExpressions(String text) { return false; }
        @Override public String evaluate(String text) { return text; }
        @Override public Object run(String script) { return script; }
    };

    static final ObjectMapper JSON = new ObjectMapper();

    /** A request the fake endpoint got: its path, query, headers (names in lower case) and body. */
    record Request(String method, String path, String query, Map<String, String> headers, String body) {
        JsonNode json() throws IOException {
            return JSON.readTree(body);
        }
    }

    // ─── the fake endpoint ───────────────────────────────────────────────────

    /** The text of the model's answer. */
    volatile String chatAnswer = "Hello.";
    /** A streamed answer's pieces; empty for {@link #chatAnswer} in one piece. */
    volatile List<String> tokens = List.of();
    /** The HTTP status of a chat; not 200 for a failing endpoint. */
    volatile int chatStatus = 200;
    /** How long the endpoint waits before it answers, in milliseconds. */
    volatile long delayMs = 0;
    /** The requests the endpoint got, in order. */
    final List<Request> requests = new CopyOnWriteArrayList<>();

    private final HttpServer server;

    // ─── the story ───────────────────────────────────────────────────────────

    /** The pack's settings, as {@code TagContext.pluginProps()} gives them. */
    final Map<String, String> settings = new HashMap<>();
    final MapStash story = new MapStash();
    final Map<String, Object> symbols = new HashMap<>();
    /** The texts tags narrated. */
    final List<String> narrated = new ArrayList<>();
    /** The scenes' choices: scene id → choice key → whether it is hidden. The current scene is {@code hall}. */
    final Map<String, Map<String, Boolean>> scenes = new HashMap<>();
    /** Whether the Magid server is a dev server. */
    boolean devMode = false;
    /** The stream a tag gets when it opens one; {@code null} for a client that takes no streamed texts. */
    RecordingStream stream = null;
    final TagContext context;

    TagTestKit() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext("/", this::serve);
        server.start();
        context = context();
    }

    /** Stops the fake endpoint. */
    void stop() {
        server.stop(0);
    }

    /** @return the fake endpoint's address, e.g. {@code http://127.0.0.1:50123} */
    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** @return the last request the endpoint got */
    Request lastRequest() {
        return requests.getLast();
    }

    private void serve(HttpExchange exchange) throws IOException {
        Map<String, String> headers = new HashMap<>();
        exchange.getRequestHeaders().forEach((name, values) ->
                headers.put(name.toLowerCase(Locale.ROOT), String.join(",", values)));
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                exchange.getRequestURI().getRawQuery(), headers, body));
        if (delayMs > 0) {
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        int status = 200;
        String contentType = "application/json";
        String answer;
        if (!exchange.getRequestURI().getPath().endsWith("/chat/completions")) {
            status = 404;
            answer = "{\"error\":{\"message\":\"not found\"}}";
        } else if (chatStatus != 200) {
            status = chatStatus;
            answer = "{\"error\":{\"message\":\"the fake endpoint fails\",\"type\":\"test\"}}";
        } else if (!body.isBlank() && JSON.readTree(body).path("stream").asBoolean(false)) {
            contentType = "text/event-stream";
            answer = streamedAnswer();
        } else {
            answer = JSON.writeValueAsString(Map.of("id", "c1", "object", "chat.completion", "created", 1,
                    "model", "m",
                    "choices", List.of(Map.of("index", 0, "finish_reason", "stop",
                            "message", Map.of("role", "assistant", "content", chatAnswer))),
                    "usage", Map.of("prompt_tokens", 1, "completion_tokens", 1, "total_tokens", 2)));
        }
        byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /** The answer as an OpenAI endpoint streams it: an event per piece, a closing chunk, then {@code [DONE]}. */
    private String streamedAnswer() throws IOException {
        StringBuilder events = new StringBuilder();
        for (String token : tokens.isEmpty() ? List.of(chatAnswer) : tokens) {
            events.append("data: ").append(JSON.writeValueAsString(chunk(Map.of("content", token), null))).append("\n\n");
        }
        events.append("data: ").append(JSON.writeValueAsString(chunk(Map.of(), "stop"))).append("\n\n");
        events.append("data: [DONE]\n\n");
        return events.toString();
    }

    private static Map<String, Object> chunk(Map<String, String> delta, String finishReason) {
        Map<String, Object> choice = new HashMap<>();
        choice.put("index", 0);
        choice.put("delta", delta);
        choice.put("finish_reason", finishReason);
        return Map.of("id", "c1", "object", "chat.completion.chunk", "created", 1, "model", "m",
                "choices", List.of(choice));
    }

    private TagContext context() {
        MapStash callers = new MapStash();
        Caller caller = new Caller() {
            @Override public AccessLevel level() { return AccessLevel.USER; }
            @Override public String pseudonymousId() { return "test-id"; }
            @Override public Optional<Locale> locale() { return Optional.empty(); }
            @Override public boolean inGroup(String group) { return false; }
            @Override public CallerStash stash() { return callers; }
        };
        ClassLoader loader = TagTestKit.class.getClassLoader();
        SymbolPinax pinax = (SymbolPinax) Proxy.newProxyInstance(loader, new Class<?>[]{SymbolPinax.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "set" -> { symbols.put((String) args[0], args[1]); yield null; }
                    case "has" -> symbols.containsKey((String) args[0]);
                    case "get" -> symbols.get((String) args[0]);
                    case "getString" -> symbols.containsKey((String) args[0]) ? String.valueOf(symbols.get((String) args[0]))
                            : args.length > 1 ? args[1] : "";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        StoryObjectModel som = (StoryObjectModel) Proxy.newProxyInstance(loader, new Class<?>[]{StoryObjectModel.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "narrate" -> { narrated.add(String.valueOf(args[0])); yield null; }
                    case "currentSceneId" -> "hall";
                    case "scene" -> Optional.ofNullable(scenes.get((String) args[0])).map(choices -> scene(choices));
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return (TagContext) Proxy.newProxyInstance(loader, new Class<?>[]{TagContext.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "stash" -> story;
                    case "caller" -> caller;
                    case "pluginProps" -> (PluginPropsInterface) settings::getOrDefault;
                    case "pluginResources" -> PluginResources.NONE;
                    case "isDevMode" -> devMode;
                    case "isEnabled" -> args[0] != null && java.util.Set.of("yes", "true", "1", "enabled")
                            .contains(((String) args[0]).strip().toLowerCase(java.util.Locale.ROOT));
                    case "hasProcessingType" -> false;
                    case "evaluator" -> PLAIN_TEXT;
                    case "symbols" -> pinax;
                    case "som" -> som;
                    case "streams" -> stream == null ? TagStreams.NONE : (TagStreams) () -> stream;
                    case "blockName" -> "action";
                    default -> null;
                });
    }

    /** A scene of {@link #scenes}: its choices can be found, shown and hidden. */
    private static SceneInterface scene(Map<String, Boolean> choices) {
        ClassLoader loader = TagTestKit.class.getClassLoader();
        return (SceneInterface) Proxy.newProxyInstance(loader, new Class<?>[]{SceneInterface.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "choice" -> Optional.ofNullable(choices.containsKey((String) args[0]) ? (String) args[0] : null)
                            .map(trigger -> (ChoiceInterface) Proxy.newProxyInstance(loader,
                                    new Class<?>[]{ChoiceInterface.class}, (p, m, a) -> switch (m.getName()) {
                                        case "getTrigger" -> trigger;
                                        case "isHidden" -> choices.get(trigger);
                                        case "hide" -> { choices.put(trigger, true); yield null; }
                                        case "show" -> { choices.put(trigger, false); yield null; }
                                        default -> throw new UnsupportedOperationException(m.getName());
                                    }));
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    /**
     * An element as the engine hands it to a tag.
     *
     * @param name       its full name, e.g. {@code oai-persona}
     * @param attributes its attributes
     * @param children   its child elements
     */
    static TagElement element(String name, Map<String, String> attributes, TagElement... children) {
        return element(name, "", attributes, children);
    }

    /**
     * An element with text, as the engine hands it to a tag.
     *
     * @param name       its full name, e.g. {@code oai-rule}
     * @param text       its text
     * @param attributes its attributes
     * @param children   its child elements
     */
    static TagElement element(String name, String text, Map<String, String> attributes, TagElement... children) {
        String localName = name.substring(name.indexOf('-') + 1);
        List<TagNode> nodes = new ArrayList<>(List.of(children));
        return (TagElement) Proxy.newProxyInstance(TagTestKit.class.getClassLoader(), new Class<?>[]{TagElement.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "name" -> name;
                    case "localName" -> localName;
                    case "hasAttribute" -> attributes.containsKey((String) args[0]);
                    case "attribute" -> attributes.getOrDefault((String) args[0], "");
                    case "attributeNames" -> attributes.keySet();
                    case "text" -> text;
                    case "children" -> new ArrayList<>(nodes);
                    case "toString" -> "<" + name + ">";
                    default -> null;
                });
    }

    /**
     * Binds the tag to the element in this story and runs it, as in an action.
     *
     * @return the tag's result
     */
    Map<String, String> run(MagidTag tag, TagElement element) {
        tag.bind(element, context);
        return tag.process(element, "action");
    }
}
