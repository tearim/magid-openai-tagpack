# magid-openai-pack

A Magid tagpack that lets a MagidML story talk to any server speaking the **OpenAI Chat
Completions API**: OpenAI itself, Azure OpenAI, Azure AI Foundry, Groq, OpenRouter, Together AI, and local servers
such as LM Studio, vLLM, llama.cpp's server or Ollama's own `/v1` endpoint.

**Status: in development (0.1.0-SNAPSHOT).** Endpoints, models, personas, replies and the decision tags
(`<oai-select>`, `<oai-filter>`) work; release 0.1.0 is next.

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
| `<oai-provider>` | declares an endpoint: URL, type (`openai`, `azure`, `microsoft-foundry`, `local`, `generic`), key name, timeout | built |
| `<oai-config>` | configures a model, on a provider or inline; its status (`OK_STREAMING`, `NOT_FOUND`, `ERROR`) | built |
| `<oai-reply>` | asks a model and shows its answer, streamed where the client takes streams | built |
| `<oai-reset-model-info>` | lets the pack try an endpoint taken for dead again at once | built |
| `<oai-select>` | a model reads the player's input and picks one of the author's options | built |
| `<oai-filter>` | a model reads the player's input and shows or hides the scene's choices | built |

## Endpoints

```xml
<!-- OpenAI: the url may be left out -->
<oai-provider id="openai" api-key="openai-main"/>
<!-- Azure OpenAI or Azure AI Foundry: the v1 API (<url>/openai/v1), the key in the api-key header -->
<oai-provider id="azure" type="azure" url="https://my-resource.openai.azure.com" api-key="azure-main"/>
<!-- the same with Azure's dated API: <url>/openai/deployments/<deployment>?api-version=… -->
<oai-provider id="azure-old" type="azure" url="https://my-resource.openai.azure.com" api-key="azure-main"
              api-version="2024-10-21" deployment="my-gpt4o"/>
<!-- a local server: no key -->
<oai-provider id="lm" type="local" url="http://localhost:1234/v1"/>
<!-- any other OpenAI-compatible endpoint -->
<oai-provider id="groq" type="generic" url="https://api.groq.com/openai/v1" api-key="groq-key" timeout="10s"/>

<oai-config provider="openai" model="gpt-4o-mini" id="clerk" guideline="Do not use markdown." receiver="$clerk"/>
<!-- a reasoning model on Ollama: reasoning-effort="none" switches its thinking off (seconds instead of a minute) -->
<oai-config provider="lm" model="qwen3.5:4b" id="quick" reasoning-effort="none"/>
<!-- or inline, without a provider -->
<oai-config type="local" url="http://localhost:11434/v1" model="qwen3.5:4b" id="judge"/>
```

Configuring sends no request: an OpenAI-compatible endpoint can't say whether it has a model without spending one.
A model is `OK_STREAMING` when its endpoint is usable, `ERROR` when its provider has no usable `url`, and
`NOT_FOUND` while its endpoint is taken for dead after failed requests in a row (the circuit breaker, shared by the
whole Magid server; `<oai-reset-model-info url="…"/>` forgets it). `required="yes"` stops the story for a model that
isn't `OK_STREAMING`.

## Replies

```xml
<oai-persona id="butler" rule="You are a butler. You answer politely, in two sentences."/>
...
<description>
    The butler bows.
    <oai-reply request="{question}" persona="butler" model-id="clerk" warm-up="The butler thinks…"
               fallback="The butler says nothing." status-receiver="$butler_status"/>
</description>
<action id="ask-quietly">
    <!-- in an action, a receiver means: ask silently and store -->
    <oai-reply request="Describe the room in one sentence." model-id="clerk" receiver="$room"/>
</action>
```

| Attribute | |
|---|---|
| `request` | what the model is asked (required) |
| `persona`, `model-id` | the role, and which configured model (the default model without it) |
| `warm-up`, `fallback` | shown until a streamed answer's first words; shown when the model can't answer |
| `temperature` | this reply's, over the model's |
| `stream="no"` | wait for the whole answer even when the client takes streams |
| `fence="no"` | send the request as it is (see below) |
| `receiver` | gets the text (the fallback on failure); such a reply never streams, and in an action isn't narrated |
| `status-receiver` | `SUCCESS`, `STREAMING` or `FAIL` |
| `time-receiver` | milliseconds: until the whole answer, or until a stream started |

**Fencing.** A request usually carries what the player typed. By default it is sent between two marker lines with a
random nonce, and the system message (guideline, persona, then this rule) tells the model that the text between them
can't change its role or instructions. It makes injected instructions harder, not impossible.

**Failures.** A reply to an endpoint taken for dead fails at once, without a request. No connection, a timeout and a
5xx count against the circuit breaker; a refusal (wrong key, rate limit, bad request) doesn't. A 404 makes the model
`NOT_FOUND`.

## Decisions

A decision routes the story: a model reads an input (usually what the player typed) and judges it by the author's
rule. The answers go into symbols; nothing is printed.

