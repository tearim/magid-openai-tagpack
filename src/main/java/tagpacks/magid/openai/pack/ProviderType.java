package tagpacks.magid.openai.pack;

import java.util.Locale;

/**
 * What an endpoint is ({@code <oai-provider type="…">}): it decides the default URL, how requests are addressed and
 * which header carries the API key.
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (human-supervised agentic implementation)
 */
public enum ProviderType {
    /** OpenAI itself: {@code https://api.openai.com/v1} unless {@code url} says otherwise; the key as a bearer token. */
    OPENAI("openai"),
    /** Azure OpenAI ({@code https://<resource>.openai.azure.com}): the key in the {@code api-key} header. */
    AZURE("azure"),
    /** Azure AI Foundry ({@code https://<resource>.services.ai.azure.com}): addressed and keyed like {@link #AZURE}. */
    MICROSOFT_FOUNDRY("microsoft-foundry"),
    /** A server on this machine or the local network (LM Studio, vLLM, Ollama's {@code /v1}): usually no key. */
    LOCAL("local"),
    /** Any other OpenAI-compatible endpoint (Groq, OpenRouter, Together AI …): the key as a bearer token. */
    GENERIC("generic");

    private final String xmlName;

    ProviderType(String xmlName) {
        this.xmlName = xmlName;
    }

    /** @return the name a story writes, e.g. {@code microsoft-foundry} */
    public String xmlName() {
        return xmlName;
    }

    /**
     * Whether the endpoint takes a strict JSON schema ({@code "strict": true}), which guarantees an answer of the
     * schema's shape: OpenAI's and Azure OpenAI's do. Foundry also hosts other makers' models, and local and generic
     * servers may refuse the flag, so they get the schema without it (the pack checks every answer anyway).
     */
    public boolean takesStrictSchema() {
        return this == OPENAI || this == AZURE;
    }

    /** @return whether the endpoint is an Azure resource: the key goes in the {@code api-key} header */
    public boolean isAzure() {
        return this == AZURE || this == MICROSOFT_FOUNDRY;
    }

    /**
     * The type a story names.
     *
     * @param text the attribute's value; empty for the default
     * @return the type, {@link #OPENAI} for an empty text; {@code null} for a name that is none of the types
     */
    public static ProviderType parse(String text) {
        String name = text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
        if (name.isEmpty()) return OPENAI;
        for (ProviderType type : values()) {
            if (type.xmlName.equals(name)) return type;
        }
        return null;
    }

    /** @return the names a story may write, for messages: {@code openai, azure, …} */
    public static String names() {
        StringBuilder names = new StringBuilder();
        for (ProviderType type : values()) {
            if (!names.isEmpty()) names.append(", ");
            names.append(type.xmlName);
        }
        return names.toString();
    }
}
