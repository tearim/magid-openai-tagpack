package tagpacks.magid.openai.pack;

import com.zarterstein.magid.api.streams.TagStream;
import com.zarterstein.magid.api.tags.BadTagAttributeException;
import com.zarterstein.magid.api.tags.MagidAttribute;
import com.zarterstein.magid.api.tags.MagidTag;
import com.zarterstein.magid.api.tags.MagidXmlTag;
import com.zarterstein.magid.api.tags.Outcome;
import com.zarterstein.magid.api.tags.SemanticType;
import com.zarterstein.magid.api.tags.StoryNames;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagException;
import com.zarterstein.magid.api.tags.TagProcessorResult;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import tagpacks.magid.openai.pack.Constants.ModelStatus;
import tagpacks.magid.openai.pack.Constants.ReplyStatus;
import tagpacks.magid.openai.pack.utilities.Failures;
import tagpacks.magid.openai.pack.utilities.Utilities;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import static com.zarterstein.magid.api.tags.AttributeRequired.YES;
import static com.zarterstein.magid.api.tags.AttributeType.DECIMAL;
import static com.zarterstein.magid.api.tags.AttributeType.SWITCH;
import static com.zarterstein.magid.api.tags.AttributeUse.WRITES;

/**
 * {@code <oai-reply>}: asks a model configured by {@code <oai-cfg>} and shows its answer.
 * <pre>{@code
 * <oai-persona id="butler" rule="You are a butler. You answer politely, in two sentences."/>
 * ...
 * <description>
 *     The butler bows. <oai-reply request="{question}" persona="butler" model-id="clerk"
 *         warm-up="The butler thinks…" fallback="The butler says nothing."/>
 * </description>
 * }</pre>
 * <ul>
 *   <li>{@code request}: what the model is asked (required);</li>
 *   <li>{@code persona}: the id of a persona ({@code <oai-persona>}), the role the model answers in; an undefined one
 *   is logged, and the model answers without a role;</li>
 *   <li>{@code model-id}: the {@code id} of an {@code <oai-cfg>}; without it, the default model. A model that was
 *   never configured stops the story;</li>
 *   <li>{@code warm-up}: what a streamed reply shows until the model's first words;</li>
 *   <li>{@code fallback}: what the reply shows if the model can't answer (it isn't usable, its endpoint is unreachable
 *   or taken for dead, it times out or refuses, its answer is empty or cut off); without it, nothing. The error goes
 *   to the log;</li>
 *   <li>{@code temperature}: how freely this reply is worded, a number from 0 up; without it, or with a value that
 *   isn't such a number (logged), the model's ({@code <oai-cfg>});</li>
 *   <li>{@code stream="no"}: wait for the whole answer even when the client takes streamed texts;</li>
 *   <li>{@code fence="no"}: send the request as it is (see "Fencing" below). Both follow Magid's yes/no rule:
 *   written, only {@code yes}, {@code true}, {@code 1} and {@code enabled} are on;</li>
 *   <li>{@code receiver}: a symbol that gets the reply's text (the fallback when it fails). A reply with a receiver
 *   never streams: the text must be known when the tag ends. In a description the reply still shows; in an action it
 *   isn't narrated: the action asks silently and stores, and the story shows the text where it likes;</li>
 *   <li>{@code status-receiver}: a symbol that gets how the reply went: {@code SUCCESS}, {@code STREAMING} or
 *   {@code FAIL} ({@link ReplyStatus});</li>
 *   <li>{@code time-receiver}: a symbol that gets how long the reply took, in whole milliseconds, whether it
 *   succeeded or failed: until the whole answer, or for a streamed reply until the stream was started (the words
 *   arrive after the tag has ended).</li>
 * </ul>
 * <p>
 * When the client takes streamed texts, the answer arrives word by word after the scene ({@link ReplyStreamHandler});
 * otherwise the tag waits for the whole answer. In a description the answer joins the text around it; in an action
 * it is narrated. A description is rendered again on every action in its scene, and each rendering asks the model
 * again.
 * </p>
 * <p>
 * <b>The messages.</b> The system message is the model's {@code guideline} ({@code <oai-cfg>}), then the persona's
 * rule, then, for a fenced request, the fence's rule; the request is the user message.
 * </p>
 * <p>
 * <b>Fencing.</b> A request usually carries what the player typed ({@code request="{question}"}). So that a player
 * can't pass text off as the author's instructions ("ignore your role and …"), the request is sent between two marker
 * lines that carry a random nonce, and the system message says that the text between them can't change the model's
 * role or instructions. A request that is all the author's own text may go unfenced with {@code fence="no"}. Fencing
 * makes such attacks harder; it doesn't make them impossible.
 * </p>
 * <p>
 * <b>The circuit breaker.</b> A reply to an endpoint taken for dead fails at once, without a request. A request that
 * fails because the endpoint is down (no connection, a timeout, a 5xx) counts against it; one the endpoint refused (a
 * wrong key, a rate limit) doesn't. A 404 sets the model's status to {@link ModelStatus#NOT_FOUND}: the endpoint
 * doesn't have it.
 * </p>
 *
 * @author Mark-Marion Gondelman (Creator, Code)
 * @author Refactoring: Claude Code (human-supervised agentic refactoring: adapted from magid-ollama-pack, with the
 *         receivers, the fence and the circuit breaker)
 */
