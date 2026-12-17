package tagpacks.magid.openai.pack;

import com.zarterstein.magid.api.tags.BadTagAttributeException;
import com.zarterstein.magid.api.tags.MagidTag;
import com.zarterstein.magid.api.tags.TagContext;
import com.zarterstein.magid.api.tags.TagElement;
import tagpacks.magid.openai.pack.utilities.ApiKey;
import tagpacks.magid.openai.pack.utilities.Utilities;

import java.net.URI;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.logging.Logger;

/**
 * An endpoint, as {@code <oai-provider>} declares it (or {@code <oai-config>} inline): where requests go, with which
 * key, how long they may take and how often a failed one is sent again. Several models may share one provider.
 * <p>
 * <b>How requests are addressed</b> ({@link #baseUrl}, {@link #queryParams}, {@link #modelName}): requests go to
 * {@code <base URL>/chat/completions}.
 * </p>
 * <ul>
 *   <li>{@code openai}, {@code local}, {@code generic}: the base URL is the {@code url} as written
 *   ({@code https://api.openai.com/v1} for {@code openai} without one), and the model is sent by its name.</li>
 *   <li>{@code azure}, {@code microsoft-foundry}, without {@code api-version}: Azure's v1 API. A {@code url} without
 *   a path gets {@code /openai/v1} ({@code https://my-res.openai.azure.com} → {@code …/openai/v1}); a {@code url} with
 *   a path is taken as written. The model is sent by its deployment's name ({@code deployment}, else {@code model}).</li>
 *   <li>{@code azure}, {@code microsoft-foundry}, with {@code api-version}: Azure's dated API,
 *   {@code <url>/openai/deployments/<deployment>} with {@code ?api-version=<version>}.</li>
 * </ul>
 * <p>
 * <b>Problems.</b> A provider whose {@code url} is missing (for any type but {@code openai}) or isn't an http(s)
 * address is kept with its {@link #problem}: the models configured on it get the status
 * {@link Constants.ModelStatus#ERROR}. An unknown {@code type} is the author's error and stops the story at once, and
 * so does every problem with the API key ({@link ApiKey#resolve}), before anything is sent.
 * </p>
 *
 * @param id         the provider's id; empty for an inline provider of an {@code <oai-config>}
 * @param type       what the endpoint is
 * @param url        the endpoint's URL as written, without a trailing {@code /}; the circuit breaker knows the
 *                   endpoint by it ({@link ServerWideConfig}); empty if it is missing
 * @param problem    why the provider can't work, for the log and the author; {@code null} if it can
 * @param key        the API key; {@code null} for none
 * @param apiVersion Azure's dated API version; empty for the v1 API
 * @param deployment the Azure deployment's name; empty to use the model's name
 * @param timeout    how long one request may take
 * @param maxRetries how often a failed request (not a stream) is sent again
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (human-supervised agentic implementation)
 */
