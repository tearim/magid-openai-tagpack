package tagpacks.magid.openai.pack;

import com.zarterstein.magid.api.tags.MagidAttribute;
import com.zarterstein.magid.api.tags.MagidTag;
import com.zarterstein.magid.api.tags.MagidXmlTag;
import com.zarterstein.magid.api.tags.SemanticType;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagProcessorResult;

import java.util.Map;
import java.util.logging.Logger;

import static com.zarterstein.magid.api.tags.AttributeRequired.YES;
import static com.zarterstein.magid.api.tags.AttributeType.URL;

/**
 * {@code <oai-reset-model-info url="…"/>}: forgets that an endpoint was taken for dead, so its next request is tried
 * at once instead of after {@code wait-till-revive-url-ms} ({@link ServerWideConfig}). The circuit breaker is the whole
 * Magid server's, so this counts for every session.
 * <pre>{@code
 * <action id="try-again">
 *     <oai-reset-model-info url="https://api.openai.com/v1"/>
 *     <oai-cfg provider="openai-prod" model="gpt-4o-mini" id="clerk"/>
 * </action>
 * }</pre>
 * <ul>
 *   <li>{@code url}: the endpoint, as its provider's {@code url} is written (a trailing {@code /} doesn't matter);
 *   without it, the tag logs a warning and does nothing.</li>
 * </ul>
 * It renews only what the pack knows about the endpoint: run the model's {@code <oai-cfg>} again after it, as
 * above, or the model keeps its old status. It runs in an action or {@code <on-entry>} and prints nothing.
 *
 * @author Mark-Marion Gondelman (Creator, Code)
 * @author Refactoring: Claude Code (human-supervised agentic refactoring: adapted from magid-ollama-pack)
 */
@MagidXmlTag(target = "reset-model-info", types = {SemanticType.DYNAMIC_GENERATOR})
@MagidAttribute(name = "url", required = YES, type = URL,
                description = "The endpoint whose dead or alive state the pack forgets")
public class ResetModelInfoTag extends MagidTag {
    private static final Logger logger = Logger.getLogger(ResetModelInfoTag.class.getName());

    /**
     * Forgets the dead or alive state of the endpoint named by {@code url}.
     *
     * @return no text
     */
    @Override
    public Map<String, String> process(TagElement element, String context) {
        String url = getAttributeAsString("url").strip();
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        if (url.isEmpty()) {
            logger.warning("<" + element.name() + ">: the attribute `url` is empty. Nothing is done.");
        } else {
            new ServerWideConfig(tagContext.pluginProps()).revive(url);
        }
        return TagProcessorResult.emptyMapWithTextField();
    }

    @Override
    public boolean newLine() {
        return false;
    }

    @Override
    public boolean zeroLength() {
        return true;
    }
}
