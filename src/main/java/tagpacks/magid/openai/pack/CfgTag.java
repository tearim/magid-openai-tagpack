package tagpacks.magid.openai.pack;

import com.zarterstein.magid.api.tags.BadTagAttributeException;
import com.zarterstein.magid.api.tags.MagidAttribute;
import com.zarterstein.magid.api.tags.MagidTag;
import com.zarterstein.magid.api.tags.MagidXmlTag;
import com.zarterstein.magid.api.tags.MissingTagAttributeException;
import com.zarterstein.magid.api.tags.SemanticType;
import com.zarterstein.magid.api.tags.StoryNames;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagException;
import com.zarterstein.magid.api.tags.TagProcessorResult;
import dev.langchain4j.http.client.jdk.JdkHttpClient;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import tagpacks.magid.openai.pack.Constants.ModelStatus;
import tagpacks.magid.openai.pack.utilities.Utilities;

import java.util.Map;
import java.util.logging.Logger;

import static com.zarterstein.magid.api.tags.AttributeRequired.SOMETIMES;
import static com.zarterstein.magid.api.tags.AttributeRequired.YES;
import static com.zarterstein.magid.api.tags.AttributeType.DECIMAL;
import static com.zarterstein.magid.api.tags.AttributeType.DURATION;
import static com.zarterstein.magid.api.tags.AttributeType.INTEGER;
import static com.zarterstein.magid.api.tags.AttributeType.ONE_OF;
import static com.zarterstein.magid.api.tags.AttributeType.SWITCH;
import static com.zarterstein.magid.api.tags.AttributeType.URL;
import static com.zarterstein.magid.api.tags.AttributeUse.DEFINES;
import static com.zarterstein.magid.api.tags.AttributeUse.WRITES;

/**
 * {@code <oai-cfg model="…" [provider="…"] [id="…"] [deployment="…"] [guideline="…"] [temperature="…"]
 * [reasoning-effort="…"] [stash-in="story|caller"] [required="yes|no"] [receiver="…"]/>}: configures a model on an endpoint and keeps it
 * (a chat model and its streaming twin) where the other tags find it ({@link Utilities}).
 * <pre>{@code
 * <oai-provider id="openai-prod" api-key="openai-main"/>
 * <oai-cfg provider="openai-prod" model="gpt-4o-mini" id="clerk" guideline="Do not use markdown."/>
 *
 * <!-- the same without a provider: the endpoint inline -->
 * <oai-cfg url="https://api.groq.com/openai/v1" type="generic" api-key="groq-key" model="llama-3.1-8b-instant"/>
 * }</pre>
 * <ul>
 *   <li>{@code model}: the model's name at the endpoint, e.g. {@code gpt-4o-mini} (required);</li>
 *   <li>{@code provider}: the id of an {@code <oai-provider>} that ran before. Without it, the endpoint is described
 *   inline by the provider's own attributes ({@code url}, {@code type}, {@code api-key}, {@code api-version},
 *   {@code timeout}, {@code max-retries}: {@link ProviderTag}); with it, those attributes belong on the provider and
 *   stop the story here;</li>
 *   <li>{@code id}: a name for this configuration, which the other tags pick with {@code model-id="…"}; without it,
 *   the default model;</li>
 *   <li>{@code deployment}: Azure only: the deployment's name; it wins over the provider's; without either, the
 *   model's name;</li>
 *   <li>{@code guideline}: what every request to this model is told first, before the persona;</li>
 *   <li>{@code temperature}: how freely the model words its replies, a number from 0 up (0 to 2 for most endpoints);
 *   without it, the endpoint's default. A value that isn't such a number is logged and ignored;</li>
 *   <li>{@code reasoning-effort}: how much a reasoning ("thinking") model reasons before it answers, sent as the
 *   request's {@code reasoning_effort} as written: OpenAI takes {@code minimal}, {@code low}, {@code medium},
 *   {@code high} (newer models also {@code none}); Ollama's {@code /v1} takes {@code none} to switch thinking off,
 *   which can make a small local model answer in a second instead of half a minute. Without it, the endpoint's
 *   default. A model that doesn't reason may refuse the parameter (the request fails and shows its fallback);</li>
 *   <li>{@code stash-in}: {@code story} (the default: the session's stash) or {@code caller} (the caller's stash: it
 *   follows the user from session to session; it still needs this tag in every new session, for its status);</li>
 *   <li>{@code required}: on (Magid's yes/no rule) for a story that can't run without this model: a status other than
 *   {@link ModelStatus#OK_STREAMING} stops the story with the reason;</li>
 *   <li>{@code receiver}: a symbol that gets the model's status, a {@link ModelStatus} name.</li>
 * </ul>
 * <p>
 * <b>Is the model there?</b> An OpenAI-compatible endpoint can't be asked whether it has a model without spending a
 * request, so the tag doesn't ask. It sets
 * </p>
 * <ul>
 *   <li>{@link ModelStatus#ERROR} if the provider can't work (no usable {@code url}; logged);</li>
 *   <li>{@link ModelStatus#NOT_FOUND} if the endpoint is taken for dead after failed requests
 *   ({@link ServerWideConfig});</li>
 *   <li>{@link ModelStatus#OK_STREAMING} otherwise. A model the endpoint doesn't have is found by the first request,
 *   which fails and shows its fallback.</li>
 * </ul>
 * <p>
 * The status, guideline, model name and endpoint (its URL and type) are kept in the session's stash whatever {@code stash-in} says. A
 * configuration that runs again with the same id replaces the models; one that ends with a status other than
 * {@link ModelStatus#OK_STREAMING} removes them. It runs in an action or {@code <on-entry>} and prints nothing.
 * </p>
 *
 * @author Mark-Marion Gondelman (Creator, Code)
 * @author Refactoring: Claude Code (human-supervised agentic refactoring: adapted from magid-ollama-pack for
 *         OpenAI-compatible endpoints and providers)
 */
