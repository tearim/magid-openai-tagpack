package tagpacks.magid.openai.pack;

import com.zarterstein.magid.api.access.AccessLevel;
import com.zarterstein.magid.api.access.Caller;
import com.zarterstein.magid.api.access.CallerStash;
import com.zarterstein.magid.api.expressions.EvaluatorInterface;
import com.zarterstein.magid.api.packs.PluginPropsInterface;
import com.zarterstein.magid.api.packs.PluginResources;
import com.zarterstein.magid.api.som.StoryObjectModel;
import com.zarterstein.magid.api.streams.TagStreams;
import com.zarterstein.magid.api.symbols.SymbolPinax;
import com.zarterstein.magid.api.tags.MagidTag;
import com.zarterstein.magid.api.tags.StoryObjectStash;
import com.zarterstein.magid.api.tags.TagContext;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagNode;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * What a tag's unit test needs around the tag: a story to run in, as a {@link TagContext} whose symbols and narrated
 * texts the test can read, and elements as the engine hands them to a tag.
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

    /** No expressions: every text is taken as it stands. */
    private static final EvaluatorInterface PLAIN_TEXT = new EvaluatorInterface() {
        @Override public boolean isEnabled() { return false; }
        @Override public boolean hasExpressions(String text) { return false; }
        @Override public String evaluate(String text) { return text; }
        @Override public Object run(String script) { return script; }
    };

    final MapStash story = new MapStash();
    final Map<String, Object> symbols = new HashMap<>();
    /** The texts tags narrated. */
    final List<String> narrated = new ArrayList<>();
    /** Whether the Magid server is a dev server. */
    boolean devMode = false;
    final TagContext context = context();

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
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return (TagContext) Proxy.newProxyInstance(loader, new Class<?>[]{TagContext.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "stash" -> story;
                    case "caller" -> caller;
                    case "pluginProps" -> PluginPropsInterface.NONE;
                    case "pluginResources" -> PluginResources.NONE;
                    case "isDevMode" -> devMode;
                    case "isEnabled" -> "yes".equalsIgnoreCase((String) args[0]) || "true".equalsIgnoreCase((String) args[0]);
                    case "hasProcessingType" -> false;
                    case "evaluator" -> PLAIN_TEXT;
                    case "symbols" -> pinax;
                    case "som" -> som;
                    case "streams" -> TagStreams.NONE;
                    case "blockName" -> "action";
                    default -> null;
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
        String localName = name.substring(name.indexOf('-') + 1);
        List<TagNode> nodes = new ArrayList<>(List.of(children));
        return (TagElement) Proxy.newProxyInstance(TagTestKit.class.getClassLoader(), new Class<?>[]{TagElement.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "name" -> name;
                    case "localName" -> localName;
                    case "hasAttribute" -> attributes.containsKey((String) args[0]);
                    case "attribute" -> attributes.getOrDefault((String) args[0], "");
                    case "attributeNames" -> attributes.keySet();
                    case "text" -> "";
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
