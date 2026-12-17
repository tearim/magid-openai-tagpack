package tagpacks.magid.openai.pack.utilities;

import com.zarterstein.magid.api.tags.BadTagAttributeException;
import com.zarterstein.magid.api.tags.ObjectStash;
import com.zarterstein.magid.api.tags.TagContext;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagException;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import tagpacks.magid.openai.pack.Constants;

import java.time.Duration;
import java.util.Locale;

/**
 * Static functions the pack's tags share.
 * <ul>
 *   <li>store and find models: {@link #putModel}, {@link #getModel}, and the same for a model's streaming twin;</li>
 *   <li>store and read a model's settings, such as its status: {@link #putModelAttribute},
 *   {@link #getModelAttribute}, {@link #requireModelStatus};</li>
 *   <li>read the pack's defaults and an author's values: {@link #defaultTimeout}, {@link #defaultMaxRetries},
 *   {@link #parseDuration}, {@link #parseTemperature}.</li>
 * </ul>
 * <p>
 * <b>Where models live.</b> {@code <oai-config>} keeps a model in the session's stash ({@code stash-in="story"}, the
 * default) or in the caller's ({@code stash-in="caller"}); its settings always live in the session's, because the
 * caller's stash follows the user into other stories, and what one story finds out about a model mustn't change
 * another.
 * </p>
 *
 * @author Mark-Marion Gondelman (Creator, Code)
 * @author Refactoring: Claude Code (human-supervised agentic refactoring: adapted from magid-ollama-pack)
 * @author JavaDocs: Claude Code (Model: claude-opus-5-5)
 */
public final class Utilities {

    private Utilities() {}

    // ─── the pack's defaults ────────────────────────────────────────────────

    /**
     * The retries of a provider without a {@code max-retries}: the pack's setting
     * {@value Constants#CFGK_QUERY_MAX_RETRIES}.
     *
     * @param ctx the tag's context (the pack's settings)
     * @return the setting; {@value Constants#DEFAULT_QUERY_MAX_RETRIES} if it isn't set or isn't a whole number from 0
     */
    public static int defaultMaxRetries(TagContext ctx) {
        try {
            int retries = Integer.parseInt(ctx.pluginProps().get(Constants.CFGK_QUERY_MAX_RETRIES).strip());
            return retries >= 0 ? retries : Constants.DEFAULT_QUERY_MAX_RETRIES;
        } catch (NumberFormatException _) {
            return Constants.DEFAULT_QUERY_MAX_RETRIES;
        }
    }

    /**
     * The timeout of a provider without a readable {@code timeout}: the pack's setting
     * {@value Constants#CFGK_QUERY_TIMEOUT}, how long one request may take.
     *
     * @param ctx the tag's context (the pack's settings)
     * @return the setting in milliseconds; {@value Constants#DEFAULT_QUERY_TIMEOUT_MS} if it isn't set, isn't a whole
     *         number or isn't above 0
     */
    public static long defaultTimeout(TagContext ctx) {
        try {
            long timeout = Long.parseLong(ctx.pluginProps().get(Constants.CFGK_QUERY_TIMEOUT).strip());
            return timeout > 0 ? timeout : Constants.DEFAULT_QUERY_TIMEOUT_MS;
        } catch (NumberFormatException _) {
            return Constants.DEFAULT_QUERY_TIMEOUT_MS;
        }
    }

    // ─── personas ───────────────────────────────────────────────────────────

    /**
     * The rule of a persona, as {@code <oai-persona>} (or the Ollama pack's {@code <olla-persona>}) defined it.
     *
     * @param ctx       the tag's context
     * @param personaId the persona's id, e.g. {@code butler}
     * @return the rule, read from the reference {@code ^ai-persona/<id>}; {@code ""} if it isn't defined
     */
    public static String getPersonaRule(TagContext ctx, String personaId) {
        return ctx.symbols().getString(Constants.PERSONA_PREFIX + personaId);
    }

    // ─── where a model lives ────────────────────────────────────────────────

