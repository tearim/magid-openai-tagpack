package tagpacks.magid.openai.pack;

import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagException;

/**
 * An error of the OpenAI pack that no API exception describes. A {@link TagException}, so the engine reports it to the
 * author like any tag error: with the element, the message ends with its place in the story.
 *
 * @author Mark-Marion Gondelman (Creator, Code)
 * @author Refactoring: Claude Code (human-supervised agentic refactoring: adapted from magid-ollama-pack)
 */
public class OpenAiTagpackException extends TagException {

    /**
     * @param message what is wrong, for the author
     */
    public OpenAiTagpackException(String message) {
        super(message);
    }

    /**
     * @param message what is wrong, for the author
     * @param element the element it is about; {@code null} if none
     */
    public OpenAiTagpackException(String message, TagElement element) {
        super(message, element);
    }

    /**
     * @param message what is wrong, for the author
     * @param element the element it is about; {@code null} if none
     * @param cause   what made the tag fail (a refused connection, a timeout)
     */
    public OpenAiTagpackException(String message, TagElement element, Throwable cause) {
        super(message, element, cause);
    }
}