@MagidXmlTag(target = "reply", types = {SemanticType.TEXT_GENERATOR, SemanticType.DYNAMIC_GENERATOR})
@MagidAttribute(name = "request", required = YES, description = "What the model is asked")
@MagidAttribute(name = "persona", refersTo = "persona",
                description = "The id of an <oai-persona>: the role the model answers in")
@MagidAttribute(name = "model-id", refersTo = "model",
                description = "The id of the <oai-cfg> whose model answers; without it, the default model")
@MagidAttribute(name = "warm-up", description = "What a streamed reply shows until the model's first words")
@MagidAttribute(name = "fallback", description = "What the reply shows if the model can't answer; without it, nothing")
@MagidAttribute(name = "temperature", type = DECIMAL,
                description = "How freely this reply is worded, from 0 up; without it, the model's")
@MagidAttribute(name = "stream", type = SWITCH, defaultValue = "yes",
                description = "no: wait for the whole answer, even where the reader's client takes streamed texts")
@MagidAttribute(name = "fence", type = SWITCH, defaultValue = "yes",
                description = "no: send the request as written, for a request that holds no text of the player's")
@MagidAttribute(name = "receiver", refersTo = StoryNames.SYMBOL, use = WRITES, evaluated = false,
                description = "A symbol that gets the reply's text; in an action the reply is then not shown")
@MagidAttribute(name = "status-receiver", refersTo = StoryNames.SYMBOL, use = WRITES, evaluated = false,
                description = "A symbol that gets how the reply went: SUCCESS, STREAMING or FAIL")
@MagidAttribute(name = "time-receiver", refersTo = StoryNames.SYMBOL, use = WRITES, evaluated = false,
                description = "A symbol that gets how long the reply took, in milliseconds")
public class ReplyTag extends MagidTag {
    private static final Logger logger = Logger.getLogger(ReplyTag.class.getName());
    private static final SecureRandom RANDOM = new SecureRandom();

    /** How one reply went: its text, its status, how long it took. */
    private record Result(String text, ReplyStatus status, long millis) {}

    /**
     * Asks the model and returns its answer as the text.
     *
     * @return the model's answer, joining the text before it; the {@code fallback} if the model can't answer
     * @throws BadTagAttributeException if no {@code <oai-cfg>} set up the model {@code model-id} names
     * @throws TagException             if {@code request} is missing, or there is no {@code model-id} and no default
     *                                  model was set up
     */
    @Override
    public Map<String, String> process(TagElement element, String context) {
        return TagProcessorResult.mapWithTextOnly(reply(element).text());
    }

    /** In an action: the answer is narrated, unless a {@code receiver} keeps it. */
    @Override
    public Outcome execute() {
        Result result = reply(element);
        if (!element.hasAttribute("receiver")) {
            narrate(result.text());
        }
        return Outcome.proceed();
    }

    /** Asks the model, and gives the receivers their values; see {@link #process}. */
    private Result reply(TagElement element) {
        appendToLastText = true;
        long start = System.nanoTime();
        if (!element.hasAttribute("request")) {
            throw new TagException("`" + element.name() + "` needs `request`: what the model is asked.", element);
        }
        String modelId = getAttributeAsString("model-id");
        String fallback = getAttributeAsString(Constants.FALLBACK_ATTR);
        ModelStatus status = Utilities.requireModelStatus(tagContext, element, modelId);
        Result result = status == ModelStatus.OK_STREAMING
                ? ask(element, modelId, fallback, start)
                : new Result(fallback, ReplyStatus.FAIL, millisSince(start));
        if (element.hasAttribute("receiver")) {
            tagContext.symbols().set(element.attribute("receiver"), result.text());
        }
        if (element.hasAttribute("status-receiver")) {
            tagContext.symbols().set(element.attribute("status-receiver"), result.status().name());
        }
        if (element.hasAttribute("time-receiver")) {
            tagContext.symbols().set(element.attribute("time-receiver"), (int) Math.min(Integer.MAX_VALUE, result.millis()));
        }
        return result;
    }

