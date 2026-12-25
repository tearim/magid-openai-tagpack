package tagpacks.magid.openai.pack;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.zarterstein.magid.api.packs.PluginResources;
import com.zarterstein.magid.api.tags.BadTagAttributeException;
import com.zarterstein.magid.api.tags.MagidAttribute;
import com.zarterstein.magid.api.tags.MagidTag;
import com.zarterstein.magid.api.tags.SemanticType;
import com.zarterstein.magid.api.tags.StoryNames;
import com.zarterstein.magid.api.tags.TagContext;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagException;
import com.zarterstein.magid.api.tags.TagNode;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ResponseFormat;
import dev.langchain4j.model.chat.request.ResponseFormatType;
import dev.langchain4j.model.chat.request.json.JsonEnumSchema;
import dev.langchain4j.model.chat.request.json.JsonIntegerSchema;
import dev.langchain4j.model.chat.request.json.JsonNumberSchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonSchema;
import dev.langchain4j.model.chat.request.json.JsonSchemaElement;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;
import tagpacks.magid.openai.pack.Constants.ModelStatus;
import tagpacks.magid.openai.pack.utilities.Failures;
import tagpacks.magid.openai.pack.utilities.Utilities;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.zarterstein.magid.api.tags.AttributeRequired.SOMETIMES;
import static com.zarterstein.magid.api.tags.AttributeRequired.YES;
import static com.zarterstein.magid.api.tags.AttributeType.DECIMAL;
import static com.zarterstein.magid.api.tags.AttributeType.ONE_OF;
import static com.zarterstein.magid.api.tags.AttributeType.SWITCH;
import static com.zarterstein.magid.api.tags.AttributeUse.WRITES;

/**
 * What the pack's decision tags share ({@code <oai-select>}: {@link SelectTag}; {@code <oai-filter>}:
 * {@link FilterTag}): a model judges an input by the author's rule, and its answers go into symbols.
 * <pre>{@code
 * <oai-filter input="{user.answer}" model-id="judge" time-receiver="$ms">
 *     <oai-rule>You triage messages sent to a bank's support desk.</oai-rule>
 *     ...the tag's own children...
 *     <oai-flag   name="urgent" when="they are in a hurry" receiver="$urgent"/>
 *     <oai-assess name="anger"  ask="how angry are they?" min="0" max="10" receiver="$anger"/>
 *     <oai-assess name="topic"  ask="what is it about?" one-of="cards, loans, other" receiver="$topic"/>
 * </oai-filter>
 * }</pre>
 * <p><b>Attributes of every decision tag</b></p>
 * <ul>
 *   <li>{@code input}: the text to judge, usually what the player typed;</li>
 *   <li>{@code rule}: what the model is to decide, in plain words; or an {@code <oai-rule>} child with the same text.
 *   One of the two, not both;</li>
 *   <li>{@code model-id}: the {@code id} of an {@code <oai-cfg>}; without it, the default model. A model that was
 *   never configured, one that isn't usable ({@code NOT_FOUND}, {@code ERROR}) or whose endpoint is taken for dead
 *   stops the story;</li>
 *   <li>{@code time-receiver}: a symbol that gets the call's time in whole milliseconds;</li>
 *   <li>{@code debug-info="yes"}: on a dev server, logs the request, the call's time and the model's raw answer;
 *   {@code debug-receiver} names a symbol that gets the time and the raw answer.</li>
 * </ul>
 * <p><b>Children of every decision tag</b></p>
 * <ul>
 *   <li>{@code <oai-flag name="…" when="…" receiver="…"/>}: a yes/no question beside the main one; the symbol gets
 *   {@code true} or {@code false};</li>
 *   <li>{@code <oai-assess name="…" ask="…" receiver="…"/>} with {@code min} and {@code max} ({@code type="int"}, the
 *   default, or {@code "float"}): the symbol gets a number in that range; with {@code one-of="a, b, c"} instead: one
 *   of those values.</li>
 * </ul>
 * <p>
 * Names are unique within a tag. A decision tag runs once, in an action or {@code <on-entry>}, not in a description.
 * The answers are written all or nothing: if one of them can't be used, or the request fails (a timeout, a refusal),
 * no symbol is written, and the reason is logged. A decision routes the story, so a model that can't be asked at all
 * stops it, where {@code <oai-reply>} would show a fallback: an author who expects a decision must not get a branch
 * nobody chose.
 * </p>
 * <p>
 * <b>The request.</b> The system message is the tag's prompt (a file of the pack's resources,
 * {@code prompts/<tag>.<model>.prompt.txt}, else {@code prompts/<tag>.default.prompt.txt}, else the built-in one) with
 * its slots filled; the user message is the input between two marker lines with a random nonce, so the input can't
 * pass for the author's instructions. The answer must fit a JSON schema ({@code response_format}), at temperature 0,
 * seed 0, with at most {@value #MAX_ANSWER_TOKENS} tokens ({@code max_tokens} for a {@code local} endpoint, which
 * reads only that, {@code max_completion_tokens} for the others, whose reasoning models refuse {@code max_tokens}).
 * A reasoning model spends tokens on reasoning first: configure it with {@code reasoning-effort} {@code none} (Ollama)
 * or {@code minimal} (OpenAI), or its answer may be cut off.
 * </p>
 * <p>
 * <b>For a subclass:</b> the base class reads and checks the model, the rule, the flags and the assessments, builds
 * the prompt, the schema and the request, and asks the model. A subclass passes its own parts to each step: its
 * checks, its children, its schema properties and its prompt slots.
 * </p>
 *
 * @author Mark-Marion Gondelman (Creator, Code)
 * @author Refactoring: Claude Code (human-supervised agentic refactoring: adapted from magid-ollama-pack for
 *         OpenAI-compatible chat endpoints, without the decision-model route, with the circuit breaker)
 * @author JavaDocs: Claude Code (Model: claude-opus-5-5)
 */
