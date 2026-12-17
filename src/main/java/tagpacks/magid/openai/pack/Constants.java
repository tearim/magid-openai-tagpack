package tagpacks.magid.openai.pack;

import com.zarterstein.magid.api.symbols.SymbolRef;

/**
 * The pack's names: its id, and the reference category of the personas. More arrive with the tags that need them
 * (the models' statuses, the stash keys, the settings).
 *
 * @author Mark-Marion Gondelman (Creator, Code)
 * @author Refactoring: Claude Code (human-supervised agentic refactoring: adapted from magid-ollama-pack)
 */
public final class Constants {

    /** The pack's id, as a story names it in {@code <extend with="magid-openai-pack"/>} and as its settings start. */
    public static final String PACK_ID = "magid-openai-pack";

    /**
     * The reference category of the personas: {@code ^ai-persona/}. The Ollama pack keeps its personas there too, so
     * a story that uses both packs defines a persona once.
     */
    public static final String PERSONA_PREFIX =
            SymbolRef.REFERENCE_RESOLVER + "ai-persona" + SymbolRef.REFERENCE_KEY_RESOLVER;

    private Constants() {}
}
