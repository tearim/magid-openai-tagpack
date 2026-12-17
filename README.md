# magid-openai-pack

A Magid tagpack that lets a MagidML story talk to any server speaking the **OpenAI Chat
Completions API**: OpenAI itself, Azure OpenAI, Azure AI Foundry, Groq, OpenRouter, Together AI, and local servers
such as LM Studio, vLLM, llama.cpp's server or Ollama's own `/v1` endpoint.

**Status: in development (0.1.0-SNAPSHOT).** The pack loads and its first tag works; the model tags follow.

| | |
|---|---|
| Plugin id | `magid-openai-pack` |
| Tag prefix | `oai` (a story may choose another: `<extend with="magid-openai-pack" as="ai"/>`) |
| Needs | a Magid server with `magid-api` 0.1 |
| License | Apache 2.0 |

## Using it in a story

```xml
<config>
    <extend with="magid-openai-pack"/>
</config>
...
<on-entry>
    <oai-persona id="butler" rule="You are a butler. You answer politely, in two sentences."/>
</on-entry>
```

## Tags

| Tag | What it does | State |
|---|---|---|
| `<oai-persona id rule>` | defines a persona, the role a model plays; the story can print it as `{^ai-persona/<id>}` (shared with the Ollama pack's `<olla-persona>`) | built |
| `<oai-provider>` | declares an endpoint: URL, type (`openai`, `azure`, `microsoft-foundry`, `local`, `generic`), key name, timeout | planned |
| `<oai-config>` | configures a model, on a provider or inline | planned |
| `<oai-reply>` | asks a model and shows its answer, streamed where the client takes streams | planned |
| `<oai-reset-model-info>` | lets the pack try an endpoint taken for dead again at once | planned |
| `<oai-select>`, `<oai-filter>` | let a model pick a category, or show and hide choices | planned |

## Settings

In `<plugins>/magid-openai-pack.properties`, as `-Dmagid.plugin.magid-openai-pack.<key>`, or as the environment
variable `MAGID_PLUGIN_MAGID__OPENAI__PACK_<KEY>` (upper case, `-` as `__`). The defaults are in
`src/main/resources/magid-openai-pack.properties`.

## Building

```bash
mvn test        # unit tests; the engine tests too where magid-core is in the local Maven repository
mvn install     # the pack's jar; target/ is also the pack in its directory form, for a dev server
```

`magid-api` comes from GitHub Packages (a token is needed even to read it) or from a local `mvn install` of
github.com/tearim/magid-api.