@MagidAttribute(name = "input", required = YES, description = "The text the model judges, usually what the player typed")
@MagidAttribute(name = "rule", required = SOMETIMES,
                description = "What the model decides, in plain words; or an <oai-rule> inside the tag, not both")
@MagidAttribute(name = "model-id", refersTo = "model",
                description = "The id of the <oai-cfg> whose model decides; without it, the default model")
@MagidAttribute(name = "time-receiver", refersTo = StoryNames.SYMBOL, use = WRITES, evaluated = false,
                description = "A symbol that gets how long the model took, in milliseconds")
@MagidAttribute(name = "debug-info", type = SWITCH, defaultValue = "no",
                description = "On a dev server: log the request, the time and the model's answer")
@MagidAttribute(name = "debug-receiver", refersTo = StoryNames.SYMBOL, use = WRITES, evaluated = false,
                description = "With debug-info, on a dev server: a symbol that gets the time and the model's answer")
@MagidAttribute(name = "name", on = "flag", required = YES,
                description = "The flag's name, its own within the tag")
@MagidAttribute(name = "when", on = "flag", required = YES, description = "When the flag is true, in plain words")
@MagidAttribute(name = "receiver", on = "flag", required = YES, refersTo = StoryNames.SYMBOL, use = WRITES,
                evaluated = false, description = "The symbol that gets true or false")
@MagidAttribute(name = "name", on = "assess", required = YES,
                description = "The assessment's name, its own within the tag")
@MagidAttribute(name = "ask", on = "assess", required = YES, description = "The question the model answers")
@MagidAttribute(name = "receiver", on = "assess", required = YES, refersTo = StoryNames.SYMBOL, use = WRITES,
                evaluated = false, description = "The symbol that gets the answer")
@MagidAttribute(name = "one-of", on = "assess", required = SOMETIMES, separator = ",",
                description = "The answers allowed, at least two; without it, min and max")
@MagidAttribute(name = "min", on = "assess", required = SOMETIMES, type = DECIMAL,
                description = "Without one-of: the lowest number the answer may be")
@MagidAttribute(name = "max", on = "assess", required = SOMETIMES, type = DECIMAL,
                description = "Without one-of: the highest number the answer may be, above min")
@MagidAttribute(name = "type", on = "assess", type = ONE_OF, values = {"int", "float"}, defaultValue = "int",
                description = "With min and max: a whole number, or any number")
public abstract class AbstractRuleBasedDecisionTag extends MagidTag {

    protected static final Logger logger = Logger.getLogger(AbstractRuleBasedDecisionTag.class.getName());

    // ─── what the steps of process() hand on to each other (a new instance per use) ──

