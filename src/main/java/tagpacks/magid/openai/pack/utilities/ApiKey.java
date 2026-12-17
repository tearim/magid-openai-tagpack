package tagpacks.magid.openai.pack.utilities;

import com.zarterstein.magid.api.tags.TagContext;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagException;

import java.util.Locale;
import java.util.Set;
import java.util.logging.Logger;

/**
 * The API key of an {@code <oai-provider>} (or of an {@code <oai-config>} with an inline endpoint): finds the key its
 * {@code api-key} attribute names, and checks that it may be sent to the tag's {@code url}.
 * <pre>{@code
 * MAGID_PLUGIN_MAGID__OPENAI__PACK_GROQ__KEY=api.groq.com;gsk_...      (the server's environment)
 *
 * <oai-provider id="groq" type="generic" url="https://api.groq.com/openai/v1" api-key="groq-key"/>
 * }</pre>
 * The story holds the key's name, the pack's settings hold the key (how to set one up: the README, "API keys").
 * <ul>
 *   <li>{@link #resolve} is the entry point: it does all of the below and returns the key, or stops the tag. Which
 *   header carries the key depends on the endpoint's type ({@link tagpacks.magid.openai.pack.Provider}).</li>
 *   <li>{@link #parseApiKey} reads a setting's value: {@code <host>;<key>}, or {@code <key>} alone for
 *   {@value #DEFAULT_KEY_HOST}.</li>
 *   <li>{@link #isDomainApplicable} and {@link #hostOf}: a key goes to its own host only.</li>
 *   <li>{@link #mayCarryAKey}: and over {@code https} only, except to this machine.</li>
 * </ul>
 * Nothing here logs a key or puts one into a message.
 *
 * @author Mark-Marion Gondelman (Creator, Code)
 * @author Refactoring: Claude Code (human-supervised agentic refactoring: adapted from magid-ollama-pack)
 * @author JavaDocs: Claude Code (Model: claude-opus-5-5)
 */
public final class ApiKey {

    private static final Logger logger = Logger.getLogger(ApiKey.class.getName());

    /** The host of a key whose setting names none: OpenAI's own API. */
    public static final String DEFAULT_KEY_HOST = "api.openai.com";
    /** The environment variables of the pack's settings start so; a key's name follows, upper case, {@code -} as {@code __}. */
    static final String ENV_PREFIX = "MAGID_PLUGIN_MAGID__OPENAI__PACK_";
    /**
     * The attribute that lets a dev server take a key written into the story itself ({@link #resolve}). Long on
     * purpose: nobody types it by accident, and it reads as the warning it is.
     */
    static final String RISK_ATTRIBUTE = "i-know-that-i-might-leak-api-key-publicly-and-i-am-willing-to-take-the-risk";
    /** The only value {@link #RISK_ATTRIBUTE} is accepted with. */
    static final String RISK_VALUE = "tRuEeE!";
    /** The hosts a key may be sent to over {@code http}: this machine itself. */
    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

    private ApiKey() {}

