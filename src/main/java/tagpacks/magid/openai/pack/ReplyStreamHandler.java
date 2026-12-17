package tagpacks.magid.openai.pack;

import com.zarterstein.magid.api.streams.TagStream;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import tagpacks.magid.openai.pack.utilities.Failures;

/**
 * Feeds a streamed {@code <oai-reply>}: each piece the model sends is appended to the reply's {@link TagStream}, the
 * complete answer ends it, an error or an empty answer ends it as failed with the tag's {@code fallback}. When the
 * stream is cancelled (the scene changed), it cancels the model's answer, so no more tokens are generated for it.
 * <p>
 * langchain4j calls it on its own thread: it touches nothing but its stream and the server-wide circuit breaker
 * ({@link ServerWideConfig}, thread-safe), never the story or the session.
 * </p>
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (human-supervised agentic implementation, after magid-ollama-pack's handler)
 */
final class ReplyStreamHandler implements StreamingChatResponseHandler {

    private static final System.Logger LOG = System.getLogger(ReplyStreamHandler.class.getName());

    private final TagStream stream;
    private final String fallback;
    private final ServerWideConfig breaker;
    private final String endpoint;

    /**
     * @param stream   the reply's stream; its warm-up message, if any, is set by {@code ReplyTag} and replaced by the
     *                 first piece (the stream does that)
     * @param fallback what the reply shows if the model fails; {@code ""} for nothing
     * @param breaker  the circuit breaker, told whether the endpoint answered
     * @param endpoint the endpoint's URL, as the breaker knows it
     */
    ReplyStreamHandler(TagStream stream, String fallback, ServerWideConfig breaker, String endpoint) {
        this.stream = stream;
        this.fallback = fallback == null ? "" : fallback;
        this.breaker = breaker;
        this.endpoint = endpoint;
    }

    /** A piece, with the handle that cancels the answer: cancelled once the stream is. */
    @Override
    public void onPartialResponse(PartialResponse partial, PartialResponseContext context) {
        if (stream.isCancelled()) {
            context.streamingHandle().cancel();
            return;
        }
        stream.append(partial.text());
    }

    /** A piece from a model that offers no handle: appended while the stream is open. */
    @Override
    public void onPartialResponse(String token) {
        if (!stream.isCancelled()) {
            stream.append(token);
        }
    }

    /** The whole answer: the stream is done with it; an empty one fails with the fallback. */
    @Override
    public void onCompleteResponse(ChatResponse response) {
        breaker.reportAlive(endpoint);
        String text = response == null || response.aiMessage() == null ? null : response.aiMessage().text();
        if (text == null || text.isBlank()) {
            stream.fail(fallback);
        } else {
            stream.done(text);
        }
    }

    /** The error goes to the log, never into the story's text. */
    @Override
    public void onError(Throwable error) {
        if (Failures.isEndpointDown(error)) {
            breaker.reportFailed(endpoint);
        }
        LOG.log(System.Logger.Level.WARNING, Constants.PACK_ID + ": a streamed reply failed: " + error, error);
        stream.fail(fallback);
    }
}