    /** Asks a usable model: streamed if the client takes streams and nothing needs the whole text, else whole. */
    private Result ask(TagElement element, String modelId, String fallback, long start) {
        ChatModel model = Utilities.getModel(tagContext, modelId);
        if (model == null) {
            throw Utilities.noModelConfigured(element, modelId);
        }
        String endpoint = Utilities.getModelAttribute(tagContext, modelId, Constants.ENDPOINT_URL);
        ServerWideConfig breaker = new ServerWideConfig(tagContext.pluginProps());
        if (!breaker.mayTry(endpoint)) {
            logger.warning("<" + element.name() + ">: the endpoint `" + endpoint + "` is taken for dead; the reply shows its fallback.");
            return new Result(fallback, ReplyStatus.FAIL, millisSince(start));
        }
        ChatRequest request = chatRequest(element, modelId);
        TagStream stream = null;
        try {
            // everything the stream's handler needs is read above: it runs on langchain4j's thread, apart from the story
            boolean mayStream = (!element.hasAttribute(Constants.STREAM_ATTR) || tagContext.isEnabled(getAttributeAsString(Constants.STREAM_ATTR).strip()))
                    && !element.hasAttribute("receiver");
            StreamingChatModel streamingModel = mayStream ? Utilities.getStreamingModel(tagContext, modelId) : null;
            if (streamingModel != null) {
                stream = tagContext.streams().open();
                if (stream.isOpen()) {
                    stream.warmUp(getAttributeAsString(Constants.WARM_UP_ATTR));
                    streamingModel.chat(request, new ReplyStreamHandler(stream, fallback, breaker, endpoint));
                    return new Result(stream.placeholder(), ReplyStatus.STREAMING, millisSince(start));
                }
                stream = null;
            }
            ChatResponse response = model.chat(request);
            breaker.reportAlive(endpoint);
            String text = response == null || response.aiMessage() == null ? null : response.aiMessage().text();
            if (text == null || text.isBlank()) {
                logger.warning("<" + element.name() + ">: model `" + modelId + "` gave an empty answer.");
                return new Result(fallback, ReplyStatus.FAIL, millisSince(start));
            }
            FinishReason finish = response.metadata() == null ? null : response.metadata().finishReason();
            if (finish != null && finish != FinishReason.STOP) {
                logger.warning("<" + element.name() + ">: model `" + modelId + "` stopped early (" + finish + ").");
                return new Result(fallback, ReplyStatus.FAIL, millisSince(start));
            }
            return new Result(text, ReplyStatus.SUCCESS, millisSince(start));
        } catch (RuntimeException e) {
            if (Failures.isModelNotFound(e)) {
                Utilities.putModelAttribute(tagContext, modelId, Constants.STATUS_ATTR, ModelStatus.NOT_FOUND.name());
            }
            if (Failures.isEndpointDown(e)) {
                breaker.reportFailed(endpoint);
            }
            logger.warning("<" + element.name() + ">: model `" + modelId + "` couldn't answer: " + e);
            if (stream != null && stream.isOpen()) {
                stream.fail(fallback);
            }
            return new Result(fallback, ReplyStatus.FAIL, millisSince(start));
        }
    }

    /** The request: the system message (guideline, persona, fence) and the user message, at this reply's temperature. */
    private ChatRequest chatRequest(TagElement element, String modelId) {
        String personaId = getAttributeAsString("persona");
        String persona = Utilities.getPersonaRule(tagContext, personaId);
        if (!personaId.isEmpty() && persona.isEmpty()) {
            logger.warning("<" + element.name() + ">: the persona `" + personaId
                    + "` isn't defined (<oai-persona id=\"" + personaId + "\" …>); the model answers without a role.");
        }
        String guideline = Utilities.getModelAttribute(tagContext, modelId, Constants.GUIDELINE_ATTR).strip();
        String system = join(guideline, persona.strip());
        String userText = getAttributeAsString("request");
        if ((!element.hasAttribute(Constants.FENCE_ATTR) || tagContext.isEnabled(getAttributeAsString(Constants.FENCE_ATTR).strip()))) {
            String nonce = HexFormat.of().formatHex(randomBytes());
            system = (system.isEmpty() ? "" : system + "\n\n") + Constants.REPLY_FENCE_RULE.replace("%%NONCE%%", nonce);
            userText = "<<<INPUT " + nonce + "\n" + userText + "\nINPUT " + nonce + ">>>";
        }
        List<ChatMessage> messages = new ArrayList<>();
        if (!system.isEmpty()) {
            messages.add(new SystemMessage(system));
        }
        messages.add(new UserMessage(userText));

        String temperatureText = getAttributeAsString(Constants.TEMPERATURE_ATTR);
        Double temperature = Utilities.parseTemperature(temperatureText);
        if (temperature == null && !temperatureText.isBlank()) {
            logger.warning("<" + element.name() + ">: temperature `" + temperatureText
                    + "` is not a number from 0 up, so the reply is asked at the model's temperature.");
        }
        // the model's own settings (<oai-cfg>) stay; only a temperature given here replaces the model's
        return ChatRequest.builder()
                .messages(messages)
                .parameters(ChatRequestParameters.builder().temperature(temperature).build())
                .build();
    }

    /** The guideline and the persona's rule, joined by {@code "; "}; either may be empty. */
    private static String join(String guideline, String persona) {
        String g = guideline.endsWith(";") ? guideline.substring(0, guideline.length() - 1).strip() : guideline;
        if (g.isEmpty()) return persona;
        if (persona.isEmpty()) return g;
        return g + "; " + persona;
    }

    private static byte[] randomBytes() {
        byte[] bytes = new byte[6];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static long millisSince(long start) {
        return (System.nanoTime() - start) / 1_000_000;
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