    /**
     * The key a tag's {@code api-key} names. Looks the attribute up as a name in the pack's settings
     * ({@code TagContext.pluginProps()}), reads the value ({@link #parseApiKey}) and gives the key out only if
     * {@code url} is on the key's host ({@link #isDomainApplicable}) and may carry a key ({@link #mayCarryAKey}).
     * <p>
     * A name that isn't set looks like a key pasted into the story, and the tag stops. The one way around it: on a dev
     * server, with {@code i-know-that-i-might-leak-api-key-publicly-and-i-am-willing-to-take-the-risk="tRuEeE!"} on
     * the tag, the attribute's value is taken as the key itself, with a warning in the log on every run. Such a key
     * follows the same host and {@code https} rules.
     * </p>
     *
     * @param ctx     the tag's context: the pack's settings, whether this is a dev server
     * @param element the tag, which has an {@code api-key}
     * @param url     where the key would go: the endpoint's URL
     * @return the key and its host
     * @throws TagException <ul>
     *                      <li>the name isn't set and the risk attribute is missing, has another value than
     *                      {@code tRuEeE!}, or is used off a dev server;</li>
     *                      <li>the value isn't {@code <host>;<key>} or {@code <key>};</li>
     *                      <li>{@code url} has no host, is on another host than the key's, or is an {@code http}
     *                      address of another machine.</li>
     *                      </ul>
     *                      No message repeats the key.
     */
    public static ApiKeyRecord resolve(TagContext ctx, TagElement element, String url) {
        String candidate = ctx.pluginProps().get(element.attribute("api-key"));
        // a key written into the story has no name: the attribute is the key, and no message may repeat it
        boolean named = !candidate.isEmpty();
        if (!named) {
            if (!element.hasAttribute(RISK_ATTRIBUTE)) {
                throw new TagException("POSSIBLE API KEY LEAKAGE! `api-key` names no key in this pack's settings, so it "
                        + "looks like a key pasted into the story. DIRECT API KEYS MUST NOT BE SUPPLIED IN THE ATTRIBUTE: put "
                        + "the key into the environment or the server's .env as " + ENV_PREFIX + "<NAME>=<key> and write "
                        + "api-key=\"<NAME>\". Only on a dev server, and only for a key you will revoke, can you keep it in "
                        + "the story with " + RISK_ATTRIBUTE + "=\"" + RISK_VALUE + "\".", element);
            }
            if (!ctx.isDevMode()) {
                throw new TagException("The attribute `" + RISK_ATTRIBUTE + "` can be used only on a dev server.", element);
            }
            if (!element.attribute(RISK_ATTRIBUTE).equals(RISK_VALUE)) {
                throw new TagException("If you use `" + RISK_ATTRIBUTE + "` on a dev server, its value must be `"
                        + RISK_VALUE + "`. You must be aware that you might be leaking your API key.", element);
            }
            candidate = element.attribute("api-key");
            logger.warning("!!! API KEY WRITTEN INTO THE STORY !!! <" + element.name() + "> uses its api-key attribute "
                    + "as the key itself, because `" + RISK_ATTRIBUTE + "` says so. Everything that reads the story can "
                    + "read this key: its file on disk, the repository it is committed to, every copy of the bundle, and "
                    + "anyone who can download the story from this server. Treat it as public: revoke it at the provider "
                    + "as soon as you're done testing. The safe way: put the key into the environment or the .env next "
                    + "to the server (" + ENV_PREFIX + "<NAME>=<key>) and write api-key=\"<NAME>\" instead.");
        } else if (element.hasAttribute(RISK_ATTRIBUTE)) {
            logger.warning("Delete the attribute `" + RISK_ATTRIBUTE + "` from <" + element.name()
                    + ">: its api-key names a key in the pack's settings, as it should.");
        }
        String keyName = named ? "the key `" + element.attribute("api-key") + "`" : "the key written into the story";
        ApiKeyRecord key = parseApiKey(candidate, keyName, element);
        String urlHost = hostOf(url);
        if (urlHost == null) {
            throw new TagException("`url` must be an http or https address with a host, e.g. https://api.openai.com/v1, "
                    + "for " + keyName + " to be sent there. Nothing was sent.", element);
        }
        if (!isDomainApplicable(key.host(), urlHost)) {
            throw new TagException("API KEY NOT SENT: " + keyName + " is for the host `" + key.host() + "`, and the `url` "
                    + "of <" + element.name() + "> is on `" + urlHost + "`. A key goes only to its own host, so that a "
                    + "story can't send it elsewhere. If `" + urlHost + "` is the right server, set the key for it in the "
                    + "server's environment or .env: " + ENV_PREFIX + "<NAME>=" + urlHost + ";<key> (one host per key; a "
                    + "value without a host is for `" + DEFAULT_KEY_HOST + "` only).", element);
        }
        if (!mayCarryAKey(url)) {
            throw new TagException("API KEY NOT SENT: the `url` of <" + element.name() + "> is an http address, and over "
                    + "http anyone on the way to `" + urlHost + "` could read " + keyName + ". Write the `url` with "
                    + "https://. Only this machine itself (localhost, 127.0.0.1, [::1]) may be reached over http with a "
                    + "key.", element);
        }
        return key;
    }

    /**
     * Whether a request to {@code url} may carry an API key: over {@code https} always; over {@code http} only to this
     * machine ({@code localhost}, {@code 127.0.0.1}, {@code [::1]}), where nobody listens on the way.
     *
     * @param url an address
     * @return {@code false} also for an address {@link #hostOf} can't read
     */
    public static boolean mayCarryAKey(String url) {
        String host = hostOf(url);
        if (host == null) return false;
        return url.strip().regionMatches(true, 0, "https:", 0, 6) || LOCAL_HOSTS.contains(host);
    }

