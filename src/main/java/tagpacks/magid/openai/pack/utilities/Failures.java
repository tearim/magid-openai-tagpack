package tagpacks.magid.openai.pack.utilities;

import dev.langchain4j.exception.AuthenticationException;
import dev.langchain4j.exception.ContentFilteredException;
import dev.langchain4j.exception.InvalidRequestException;
import dev.langchain4j.exception.ModelNotFoundException;
import dev.langchain4j.exception.RateLimitException;

/**
 * What a failed request says about its endpoint. Only a failure that means the endpoint is down or overloaded (no
 * connection, a timeout, a 5xx) counts against the circuit breaker
 * ({@link tagpacks.magid.openai.pack.ServerWideConfig}); an endpoint that answered with a refusal (a wrong key, a model
 * it doesn't have, a bad request, a rate limit, filtered content) is alive.
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (human-supervised agentic implementation)
 */
public final class Failures {

    private Failures() {}

    /**
     * Whether a request's failure means its endpoint is down.
     *
     * @param error what the request threw, or what a stream reported; wrapped causes are looked through
     * @return {@code false} for an answer that refused the request; {@code true} for anything else
     */
    public static boolean isEndpointDown(Throwable error) {
        for (Throwable e = error; e != null; e = e.getCause() == e ? null : e.getCause()) {
            if (e instanceof AuthenticationException || e instanceof ModelNotFoundException
                    || e instanceof InvalidRequestException || e instanceof RateLimitException
                    || e instanceof ContentFilteredException) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether a request failed because the endpoint doesn't have the model (404).
     *
     * @param error what the request threw; wrapped causes are looked through
     */
    public static boolean isModelNotFound(Throwable error) {
        for (Throwable e = error; e != null; e = e.getCause() == e ? null : e.getCause()) {
            if (e instanceof ModelNotFoundException) return true;
        }
        return false;
    }
}