public record Provider(String id, ProviderType type, String url, String problem, ApiKey.ApiKeyRecord key,
                       String apiVersion, String deployment, Duration timeout, int maxRetries) {

    private static final Logger logger = Logger.getLogger(Provider.class.getName());

    /** The URL of a provider of type {@code openai} without a {@code url}. */
    public static final String OPENAI_URL = "https://api.openai.com/v1";

    /** The attributes that describe an endpoint: on an {@code <oai-provider>}, or inline on an {@code <oai-config>}. */
    public static final String[] ENDPOINT_ATTRIBUTES = {"url", "type", "api-key", "api-version", "timeout", "max-retries"};

    /**
     * Reads a provider from a tag's (evaluated) attributes: {@code type}, {@code url}, {@code api-key},
     * {@code api-version}, {@code deployment}, {@code timeout}, {@code max-retries}.
     *
     * @param tag     the tag, bound to the element: it evaluates the attributes
     * @param ctx     the tag's context: the pack's settings and defaults
     * @param element the element, for errors
     * @param id      the provider's id; empty for an inline one
     * @return the provider, with a {@link #problem} if its URL is unusable
     * @throws BadTagAttributeException if {@code type} is none of the types
     * @throws com.zarterstein.magid.api.tags.TagException for a problem with the API key ({@link ApiKey#resolve})
     */
    public static Provider read(MagidTag tag, TagContext ctx, TagElement element, String id) {
        ProviderType type = ProviderType.parse(tag.getAttributeAsString("type"));
        if (type == null) {
            throw new BadTagAttributeException(element, "type", "it must be one of: " + ProviderType.names());
        }
        String url = stripSlash(tag.getAttributeAsString("url").strip());
        String problem = null;
        if (url.isEmpty()) {
            if (type == ProviderType.OPENAI) {
                url = OPENAI_URL;
            } else {
                problem = "`url` is required for the type `" + type.xmlName() + "`";
            }
        } else if (ApiKey.hostOf(url) == null) {
            problem = "`url` must be an http or https address with a host, e.g. https://api.openai.com/v1";
        }
        ApiKey.ApiKeyRecord key = null;
        if (element.hasAttribute("api-key") && problem == null) {
            key = ApiKey.resolve(ctx, element, url);
        }
        String apiVersion = tag.getAttributeAsString("api-version").strip();
        if (!apiVersion.isEmpty() && !type.isAzure()) {
            logger.warning("<" + element.name() + ">: `api-version` is for the types azure and microsoft-foundry; "
                    + "ignored for `" + type.xmlName() + "`.");
            apiVersion = "";
        }
        return new Provider(id, type, url, problem, key, apiVersion,
                tag.getAttributeAsString("deployment").strip(),
                timeout(tag.getAttributeAsString("timeout"), ctx, element),
                maxRetries(tag.getAttributeAsString("max-retries"), ctx, element));
    }

    /** @return whether models on this provider can work: it has no {@link #problem} */
    public boolean usable() {
        return problem == null;
    }

    /**
     * The deployment a model on this provider uses: the configuration's, else the provider's, else the model's name.
     *
     * @param model            the model's name ({@code <oai-config model>})
     * @param configDeployment the configuration's {@code deployment}; empty if it has none
     */
    public String deploymentFor(String model, String configDeployment) {
        if (!configDeployment.isEmpty()) return configDeployment;
        return deployment.isEmpty() ? model : deployment;
    }

    /**
     * The model's name in the requests: the deployment's for an Azure endpoint, the model's otherwise.
     *
     * @param model            the model's name ({@code <oai-config model>})
     * @param configDeployment the configuration's {@code deployment}; empty if it has none
     */
    public String modelName(String model, String configDeployment) {
        return type.isAzure() ? deploymentFor(model, configDeployment) : model;
    }

    /**
     * The base URL of a model's requests (they go to {@code <base URL>/chat/completions}).
     *
     * @param model            the model's name ({@code <oai-config model>})
     * @param configDeployment the configuration's {@code deployment}; empty if it has none
     */
    public String baseUrl(String model, String configDeployment) {
        if (!type.isAzure()) return url;
        if (!apiVersion.isEmpty()) return url + "/openai/deployments/" + deploymentFor(model, configDeployment);
        String path = URI.create(url).getRawPath();
        return path == null || path.isEmpty() ? url + "/openai/v1" : url;
    }

    /** @return {@code api-version=<version>} for Azure's dated API; none otherwise */
    public Map<String, String> queryParams() {
        return apiVersion.isEmpty() ? Map.of() : Map.of("api-version", apiVersion);
    }

    /** @return the header that carries the key: {@code api-key} for Azure, {@code Authorization: Bearer} otherwise; none without a key */
    public Map<String, String> headers() {
        if (key == null) return Map.of();
        return type.isAzure() ? Map.of("api-key", key.secret()) : Map.of("Authorization", "Bearer " + key.secret());
    }

    /** Without the key: a record's default text would print it. */
    @Override
    public String toString() {
        return "Provider[id=" + id + ", type=" + type.xmlName() + ", url=" + url
                + (key == null ? "" : ", key for " + key.host()) + (problem == null ? "" : ", problem=" + problem) + "]";
    }

    private static String stripSlash(String url) {
        String u = url;
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    /** {@code timeout}, else the pack's setting; a value that can't be read is logged and the default used. */
    private static Duration timeout(String text, TagContext ctx, TagElement element) {
        Duration fallback = Duration.ofMillis(Utilities.defaultTimeout(ctx));
        if (text.isBlank()) return fallback;
        try {
            Duration timeout = Utilities.parseDuration(text);
            if (!timeout.isNegative() && !timeout.isZero()) return timeout;
        } catch (NumberFormatException | DateTimeParseException _) {
            // logged below
        }
        logger.warning("<" + element.name() + ">: `timeout` must be a duration such as 30s, 500ms, 1m or PT30S, not `"
                + text + "`; using " + fallback.toMillis() + " ms.");
        return fallback;
    }

    /** {@code max-retries}, else the pack's setting; a value that isn't a whole number from 0 is logged and the default used. */
    private static int maxRetries(String text, TagContext ctx, TagElement element) {
        int fallback = Utilities.defaultMaxRetries(ctx);
        if (text.isBlank()) return fallback;
        try {
            int retries = Integer.parseInt(text.strip());
            if (retries >= 0) return retries;
        } catch (NumberFormatException _) {
            // logged below
        }
        logger.warning("<" + element.name() + ">: `max-retries` must be a whole number from 0, not `" + text
                + "`; using " + fallback + ".");
        return fallback;
    }
}