@MagidXmlTag(target = "cfg", types = {SemanticType.DYNAMIC_GENERATOR})
@MagidAttribute(name = "model", required = YES, description = "The model's name at the endpoint, e.g. gpt-4o-mini")
@MagidAttribute(name = "provider", refersTo = "provider",
                description = "The id of an <oai-provider>; without it, the endpoint is described on this tag")
@MagidAttribute(name = "id", refersTo = "model", use = DEFINES,
                description = "The name other tags use for this model; without it, the default model")
@MagidAttribute(name = "deployment", description = "Azure only: the deployment's name; without it, the provider's")
@MagidAttribute(name = "guideline", description = "What every request to this model is told first")
@MagidAttribute(name = "temperature", type = DECIMAL,
                description = "How freely the model words its replies, from 0 up; without it, the endpoint's default")
@MagidAttribute(name = "reasoning-effort",
                description = "How much a reasoning model thinks before it answers, e.g. low, high or none")
@MagidAttribute(name = "stash-in", type = ONE_OF, values = {"story", "caller"}, defaultValue = "story",
                description = "Keep the model for this story, or for the player from session to session")
@MagidAttribute(name = "required", type = SWITCH, defaultValue = "no",
                description = "Stop the story if the model can't be used")
@MagidAttribute(name = "receiver", refersTo = StoryNames.SYMBOL, use = WRITES, evaluated = false,
                description = "A symbol that gets the model's status, e.g. OK_STREAMING or ERROR")
@MagidAttribute(name = "type", type = ONE_OF, values = {"openai", "azure", "microsoft-foundry", "local", "generic"},
                defaultValue = "openai", description = "Without provider: what kind of endpoint it is")
@MagidAttribute(name = "url", required = SOMETIMES, type = URL,
                description = "Without provider: the endpoint's address; needed for every type but openai")
@MagidAttribute(name = "api-key", refersTo = StoryNames.SETTING,
                description = "Without provider: the name of the server's setting that holds the key, never the key")
@MagidAttribute(name = "api-version", description = "Without provider, Azure only: the dated API, e.g. 2024-10-21")
@MagidAttribute(name = "timeout", type = DURATION,
                description = "Without provider: how long one request may take, e.g. 30s, 500ms or 1m")
@MagidAttribute(name = "max-retries", type = INTEGER,
                description = "Without provider: how often a failed request is sent again")
public class CfgTag extends MagidTag {
    private static final Logger logger = Logger.getLogger(CfgTag.class.getName());