    /**
     * Reads a {@code stash-in} attribute.
     *
     * @param stashIn {@code story} (or empty) or {@code caller}, with or without the colon, in any case
     * @return {@link Constants#STORY_STASH} or {@link Constants#CALLER_STASH}; {@code null} for anything else
     */
    public static String stashPrefix(String stashIn) {
        String value = stashIn == null ? "" : stashIn.strip().toLowerCase(Locale.ROOT);
        if (value.endsWith(":")) value = value.substring(0, value.length() - 1);
        return switch (value) {
            case "", "story" -> Constants.STORY_STASH;
            case "caller" -> Constants.CALLER_STASH;
            default -> null;
        };
    }

    /**
     * Whether a model id names its place: {@code caller:gpt}, {@code story:gpt}.
     *
     * @param modelId a model id; may be {@code null}
     * @return whether it starts with {@link Constants#CALLER_STASH} or {@link Constants#STORY_STASH}
     */
    public static boolean hasStashPrefix(String modelId) {
        return modelId != null
                && (modelId.startsWith(Constants.CALLER_STASH) || modelId.startsWith(Constants.STORY_STASH));
    }

    /** The stash a prefix names: the caller's for {@link Constants#CALLER_STASH}, the session's for anything else. */
    private static ObjectStash stashFor(TagContext ctx, String prefix) {
        return Constants.CALLER_STASH.equals(prefix) ? ctx.caller().stash() : ctx.stash();
    }

    /**
     * The stash a model is in: the one its prefix names; without a prefix, the session's if it has the model, else the
     * caller's if it has it; {@code null} if neither has it.
     */
    private static ObjectStash stashOf(TagContext ctx, String modelId) {
        if (modelId != null && modelId.startsWith(Constants.CALLER_STASH)) return ctx.caller().stash();
        if (modelId != null && modelId.startsWith(Constants.STORY_STASH)) return ctx.stash();
        String key = modelKey(modelId);
        if (ctx.stash().getIfClass(key, ChatModel.class) != null) return ctx.stash();
        ObjectStash caller = ctx.caller().stash();
        return caller.getIfClass(key, ChatModel.class) != null ? caller : null;
    }

    // ─── storing ────────────────────────────────────────────────────────────

    /**
     * Keeps a chat model.
     *
     * @param ctx     the tag's context
     * @param prefix  where: {@link Constants#STORY_STASH} or {@link Constants#CALLER_STASH}
     * @param modelId the model's id, without a prefix; {@code null} or empty for the default model
     * @param model   the model
     */
    public static void putModel(TagContext ctx, String prefix, String modelId, ChatModel model) {
        stashFor(ctx, prefix).put(modelKey(modelId), model);
    }

    /**
     * Keeps a model's streaming twin (the same endpoint and model, for {@code <oai-reply>} to stream with), next to
     * the model.
     *
     * @param ctx     the tag's context
     * @param prefix  where: the model's place
     * @param modelId the model's id, without a prefix; {@code null} or empty for the default model
     * @param model   the streaming model
     */
    public static void putStreamingModel(TagContext ctx, String prefix, String modelId, StreamingChatModel model) {
        stashFor(ctx, prefix).put(streamingKey(modelId), model);
    }

    /**
     * Forgets a model and its streaming twin in both stashes, e.g. before a configuration that builds none.
     *
     * @param ctx     the tag's context
     * @param modelId the model's id, without a prefix; {@code null} or empty for the default model
     */
    public static void removeModel(TagContext ctx, String modelId) {
        for (ObjectStash stash : new ObjectStash[]{ctx.stash(), ctx.caller().stash()}) {
            stash.remove(modelKey(modelId));
            stash.remove(streamingKey(modelId));
        }
    }