    /**
     * Reads a key's setting: {@code <host>;<key>}, split at the first {@code ;} (a host can't contain one, a key may),
     * or {@code <key>} alone, which is a key for {@value #DEFAULT_KEY_HOST}. The host is a bare host name or IP
     * address: no scheme, port, path or user.
     * <pre>{@code
     * api.groq.com;gsk_123   ->  host api.groq.com,   key gsk_123
     * sk-proj-123            ->  host api.openai.com, key sk-proj-123
     * }</pre>
     *
     * @param value   the setting's value
     * @param keyName how messages call this key (its name, never its value)
     * @param element the tag, for the exception
     * @return the key and its host, the host in lower case
     * @throws TagException for an empty host, an empty key or a host that isn't a bare host; the message tells how to
     *                      set a key and doesn't repeat the value
     */
    public static ApiKeyRecord parseApiKey(String value, String keyName, TagElement element) {
        int cut = value.indexOf(';');
        String host = cut < 0 ? DEFAULT_KEY_HOST : normalizeHost(value.substring(0, cut));
        String secret = (cut < 0 ? value : value.substring(cut + 1)).strip();
        if (host == null || secret.isEmpty()) {
            throw new TagException("API KEY MISCONFIGURED: " + keyName + " must be set as <host>;<key>, e.g. "
                    + ENV_PREFIX + "<NAME>=my-resource.openai.azure.com;<key>, or as <key> alone for `"
                    + DEFAULT_KEY_HOST + "`. The host is a bare host name (no https://, no port, no path), and one key "
                    + "has one host. Nothing was sent.", element);
        }
        return new ApiKeyRecord(host, secret);
    }

    /**
     * Whether a key for {@code keyHost} may go to {@code urlHost}: only when they are the same host, compared whole.
     * A sub-domain is another host, and so is a name that merely contains the key's host
     * ({@code api.openai.com.evil.net}, {@code evil-api.openai.com}). Both hosts must be in the form
     * {@link #parseApiKey} and {@link #hostOf} give (lower case): this method compares them as they are.
     *
     * @param keyHost the key's host ({@link ApiKeyRecord#host})
     * @param urlHost the host the request goes to ({@link #hostOf})
     * @return whether the key may be sent; {@code false} for a {@code null} key host
     */
    public static boolean isDomainApplicable(String keyHost, String urlHost) {
        return keyHost != null && keyHost.equals(urlHost);
    }

    /**
     * The host an {@code http}/{@code https} address leads to, as {@link java.net.URI} reads it (Java's HTTP client
     * reads it the same way), in lower case: {@code https://api.openai.com@evil.net/} leads to {@code evil.net}.
     *
     * @param url an address; may be {@code null}
     * @return the host, or {@code null} for an address that is malformed, has no host or is not http(s)
     */
    public static String hostOf(String url) {
        if (url == null) return null;
        try {
            java.net.URI uri = new java.net.URI(url.strip());
            String scheme = uri.getScheme();
            if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) return null;
            return normalizeHost(uri.getHost());
        } catch (java.net.URISyntaxException e) {
            return null;
        }
    }

    /**
     * A bare host in its comparable form: lower case, international names in their ASCII form, no trailing dot.
     *
     * @param host a host name or IP address (IPv6 in brackets); may be {@code null}
     * @return the host, or {@code null} when {@code host} is empty, is more than a host (a scheme, a port, a path, a
     *         user) or isn't a valid one
     */
    private static String normalizeHost(String host) {
        if (host == null) return null;
        String h = host.strip();
        if (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        if (h.isEmpty()) return null;
        try {
            if (!h.startsWith("[")) h = java.net.IDN.toASCII(h, java.net.IDN.USE_STD3_ASCII_RULES);
            h = h.toLowerCase(Locale.ROOT);
            // the text must be a host and nothing else: the URI built from it has this host, and no port, user or path
            java.net.URI probe = new java.net.URI("https://" + h);
            if (probe.getHost() == null || !probe.getHost().equalsIgnoreCase(h) || probe.getPort() != -1
                    || probe.getRawUserInfo() != null || !probe.getRawPath().isEmpty()
                    || probe.getRawQuery() != null || probe.getRawFragment() != null) {
                return null;
            }
            return h;
        } catch (IllegalArgumentException | java.net.URISyntaxException e) {
            return null;
        }
    }

    /**
     * An API key as the pack's settings hold it: the one host it may be sent to, and the key itself.
     *
     * @param host   the host, in lower case (ASCII form)
     * @param secret the key; never logged
     */
    public record ApiKeyRecord(String host, String secret) {
        /** The host only: a record's default text would print the key. */
        @Override public String toString() { return "ApiKeyRecord[host=" + host + "]"; }
    }
}
