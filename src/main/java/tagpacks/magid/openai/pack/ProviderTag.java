package tagpacks.magid.openai.pack;

import com.zarterstein.magid.api.tags.MagidTag;
import com.zarterstein.magid.api.tags.MagidXmlTag;
import com.zarterstein.magid.api.tags.MissingTagAttributeException;
import com.zarterstein.magid.api.tags.SemanticType;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagProcessorResult;

import java.util.Map;
import java.util.logging.Logger;

/**
 * {@code <oai-provider id="…" [url="…"] [type="…"] [api-key="…"] [api-version="…"] [deployment="…"] [timeout="…"]
 * [max-retries="…"]/>}: declares an endpoint that {@code <oai-config provider="…">} models use.
 * <pre>{@code
 * <oai-provider id="openai-prod" api-key="openai-main" timeout="30s"/>
 * <oai-provider id="azure-east" type="azure" url="https://my-company.openai.azure.com" api-key="azure-main"/>
 * <oai-provider id="lm-studio" type="local" url="http://localhost:1234/v1"/>
 * <oai-provider id="groq" type="generic" url="https://api.groq.com/openai/v1" api-key="groq-key" timeout="10s"/>
 * }</pre>
 * <ul>
 *   <li>{@code id}: the name configurations use (required); a second provider with the same id replaces the first, for
 *   the configurations that run after it;</li>
 *   <li>{@code type}: {@code openai} (the default), {@code azure}, {@code microsoft-foundry}, {@code local},
 *   {@code generic} ({@link ProviderType});</li>
 *   <li>{@code url}: the endpoint; required for every type but {@code openai} ({@code https://api.openai.com/v1});
 *   how requests are addressed: {@link Provider};</li>
 *   <li>{@code api-key}: the <b>name</b> of the key in the pack's settings, never the key itself; leave it out for an
 *   endpoint without keys ({@link tagpacks.magid.openai.pack.utilities.ApiKey});</li>
 *   <li>{@code api-version}: Azure only: the dated API (e.g. {@code 2024-10-21}); without it, Azure's v1 API;</li>
 *   <li>{@code deployment}: Azure only: the deployment's name, for every model on this provider that names none;</li>
 *   <li>{@code timeout}: how long one request may take ({@code 30s}, {@code 500ms}, {@code 1m}, bare milliseconds,
 *   ISO-8601); without it, the pack's setting {@value Constants#CFGK_QUERY_TIMEOUT}, else 30 s;</li>
 *   <li>{@code max-retries}: how often a failed request is sent again (streams never are); without it, the pack's
 *   setting {@value Constants#CFGK_QUERY_MAX_RETRIES}, else 2.</li>
 * </ul>
 * <p>
 * A provider is kept in the session's stash, so it must run before the configurations that name it, e.g. in the
 * opening scene's {@code <on-entry>}. It is not saved with the story: put it where it runs again after a restore. A
 * provider with an unusable {@code url} is kept with its problem, logged here: its models get the status
 * {@link Constants.ModelStatus#ERROR}. It runs in an action or {@code <on-entry>} and prints nothing.
 * </p>
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (human-supervised agentic implementation)
 */
@MagidXmlTag(target = "provider", types = {SemanticType.DYNAMIC_GENERATOR})
public class ProviderTag extends MagidTag {
    private static final Logger logger = Logger.getLogger(ProviderTag.class.getName());

    /**
     * Reads the provider and keeps it as {@code magid-openai-pack/provider/<id>} in the session's stash.
     *
     * @return no text
     * @throws MissingTagAttributeException if {@code id} is missing
     * @throws com.zarterstein.magid.api.tags.BadTagAttributeException for an unknown {@code type}
     * @throws com.zarterstein.magid.api.tags.TagException for a problem with the API key
     */
    @Override
    public Map<String, String> process(TagElement element, String context) {
        String id = getAttributeAsString("id").strip();
        if (id.isEmpty()) {
            throw new MissingTagAttributeException(element, "id", "the provider's name, e.g. openai-prod");
        }
        Provider provider = Provider.read(this, tagContext, element, id);
        if (!provider.usable()) {
            logger.warning("<" + element.name() + " id=\"" + id + "\">: " + provider.problem()
                    + ". The models configured on it can't be asked.");
        }
        tagContext.stash().put(Constants.PROVIDER_PREFIX + id, provider);
        return TagProcessorResult.emptyMapWithTextField();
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