    /**
     * Finds or reads the endpoint, sets the model's status, and builds the model and its streaming twin when the
     * status allows.
     *
     * @return no text
     * @throws MissingTagAttributeException if {@code model} is missing
     * @throws BadTagAttributeException     for an unknown {@code provider}, endpoint attributes next to
     *                                      {@code provider}, a {@code stash-in} other than {@code story} or
     *                                      {@code caller}, an {@code id} that starts with a place ({@code caller:},
     *                                      {@code story:}), or an unknown {@code type}
     * @throws TagException                 for a problem with the API key, or a {@code required} model that isn't
     *                                      usable
     */
    @Override
    public Map<String, String> process(TagElement element, String context) {
        String model = getAttributeAsString("model").strip();
        if (model.isEmpty()) {
            throw new MissingTagAttributeException(element, "model", "the model's name at the endpoint, e.g. gpt-4o-mini");
        }
        String where = Utilities.stashPrefix(getAttributeAsString("stash-in"));
        if (where == null) {
            throw new BadTagAttributeException(element, "stash-in", "if it is set, it must be `story` (the default) or `caller`");
        }
        String modelId = getAttributeAsString("id").strip();
        if (Utilities.hasStashPrefix(modelId)) {
            throw new BadTagAttributeException(element, "id", "say where the model lives with `stash-in`, not in its id");
        }
        Provider provider = provider(element);
        String deployment = getAttributeAsString("deployment").strip();
        String reasoningEffort = getAttributeAsString("reasoning-effort").strip();

        String temperatureText = getAttributeAsString(Constants.TEMPERATURE_ATTR);
        Double temperature = Utilities.parseTemperature(temperatureText);
        if (temperature == null && !temperatureText.isBlank()) {
            logger.warning("<" + element.name() + ">: `temperature` must be a number from 0 up, not `" + temperatureText
                    + "`; the endpoint's default is used.");
        }

        Utilities.removeModel(tagContext, modelId);
        ModelStatus status;
        if (!provider.usable()) {
            logger.warning("<" + element.name() + "> model `" + model + "`: " + provider.problem() + ".");
            status = ModelStatus.ERROR;
        } else if (!new ServerWideConfig(tagContext.pluginProps()).mayTry(provider.url())) {
            status = ModelStatus.NOT_FOUND;
        } else {
            build(provider, model, deployment, temperature, reasoningEffort.isEmpty() ? null : reasoningEffort, where,
                    modelId);
            status = ModelStatus.OK_STREAMING;
        }

        Utilities.putModelAttribute(tagContext, modelId, Constants.STATUS_ATTR, status.name());
        Utilities.putModelAttribute(tagContext, modelId, Constants.MODEL_NAME, model);
        Utilities.putModelAttribute(tagContext, modelId, Constants.ENDPOINT_URL, provider.url());
        Utilities.putModelAttribute(tagContext, modelId, Constants.ENDPOINT_TYPE, provider.type().xmlName());
        Utilities.putModelAttribute(tagContext, modelId, Constants.GUIDELINE_ATTR,
                getAttributeAsString(Constants.GUIDELINE_ATTR));

        if (status != ModelStatus.OK_STREAMING && tagContext.isEnabled(getAttributeAsString("required").strip())) {
            String why = status == ModelStatus.ERROR ? provider.problem()
                    : "the endpoint is taken for dead after failed requests";
            throw new TagException("`" + element.name() + "`: the story requires model `" + model + "` at `"
                    + provider.url() + "`, and it is " + status + ": " + why + ".", element);
        }
        if (element.hasAttribute("receiver")) {
            tagContext.symbols().set(element.attribute("receiver"), status.name());
        }
        return TagProcessorResult.emptyMapWithTextField();
    }

    /** The provider the tag names, or the one it describes inline. */
    private Provider provider(TagElement element) {
        if (!element.hasAttribute("provider")) {
            return Provider.read(this, tagContext, element, "");
        }
        for (String attribute : Provider.ENDPOINT_ATTRIBUTES) {
            if (element.hasAttribute(attribute)) {
                throw new BadTagAttributeException(element, "provider", "with a provider, `" + attribute
                        + "` belongs on the <oai-provider>; leave it out here, or describe the endpoint inline without `provider`");
            }
        }
        String id = getAttributeAsString("provider").strip();
        Provider provider = tagContext.stash().getIfClass(Constants.PROVIDER_PREFIX + id, Provider.class);
        if (provider == null) {
            throw new BadTagAttributeException(element, "provider", "no <oai-provider id=\"" + id
                    + "\"> has run in this session; declare it before the models that use it, e.g. in the opening scene's <on-entry>");
        }
        return provider;
    }

    /**
     * Builds the chat model and its streaming twin and keeps them. Each gets its own JDK HTTP client, named here: left
     * to itself, langchain4j looks its client up with the thread's context class loader, which on a Magid server is
     * not the pack's (it finds no client, or one of another loader's copy of langchain4j).
     */
    private void build(Provider provider, String model, String deployment, Double temperature, String reasoningEffort,
                       String where, String modelId) {
        String baseUrl = provider.baseUrl(model, deployment);
        String name = provider.modelName(model, deployment);
        Utilities.putModel(tagContext, where, modelId, OpenAiChatModel.builder()
                .httpClientBuilder(JdkHttpClient.builder())
                .baseUrl(baseUrl)
                .modelName(name)
                .customHeaders(provider.headers())
                .customQueryParams(provider.queryParams())
                .timeout(provider.timeout())
                .maxRetries(provider.maxRetries())
                .temperature(temperature)
                .reasoningEffort(reasoningEffort)
                .strictJsonSchema(provider.type().takesStrictSchema())
                .build());
        Utilities.putStreamingModel(tagContext, where, modelId, OpenAiStreamingChatModel.builder()
                .httpClientBuilder(JdkHttpClient.builder())
                .baseUrl(baseUrl)
                .modelName(name)
                .customHeaders(provider.headers())
                .customQueryParams(provider.queryParams())
                .timeout(provider.timeout())
                .temperature(temperature)
                .reasoningEffort(reasoningEffort)
                .build());
    }

    @Override
    public boolean newLine() {
        return false;
    }

    @Override
    public boolean zeroLength() {
        return false;
    }
}