    /**
     * Keeps a setting of a model, always in the session's stash, wherever the model is.
     *
     * @param ctx       the tag's context
     * @param modelId   the model's id; a prefix is dropped; {@code null} or empty for the default model
     * @param attribute the setting, e.g. {@link Constants#STATUS_ATTR}, {@link Constants#GUIDELINE_ATTR}
     * @param value     its value
     */
    public static void putModelAttribute(TagContext ctx, String modelId, String attribute, String value) {
        ObjectStash stash = ctx.stash();
        if (stash == null) return;
        stash.put(settingKey(shortId(modelId), attribute), value);
    }

    // ─── finding ────────────────────────────────────────────────────────────

    /**
     * Finds a chat model.
     *
     * @param ctx     the tag's context
     * @param modelId a model id: {@code gpt}, {@code caller:gpt}, {@code story:gpt}; {@code null} or empty for the
     *                default model
     * @return the model; {@code null} if there is none
     */
    public static ChatModel getModel(TagContext ctx, String modelId) {
        ObjectStash stash = stashOf(ctx, modelId);
        return stash == null ? null : stash.getIfClass(modelKey(shortId(modelId)), ChatModel.class);
    }

    /**
     * Finds a model's streaming twin.
     *
     * @param ctx     the tag's context
     * @param modelId a model id, as for {@link #getModel}
     * @return the twin, read from where the model is; {@code null} if there is none
     */
    public static StreamingChatModel getStreamingModel(TagContext ctx, String modelId) {
        ObjectStash stash = stashOf(ctx, modelId);
        return stash == null ? null : stash.getIfClass(streamingKey(shortId(modelId)), StreamingChatModel.class);
    }

    /**
     * Reads a setting of a model.
     *
     * @param ctx       the tag's context
     * @param modelId   a model id, as for {@link #getModel}; a prefix doesn't matter
     * @param attribute the setting, e.g. {@link Constants#GUIDELINE_ATTR}
     * @return the setting, from the session's stash; {@code ""} if it isn't set (no {@code <oai-config>} with this id
     *         has run in this session)
     */
    public static String getModelAttribute(TagContext ctx, String modelId, String attribute) {
        ObjectStash stash = ctx.stash();
        if (stash == null) return "";
        String value = stash.getIfClass(settingKey(shortId(modelId), attribute), String.class);
        return value == null ? "" : value;
    }

    /**
     * The status of a configured model ({@link Constants#STATUS_ATTR}), for a tag about to ask it.
     *
     * @param ctx     the tag's context
     * @param element the tag's element, for the error
     * @param modelId a model id, as for {@link #getModel}
     * @return the model's status, as {@code <oai-config>} left it
     * @throws TagException if no model is configured with this id ({@link #noModelConfigured})
     */
    public static Constants.ModelStatus requireModelStatus(TagContext ctx, TagElement element, String modelId) {
        try {
            return Constants.ModelStatus.valueOf(getModelAttribute(ctx, modelId, Constants.STATUS_ATTR));
        } catch (IllegalArgumentException e) {
            throw noModelConfigured(element, modelId);
        }
    }

    /**
     * The error for a tag whose model isn't configured: no status, or no model where {@code <oai-config>} keeps it
     * (e.g. a model in the caller's stash, configured in another session).
     *
     * @param element the tag's element
     * @param modelId the tag's {@code model-id}; empty for the default model
     * @return a {@link BadTagAttributeException} on {@code model-id} if the tag has one; a {@link TagException}
     *         otherwise
     */
    public static TagException noModelConfigured(TagElement element, String modelId) {
        return element.hasAttribute("model-id")
                ? new BadTagAttributeException(element, "model-id",
                        "no model is configured with this id; configure it with <oai-config id=\"" + modelId + "\" …>")
                : new TagException("`" + element.name() + "`: no model is configured. Configure one with `<oai-config>`.",
                        element);
    }

    // ─── keys ───────────────────────────────────────────────────────────────

    /**
     * A model id without its place.
     *
     * @param modelId a model id, e.g. {@code caller:gpt}; may be {@code null}
     * @return the id without its prefix, e.g. {@code gpt}; {@code ""} for {@code null}
     */
    public static String shortId(String modelId) {
        if (modelId == null) return "";
        if (modelId.startsWith(Constants.CALLER_STASH)) return modelId.substring(Constants.CALLER_STASH.length());
        if (modelId.startsWith(Constants.STORY_STASH)) return modelId.substring(Constants.STORY_STASH.length());
        return modelId;
    }