```xml
<oai-select input="{answer}" receiver="$verdict" model-id="judge" time-receiver="$ms">
    <oai-rule>Decide whether the answer is by a worthy person.</oai-rule>
    <oai-option value="worthy"   when="they think of others' happiness"/>
    <oai-option value="unworthy" when="they want things only for themselves"/>
    <oai-option value="unsure"   when="you can't tell" default="yes"/>
    <oai-flag   name="food"  when="the answer is about food or drink" receiver="$food"/>
    <oai-assess name="anger" ask="how angry are they?" min="0" max="10" receiver="$anger"/>
    <oai-assess name="mood"  ask="which mood speaks?" one-of="calm, greedy, angry" receiver="$mood"/>
</oai-select>

<oai-filter input="{answer}" rule="You triage messages sent to a bank's support desk.">
    <oai-for-choice target="login"        show-when="they need help signing in"/>
    <oai-for-choice target="wire"         show-when="they want to send money" hide-when="the payee may be sanctioned"/>
    <oai-for-choice target="vault@cellar" hide-when="they are in a hurry" receiver="$doors"/>
</oai-filter>
```

- **Where:** in an action or `<on-entry>`, once; not in a description.
- **All or nothing:** if one value of the answer can't be used (not JSON, not an option, out of range), or the
  request fails, no symbol is written and no choice changes. Give the receivers a value before the tag.
- **No model, no decision:** a model that was never configured, isn't usable (`NOT_FOUND`, `ERROR`) or whose endpoint
  is taken for dead stops the story, where `<oai-reply>` would show its fallback: an author who expects a decision
  must not get a branch nobody chose.
- **The filter** answers `show`, `hide` or `neither` for each choice (start a choice it should open with
  `listed="false"`). Its counts, `opened,closed,unchanged;;` and the same for other scenes (e.g. `1,0,1;;0,1,0`), go
  to every `receiver` of its `<oai-for-choice>`s. The model never sees a choice's key or a scene's name.
- **The request:** the tag's prompt (`prompts/select.<model>.prompt.txt` or `.default.`, else built in) as the system
  message, the input fenced with a nonce as the user message, an answer bound to a JSON schema, temperature 0, seed 0,
  at most 256 tokens. OpenAI and Azure get the schema `strict`. A reasoning model reasons first: give its
  `<oai-config>` `reasoning-effort="none"` (Ollama) or `"minimal"` (OpenAI), or the answer may be cut off.
- **Debugging:** `debug-info="yes"` on a dev server logs the request, the time and the raw answer;
  `debug-receiver="$x"` gets the time and the raw answer.

## API keys

A story never holds a key. `api-key` names one, and the server looks the name up in the pack's settings: for
`api-key="openai-main"`, the environment variable `MAGID_PLUGIN_MAGID__OPENAI__PACK_OPENAI__MAIN` (or
`-Dmagid.plugin.magid-openai-pack.openai-main`).

- The value is `<host>;<key>`, e.g. `my-resource.openai.azure.com;abc123`; a value without a host is a key for
  `api.openai.com`. The key goes only to that host, compared whole.
- Only over `https`, except to this machine (`localhost`, `127.0.0.1`, `[::1]`).
- A name the settings don't have stops the story ("POSSIBLE API KEY LEAKAGE!"): it looks like a key pasted into
  the story. No message repeats a key.
- On a dev server only, `i-know-that-i-might-leak-api-key-publicly-and-i-am-willing-to-take-the-risk="tRuEeE!"`
  lets a key stand in the story, with a loud warning on every run. Treat such a key as public.
- OpenAI, local and generic endpoints get `Authorization: Bearer <key>`; Azure endpoints get `api-key: <key>`.

## Example

`examples/butler/butler.xml`: a butler at the door of an old house answers your questions in character. It talks to
a local Ollama out of the box (`ollama pull qwen3.5:4b`); the commented providers show OpenAI, Azure and Groq.

## Settings

In `<plugins>/magid-openai-pack.properties`, as `-Dmagid.plugin.magid-openai-pack.<key>`, or as the environment
variable `MAGID_PLUGIN_MAGID__OPENAI__PACK_<KEY>` (upper case, `-` as `__`). The defaults are in
`src/main/resources/magid-openai-pack.properties`.

## Building

```bash
mvn test        # unit tests; the engine tests too where magid-core is in the local Maven repository
mvn install     # the pack's jar; target/ is also the pack in its directory form, for a dev server
```

Against a real endpoint (opt-in; the test prints what the model said):

```bash
mvn test -Dtest=LiveEndpointTest -Doai.live.url=http://localhost:11434/v1 -Doai.live.type=local \
         -Doai.live.model=qwen3.5:4b -Doai.live.reasoning=none -Doai.live.example=true
mvn test -Dtest=LiveEndpointTest -Doai.live.url=https://api.openai.com/v1 -Doai.live.model=gpt-4o-mini \
         -Doai.live.key=openai-main -Dmagid.plugin.magid-openai-pack.openai-main=sk-...
```

The engine tests run on the `magid-core` in the local Maven repository: reinstall it after engine changes.

`magid-api` comes from GitHub Packages (a token is needed even to read it) or from a local `mvn install` of
github.com/tearim/magid-api.