    /** The model's id ({@code model-id}; empty for the default model) and its name at its endpoint. */
    protected String modelId;
    protected String modelName;

    /** The author's rule: the {@code rule} attribute or the {@code <oai-rule>} child. */
    protected String rule = "";
    /** Each flag's name and when it is true; each flag's name and receiver. */
    protected final Map<String, String> flags = new LinkedHashMap<>();
    protected final Map<String, String> flagSymbolTargets = new HashMap<>();
    /** Each assessment's name and its line in the prompt; what it allows; its part of the schema. */
    protected final Map<String, String> assessments = new LinkedHashMap<>();
    protected final Map<String, Assessment> assessmentSpecs = new LinkedHashMap<>();
    protected final Map<String, JsonSchemaElement> assessmentSchemas = new LinkedHashMap<>();
    /** The answer's keys, in order: the tag's own, the flags, the assessments. */
    protected final List<String> keys = new ArrayList<>();

    /** The model, its endpoint, and the request for it. */
    protected ChatModel chatModel;
    protected String endpoint;
    protected ChatRequest request;

    protected static final ObjectMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)          // {"category":"a","category":"b"} is invalid
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)        // {"…"} followed by junk is invalid
            .build();

    /** A slot in a prompt template: {@code %%NAME%%}. */
    protected static final Pattern SLOT = Pattern.compile("%%([A-Z_]+)%%");
    protected static final SecureRandom RANDOM = new SecureRandom();
    /** The prompt file of the user turn, which only wraps the input. */
    protected static final String INPUT_PROMPT_KEY = "prompts/user-input.txt";
    /** A decision is a few tokens. */
    protected static final int MAX_ANSWER_TOKENS = 256;
    protected static final String DEFAULT_INPUT_PROMPT = """
            <<<INPUT %%NONCE%%
            %%INPUT%%
            INPUT %%NONCE%%>>>""";

    protected String systemMessage;
    protected String userMessage;
    /** The answer's shape ({@link #buildChatSchema}), sent as the request's {@code response_format}. */
    protected JsonObjectSchema.Builder querySchema;

    /**
     * What an {@code <oai-assess>} asks for, and where its answer goes.
     *
     * @param receiver the symbol the answer goes into
     * @param type     {@code int}, {@code float} or {@code one-of}
     * @param min      the smallest number allowed ({@code int}, {@code float})
     * @param max      the largest number allowed ({@code int}, {@code float})
     * @param values   the values allowed ({@code one-of})
     */
    protected record Assessment(String receiver, String type, double min, double max, List<String> values) {}

    /** @return the key of a prompt file of this tag, e.g. {@code prompts/select.<name>.prompt.txt} */
    protected abstract String qualifiedNameOf(String name);

    /** @return the system prompt used when the pack has no prompt file for this tag */
    protected abstract String builtInPrompt();

    /**
     * Reads a chat answer and, if it is valid, writes it: the tag's own values, the flags and the assessments (all or
     * nothing).
     *
     * @param raw the model's answer, a JSON object; {@code null} if there was none
     * @return whether the answer was valid and written
     */
    protected abstract boolean updateSymbols(String raw);

    /** A model's name as a key part: {@code :} → {@code __}, {@code /} → {@code --}. */
    protected static String keyPartOf(String modelName) {
        return modelName.replace(":", "__").replace("/", "--");
    }

    /** An attribute of an element, evaluated. */
    protected String evaluated(TagElement el, String attrName) {
        return tagContext.evaluator().evaluate(el.attribute(attrName));
    }

    /**
     * Where the tag stands and which model it asks: in an action, past the tag's own checks, a usable model on an
     * endpoint that isn't taken for dead. Sets {@link #modelId}, {@link #modelName}, {@link #endpoint}.
     *
     * @param tagChecks the tag's own checks of its element (e.g. select's {@code receiver}), run before the model's
     * @throws TagException in a narration block, for a failed check of the tag's, without a configured model, for a
     *                      model that isn't usable ({@code NOT_FOUND}, {@code ERROR}), or one whose endpoint is taken
     *                      for dead
     */
    protected void prerequisites(TagElement element, String context, List<Consumer<TagElement>> tagChecks) {
        // A guard: the engine runs only text generators in a narration block, so a decision tag there is skipped
        // before process() is called. This holds if that ever changes.
        if (tagContext.hasProcessingType(context, SemanticType.NARRATION_BLOCK)) {
            throw new TagException("`" + element.name() + "` decides once, so it belongs in an action or "
                    + "<on-entry>, not in a <" + context + ">", element);
        }
        for (Consumer<TagElement> check : tagChecks) {
            check.accept(element);
        }
        modelId = getAttributeAsString("model-id");
        rule = getAttributeAsString("rule");
        ModelStatus status = Utilities.requireModelStatus(tagContext, element, modelId);
        String shownId = modelId.isEmpty() ? "(the default)" : modelId;
        if (status != ModelStatus.OK_STREAMING) {
            throw new TagException("`" + element.name() + "` can't decide: model `" + shownId + "` is " + status
                    + (status == ModelStatus.NOT_FOUND ? " (its endpoint doesn't have it, or is taken for dead)"
                    : " (its provider can't work)") + "; a decision routes the story, so it doesn't go on without one",
                    element);
        }
        endpoint = Utilities.getModelAttribute(tagContext, modelId, Constants.ENDPOINT_URL);
        if (!new ServerWideConfig(tagContext.pluginProps()).mayTry(endpoint)) {
            throw new TagException("`" + element.name() + "` can't decide: the endpoint of model `" + shownId + "` ("
                    + endpoint + ") is taken for dead after failed requests; a decision routes the story, so it "
                    + "doesn't go on without one", element);
        }
        modelName = Utilities.getModelAttribute(tagContext, modelId, Constants.MODEL_NAME);
    }

    /**
     * The tag's system prompt: the pack's file for the exact model, else for any tag of it ({@code name:tag}), else the
     * default file, else {@link #builtInPrompt()}.
     */
    protected String getPromptText(String ofModelName) {
        PluginResources resources = tagContext.pluginResources();
        if (ofModelName != null && !ofModelName.isEmpty()) {
            // the exact model, e.g. select.gpt-4o-mini.prompt.txt
            String exact = qualifiedNameOf(keyPartOf(ofModelName));
            if (PluginResources.isValidKey(exact) && resources.exists(exact)) {
                return resources.text(exact).orElseThrow();
            }
            // any tag of it, e.g. select.qwen3.5.prompt.txt for qwen3.5:4b
            if (ofModelName.contains(":")) {
                String family = qualifiedNameOf(keyPartOf(ofModelName.substring(0, ofModelName.indexOf(":"))));
                if (PluginResources.isValidKey(family) && resources.exists(family)) {
                    return resources.text(family).orElseThrow();
                }
            }
        }
        return resources.text(qualifiedNameOf("default")).orElse(builtInPrompt());
    }

    /**
     * The prefix the story uses for the pack, e.g. {@code oai-}, read from the bound element: so not before
     * {@code bind} (a field initialised with it fails while the tag is constructed).
     */
    protected String prefix() {
        String name = element.name();
        return name.substring(0, name.length() - element.localName().length());
    }

    /** 8 hex characters, new for every call. */
    protected static String newNonce() {
        byte[] bytes = new byte[4];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    /**
     * Fills a template's slots in one pass, so a value that contains {@code %%RULE%%} stays text.
     *
     * @throws TagException for a slot the map doesn't have
     */
    protected String fill(String template, Map<String, String> slots) {
        Matcher m = SLOT.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String value = slots.get(m.group(1));
            if (value == null) {
                throw new TagException("`" + element.name() + "`: the prompt template has an unknown slot `%%"
                        + m.group(1) + "%%`", element);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(value));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** Stops the tag, naming every attribute of {@code neededAttrs} the element lacks. */
    protected void throwOnMissingAttrs(TagElement el, List<String> neededAttrs) {
        StringBuilder problems = new StringBuilder();
        for (String neededAttr : neededAttrs) {
            if (!el.hasAttribute(neededAttr)) {
                problems.append("-`").append(neededAttr).append("` attribute is missing\n");
            }
        }
        if (!problems.isEmpty()) {
            throw new TagException("There was a problem with `" + el.name() + "` tag: " + problems, el);
        }
    }

    /**
     * The model's answer as a JSON object with as many keys as the tag asked for; {@code null} (and the reason logged)
     * if it isn't one.
     *
     * @param raw  the model's answer; {@code null} if there was none
     * @param keys how many keys the answer must have: the tag's own, the flags' and the assessments'
     */
    protected JsonNode parsedAnswer(String raw, int keys) {
        JsonNode answer;
        try {
            answer = JSON.readTree(raw == null ? "" : raw);
        } catch (JsonProcessingException e) {
            invalid("not JSON: " + e.getOriginalMessage());              // cut off or not JSON
            return null;
        }
        if (answer == null || !answer.isObject()) {
            invalid("not a JSON object");
            return null;
        }
        if (answer.size() != keys) {
            invalid("wrong number of keys");
            return null;
        }
        return answer;
    }

    /**
     * Checks the flags' and the assessments' values in an answer and puts each into {@code values} under its
     * receiver; writes nothing.
     *
     * @param answer the answer ({@link #parsedAnswer})
     * @param values receiver → value, filled here
     * @return whether every value was valid (if not, the reason is logged)
     */
    protected boolean readFlagsAndAssessments(JsonNode answer, Map<String, Object> values) {
        for (String flag : flags.keySet()) {
            JsonNode value = answer.get(flag);
            if (value == null || !value.isBoolean()) return invalid("flag `" + flag + "` is not true/false");
            values.put(flagSymbolTargets.get(flag), value.booleanValue());
        }
        for (Map.Entry<String, Assessment> entry : assessmentSpecs.entrySet()) {
            String name = entry.getKey();
            Assessment spec = entry.getValue();
            JsonNode value = answer.get(name);
            if (value == null) return invalid("assessment `" + name + "` is missing");
            switch (spec.type()) {
                case "one-of" -> {
                    if (!value.isTextual() || !spec.values().contains(value.asText())) {
                        return invalid("assessment `" + name + "` is not one of " + spec.values());
                    }
                    values.put(spec.receiver(), value.asText());
                }
                case "int" -> {
                    if (!value.isIntegralNumber() || value.asLong() < spec.min() || value.asLong() > spec.max()) {
                        return invalid("assessment `" + name + "` is not a whole number from " + (long) spec.min()
                                + " to " + (long) spec.max());
                    }
                    values.put(spec.receiver(), value.asLong());
                }
                default -> {                                                 // float
                    if (!value.isNumber() || value.asDouble() < spec.min() || value.asDouble() > spec.max()) {
                        return invalid("assessment `" + name + "` is not a number from " + spec.min()
                                + " to " + spec.max());
                    }
                    values.put(spec.receiver(), value.asDouble());
                }
            }
        }
        return true;
    }

    /** Logs why an answer is invalid. @return {@code false}, for {@code return invalid(…)} */
    protected boolean invalid(String why) {
        logger.warning("`" + element.name() + "`: invalid answer, nothing written: " + why);
        return false;
    }

    /**
     * A flag's or an assessment's name, checked: not empty, not one of the tag's own keys, and not used by another
     * flag or assessment of this tag (the names are the answer's keys).
     */
    protected String checkedName(TagElement el) {
        String name = evaluated(el, "name").strip();
        if (name.isEmpty() || reservedKeys().contains(name) || flags.containsKey(name)
                || assessments.containsKey(name)) {
            throw new BadTagAttributeException(el, "name",
                    "a name of its own: not empty, not " + reservedKeys() + ", not another flag's or assessment's");
        }
        return name;
    }

    /** The answer keys a flag or an assessment may not take: the tag's own (select's {@code category}). */
    protected Set<String> reservedKeys() {
        return Set.of();
    }

    /** An attribute as a number: a whole number for {@code int}. */
    protected double numberOf(TagElement el, String attr, String type) {
        String text = evaluated(el, attr).strip();
        try {
            return type.equals("int") ? Long.parseLong(text) : Double.parseDouble(text);
        } catch (NumberFormatException e) {
            throw new BadTagAttributeException(el, attr, type.equals("int") ? "a whole number" : "a number");
        }
    }

    /**
     * Whether to give debug info: {@code debug-info} is on (Magid's yes/no rule, {@link TagContext#isEnabled(String)})
     * and this is a dev server ({@link TagContext#isDevMode()}).
     */
    protected boolean isDebugOn(TagElement element) {
        if (!tagContext.isEnabled(evaluated(element, "debug-info").strip())) return false;
        if (!tagContext.isDevMode()) {
            logger.info("`" + element.name() + "`: `debug-info` and `debug-receiver` work on a dev server only; ignored");
            return false;
        }
        return true;
    }

    protected String flagsText(Map<String, String> flags) {
        StringBuilder sb = new StringBuilder();
        sb.append("FLAG NAMES ARE GIVEN AS ``flagname``.\n");
        for (Map.Entry<String, String> entry : flags.entrySet()) {
            sb.append("``").append(entry.getKey()).append("`` SET THIS TO 'TRUE' WHEN YOU THINK THIS APPLIES TO THE "
                    + "MESSAGE BY THE AUTHOR'S RULE PROVIDED AND: ").append(entry.getValue()).append("\n");
        }
        return sb.toString();
    }

    protected String assessText(Map<String, String> assessments) {
        StringBuilder sb = new StringBuilder();
        sb.append("ASSESSMENT VAR NAMES ARE GIVEN AS ``varname``.\n");
        for (Map.Entry<String, String> entry : assessments.entrySet()) {
            sb.append("``").append(entry.getKey()).append("``: ").append(entry.getValue()).append("\n");
        }
        return sb.toString();
    }

    /**
     * Builds the answer's schema ({@link #querySchema}): the tag's own properties first, then the flags (booleans)
     * and the assessments; every key in {@link #keys} is required, no other key allowed.
     *
     * @param tagProperties the tag's own properties (e.g. select's {@code category}), added in this order
     */
    protected void buildChatSchema(List<Consumer<JsonObjectSchema.Builder>> tagProperties) {
        querySchema = JsonObjectSchema.builder();
        for (Consumer<JsonObjectSchema.Builder> property : tagProperties) {
            property.accept(querySchema);
        }
        flags.forEach(querySchema::addBooleanProperty);
        assessmentSchemas.forEach(querySchema::addProperty);
        querySchema.required(keys).additionalProperties(false);
    }

    /**
     * Builds the two messages: the system turn from the tag's prompt ({@link #getPromptText}) with its slots filled,
     * and the user turn with the input between the nonce's markers. Sets {@link #systemMessage}, {@link #userMessage}.
     *
     * @param tagSlots the tag's own slots (e.g. select's {@code CATEGORIES}, {@code FALLBACK}); the common ones are
     *                 {@code NONCE}, {@code RULE}, {@code FLAGS}, {@code ASSESSMENTS} and {@code KEYS}
     * @throws TagException if a slot of the tag's has a common slot's name, or the template has an unknown slot
     */
    protected void buildChatMessages(Map<String, String> tagSlots) {
        String nonce = newNonce();
        Map<String, String> slots = new HashMap<>(Map.of(
                "NONCE", nonce,
                "RULE", rule,
                "FLAGS", flags.isEmpty() ? "(none)" : flagsText(flags),
                "ASSESSMENTS", assessments.isEmpty() ? "(none)" : assessText(assessments),
                "KEYS", String.join(", ", keys)));
        tagSlots.forEach((slot, value) -> {
            if (slots.putIfAbsent(slot, value) != null) {
                throw new TagException("`" + element.name() + "`: the slot `%%" + slot + "%%` is a common one", element);
            }
        });
        systemMessage = fill(getPromptText(modelName), slots);
        // the player's text goes into the user turn only, between the nonce's markers
        userMessage = fill(tagContext.pluginResources().text(INPUT_PROMPT_KEY).orElse(DEFAULT_INPUT_PROMPT),
                Map.of("NONCE", nonce, "INPUT", getAttributeAsString("input")));
    }

    /**
     * Finds the model and builds the request: the two messages, the schema, a cold and short decoding. Sets
     * {@link #chatModel}, {@link #request}. Asks nothing.
     *
     * @throws TagException if the model isn't where {@code <oai-cfg>} keeps it
     */
    protected void buildChatRequest() {
        chatModel = Utilities.getModel(tagContext, modelId);
        if (chatModel == null) {
            throw Utilities.noModelConfigured(element, modelId);
        }
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(new SystemMessage(systemMessage));
        messages.add(new UserMessage(userMessage));
        OpenAiChatRequestParameters.Builder parameters = OpenAiChatRequestParameters.builder()
                .temperature(0.0)
                .seed(0)
                .responseFormat(ResponseFormat.builder()
                        .type(ResponseFormatType.JSON)
                        .jsonSchema(JsonSchema.builder().name("decision").rootElement(querySchema.build()).build())
                        .build());
        // a local server (Ollama) reads only max_tokens; OpenAI's reasoning models refuse it and read the newer one
        String type = Utilities.getModelAttribute(tagContext, modelId, Constants.ENDPOINT_TYPE);
        if (ProviderType.LOCAL.xmlName().equals(type)) {
            parameters.maxOutputTokens(MAX_ANSWER_TOKENS);
        } else {
            parameters.maxCompletionTokens(MAX_ANSWER_TOKENS);
        }
        request = ChatRequest.builder().messages(messages).parameters(parameters.build()).build();
    }

    @Override
    public boolean newLine() {
        return false;
    }

    @Override
    public boolean zeroLength() {
        return false;
    }

    /** Reads the {@code <oai-rule>} child: one rule, from the attribute or the child, never both, never empty. */
    protected void determineRule(TagElement el) {
        if (!rule.isEmpty()) {
            throw new TagException("Two (or more) rules found for `" + element.name() + "`: it should be either a "
                    + "`rule` attribute or a <" + prefix() + "rule> child. One rule per request, please.", element);
        }
        String elementRule = tagContext.evaluator().evaluate(el.text().strip());
        if (elementRule.isEmpty()) {
            throw new TagException("Empty rule found for `" + element.name() + "`.", element);
        }
        rule = elementRule;
    }

    /** Stops the tag without a rule. */
    protected void requireRule() {
        if (rule.isEmpty()) {
            throw new TagException("No rule found for `" + element.name() + "`: it should be either a `rule` "
                    + "attribute or a <" + prefix() + "rule> child.", element);
        }
    }

    /** Reads an {@code <oai-flag>}: its name, when it is true, its receiver. */
    protected void readFlag(TagElement el) {
        throwOnMissingAttrs(el, List.of("name", "when", "receiver"));
        String name = checkedName(el);
        flags.put(name, evaluated(el, "when"));
        flagSymbolTargets.put(name, el.attribute("receiver"));
    }

    /** Reads an {@code <oai-assess>}: its name, its question, what it allows (prompt line, schema), its receiver. */
    protected void readAssessment(TagElement el) {
        throwOnMissingAttrs(el, List.of("name", "receiver", "ask"));
        String name = checkedName(el);
        String ask = evaluated(el, "ask");
        if (el.hasAttribute("one-of")) {
            List<String> values = Arrays.stream(evaluated(el, "one-of").split(",")).map(String::strip)
                    .filter(v -> !v.isEmpty()).toList();
            if (values.size() < 2) {
                throw new BadTagAttributeException(el, "one-of", "a comma-separated list of values");
            }
            assessments.put(name, ask + " (exactly one of: " + String.join(", ", values) + ")");
            assessmentSchemas.put(name, JsonEnumSchema.builder().enumValues(values).build());
            assessmentSpecs.put(name, new Assessment(el.attribute("receiver"), "one-of", 0, 0, values));
        } else {
            throwOnMissingAttrs(el, List.of("min", "max"));
            String type = el.hasAttribute("type") ? evaluated(el, "type").strip().toLowerCase(Locale.ROOT) : "int";
            if (!type.equals("int") && !type.equals("float")) {
                throw new BadTagAttributeException(el, "type", "`int` or `float`");
            }
            double min = numberOf(el, "min", type);
            double max = numberOf(el, "max", type);
            if (min > max) {
                throw new BadTagAttributeException(el, "max", "`max` is smaller than `min`");
            }
            if (min == max) {
                throw new BadTagAttributeException(el, "max", "`max` is equal to `min`");
            }
            String range = "from " + evaluated(el, "min") + " to " + evaluated(el, "max");
            assessments.put(name, ask + " (" + (type.equals("int") ? "a whole number " : "a number ") + range + ")");
            // langchain4j's number schemas have no minimum/maximum: the range goes into the description and is
            // checked in readFlagsAndAssessments
            assessmentSchemas.put(name, type.equals("float")
                    ? JsonNumberSchema.builder().description(range).build()
                    : JsonIntegerSchema.builder().description(range).build());
            assessmentSpecs.put(name, new Assessment(el.attribute("receiver"), type, min, max, List.of()));
        }
    }

    /**
     * Reads the children and checks them, building what the prompt and the schema need: the flags and the
     * assessments (read here for every tag) with their receivers and schemas, the tag's own children, and
     * {@link #keys}: the tag's keys first, then the flags' and the assessments'.
     *
     * @param tagChildren the tag's own children by their full name (e.g. {@code oai-option}), and how to read each
     * @param tagChecks   run after the children are read, before the flags' and assessments' keys are added: the
     *                    tag's checks of its children, and its own keys
     * @throws TagException for a child the tag doesn't take, a missing or bad attribute of a child, or a failed
     *                      check of the tag's
     */
    protected void validateAndFillFlagsAndAssessments(TagElement element, Map<String, Consumer<TagElement>> tagChildren,
                                                      List<Runnable> tagChecks) {
        Map<String, Consumer<TagElement>> readers = new HashMap<>(tagChildren);
        readers.put(prefix() + "flag", this::readFlag);
        readers.put(prefix() + "assess", this::readAssessment);
        for (TagNode child : element.children()) {
            if (child instanceof TagElement el) {
                Consumer<TagElement> reader = readers.get(el.name());
                if (reader == null) {
                    // a typo (<oai-optoin>) or a tag that has no place here would be dropped without a word
                    throw new TagException("`" + element.name() + "` doesn't take a <" + el.name()
                            + ">; its children are " + String.join(", ", new TreeSet<>(readers.keySet())), el);
                }
                reader.accept(el);
            }
        }
        for (Runnable check : tagChecks) {
            check.run();
        }
        keys.addAll(flags.keySet());
        keys.addAll(assessments.keySet());
    }

    /**
     * Puts how long the model took into {@code time-receiver}, if the tag has one: whole milliseconds, the call alone,
     * written whether the answer was usable or not.
     */
    protected void writeTime(TagElement element, long ms) {
        if (element.hasAttribute("time-receiver")) {
            tagContext.symbols().set(element.attribute("time-receiver"), (int) Math.min(Integer.MAX_VALUE, ms));
        }
    }

    /**
     * Asks the model (the request of {@link #buildChatRequest}), and writes its answer if it is valid
     * ({@link #updateSymbols}). A failed request writes nothing (logged); one that failed because the endpoint is down
     * counts against the circuit breaker, a missing model makes the model {@code NOT_FOUND}. With {@code debug-info}
     * on a dev server, the time and the raw answer are logged and put into {@code debug-receiver}, whatever failed.
     */
    protected void queryChatAndProcessResult(TagElement element) {
        boolean debug = isDebugOn(element);
        ServerWideConfig breaker = new ServerWideConfig(tagContext.pluginProps());
        long begin = System.currentTimeMillis();
        long end = -1;
        String raw = null;
        Exception failure = null;
        try {
            if (debug) {
                logger.info(request.toString());
            }
            ChatResponse response;
            try {
                response = chatModel.chat(request);
            } catch (RuntimeException e) {
                end = System.currentTimeMillis();
                failure = e;
                if (Failures.isEndpointDown(e)) breaker.reportFailed(endpoint);
                if (Failures.isModelNotFound(e)) {
                    Utilities.putModelAttribute(tagContext, modelId, Constants.STATUS_ATTR,
                            ModelStatus.NOT_FOUND.name());
                }
                logger.warning("`" + element.name() + "`: the model failed, nothing written: " + e);
                return;
            }
            end = System.currentTimeMillis();
            breaker.reportAlive(endpoint);
            raw = response.aiMessage().text();
            // outside the request's try: a receiver the story refuses is the story's error, not the model's
            updateSymbols(raw);
        } finally {
            long ms = (end < 0 ? System.currentTimeMillis() : end) - begin;
            writeTime(element, ms);
            if (debug) {
                String debugText = ms + " ms: " + (raw != null ? raw : "(no answer)")
                        + (failure != null ? " (failed: " + failure + ")" : "");
                logger.info("`" + element.name() + "`: " + debugText);
                if (element.hasAttribute("debug-receiver")) {
                    tagContext.symbols().set(element.attribute("debug-receiver"), debugText);
                }
            }
        }
    }
}