    /**
     * The stash key of a model.
     *
     * @param modelId a model's id, without a prefix; {@code null} or empty for the default model
     * @return {@code magid-openai-pack/model}, or {@code magid-openai-pack/model/<id>}
     */
    public static String modelKey(String modelId) {
        return modelId == null || modelId.isEmpty() ? Constants.MODEL_PREFIX : Constants.MODEL_PREFIX + "/" + modelId;
    }

    /**
     * The stash key of a model's streaming twin.
     *
     * @param modelId a model's id, without a prefix; {@code null} or empty for the default model
     * @return {@code magid-openai-pack/model/<id>:streaming}
     */
    public static String streamingKey(String modelId) {
        return settingKey(modelId, Constants.STREAMING);
    }

    /**
     * The stash key of a model's setting. {@code streaming} is no name for a setting: the streaming twin lives there.
     *
     * @param modelId   a model's id, without a prefix; {@code null} or empty for the default model
     * @param attribute the setting, e.g. {@code status}
     * @return {@code magid-openai-pack/model/<id>:<attribute>}
     */
    public static String settingKey(String modelId, String attribute) {
        return modelKey(modelId) + Constants.MODEL_SETTING_SEPARATOR + attribute;
    }

    // ─── an author's values ─────────────────────────────────────────────────

    /**
     * Reads a duration as authors write it ({@code timeout="…"}).
     * <ul>
     *   <li>{@code 2s}, {@code 1.5s}: seconds, fractions allowed;</li>
     *   <li>{@code 500ms}: milliseconds;</li>
     *   <li>{@code 1m}, {@code 0.5m}: minutes, fractions allowed;</li>
     *   <li>{@code 1500}: a bare number is milliseconds;</li>
     *   <li>{@code PT2S}, {@code PT1M30S}: ISO-8601 ({@link Duration#parse}).</li>
     * </ul>
     * Case and surrounding spaces don't matter ({@code " 2 S "} is two seconds).
     *
     * @param text the value, not {@code null}
     * @return the duration
     * @throws NumberFormatException                   if the text is none of these forms ({@code soon}, {@code 2h},
     *                                                 {@code ""})
     * @throws java.time.format.DateTimeParseException if it starts with {@code PT} but isn't ISO-8601
     */
    public static Duration parseDuration(String text) {
        String t = text.strip().toLowerCase(Locale.ROOT);
        if (t.startsWith("pt")) return Duration.parse(t.toUpperCase(Locale.ROOT));
        if (t.endsWith("ms")) return Duration.ofMillis(Long.parseLong(t.substring(0, t.length() - 2).strip()));
        if (t.endsWith("s")) return Duration.ofMillis(Math.round(Double.parseDouble(t.substring(0, t.length() - 1).strip()) * 1000));
        if (t.endsWith("m")) return Duration.ofSeconds(Math.round(Double.parseDouble(t.substring(0, t.length() - 1).strip()) * 60));
        return Duration.ofMillis(Long.parseLong(t));
    }

    /**
     * Reads a temperature as authors write it: a number from 0 up, e.g. {@code 0}, {@code 0.4}, {@code 1}. The upper
     * limit is the endpoint's (2 for OpenAI): a value above it is refused by the endpoint, not here.
     *
     * @param text the attribute's value; empty if the attribute is missing
     * @return the temperature; {@code null} if the text is empty or not such a number ({@code warm}, {@code -1},
     *         {@code NaN}): the caller then sets none, and tells the two apart by the text
     */
    public static Double parseTemperature(String text) {
        try {
            double temperature = Double.parseDouble(text.strip());
            return Double.isFinite(temperature) && temperature >= 0 ? temperature : null;
        } catch (NumberFormatException _) {
            return null;
        }
    }
}
