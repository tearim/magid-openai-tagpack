package tagpacks.magid.openai.pack;

import com.zarterstein.magid.api.packs.PluginPropsInterface;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * What the pack knows about its endpoints across the whole Magid server (the circuit breaker): every session and every
 * story share it. An endpoint whose requests fail {@code per-url-attempts} times in a row is dead; a dead endpoint isn't
 * tried again until {@code wait-till-revive-url-ms} has passed since its last attempt, and then once: if that fails, it
 * stays dead for another wait; if it succeeds, it is alive again. So a story whose endpoint is down doesn't wait for
 * every request of every tag, and an endpoint that comes back is found again without a restart.
 * <p>
 * Endpoints are known by their {@code url} as the provider gives it. They are kept in a static map, so they live as
 * long as the pack's classes: a restart of the Magid server or a reload of the packs forgets them. The settings are
 * read whenever they are asked for, so a changed setting counts at once:
 * </p>
 * <ul>
 *   <li>{@value Constants#CFGK_PER_URL_ATTEMPTS}: failed requests in a row before an endpoint is dead (default
 *   {@value Constants#DEFAULT_PER_URL_ATTEMPTS});</li>
 *   <li>{@value Constants#CFGK_WAIT_TILL_REVIVE}: how long a dead endpoint isn't tried, in milliseconds (default
 *   {@value Constants#DEFAULT_WAIT_TILL_REVIVE}).</li>
 * </ul>
 * A setting that isn't set, or isn't a whole number (logged), takes its default. Thread-safe: sessions run in
 * parallel.
 *
 * @author Mark-Marion Gondelman (Creator, Code)
 * @author Refactoring: Claude Code (human-supervised agentic refactoring: adapted from magid-ollama-pack)
 */
public class ServerWideConfig {
    private static final Logger logger = Logger.getLogger(ServerWideConfig.class.getName());

    /** One endpoint: when it was last tried, how many attempts in a row failed, whether it is dead. */
    private static class EndpointInfo {
        long lastAttempt;
        int failures;
        boolean dead;

        synchronized void record(boolean alive, int attempts) {
            lastAttempt = System.currentTimeMillis();
            if (alive) {
                failures = 0;
                dead = false;
            } else {
                failures++;
                dead = failures >= attempts;
            }
        }

        synchronized boolean mayTry(long wait) {
            return !dead || System.currentTimeMillis() - lastAttempt >= wait;
        }

        synchronized boolean isDead() {
            return dead;
        }
    }

    private static final Map<String, EndpointInfo> endpoints = new ConcurrentHashMap<>();

    private final PluginPropsInterface pluginProps;

    /** @param props the pack's settings, e.g. {@code tagContext.pluginProps()} */
    public ServerWideConfig(PluginPropsInterface props) {
        pluginProps = props;
    }

    /**
     * Whether to send a request to {@code url} now: yes for an endpoint the pack doesn't know yet or that is alive, and
     * for a dead one once {@code wait-till-revive-url-ms} has passed since its last attempt.
     */
    public boolean mayTry(String url) {
        EndpointInfo info = endpoints.get(url);
        return info == null || info.mayTry(waitTillReviveMs());
    }

    /** Records that {@code url} answered: it is alive, and its failures are forgotten. */
    public void reportAlive(String url) {
        endpoints.computeIfAbsent(url, u -> new EndpointInfo()).record(true, perUrlAttempts());
    }

    /**
     * Records that a request to {@code url} failed (no answer, a timeout, a server error); after
     * {@code per-url-attempts} failures in a row the endpoint is dead.
     *
     * @return whether the endpoint is dead now
     */
    public boolean reportFailed(String url) {
        EndpointInfo info = endpoints.computeIfAbsent(url, u -> new EndpointInfo());
        info.record(false, perUrlAttempts());
        if (info.isDead()) {
            logger.severe("The endpoint `" + url + "` is taken for dead after " + perUrlAttempts()
                    + " failed requests in a row; it is tried again in " + waitTillReviveMs() + " ms at the earliest.");
        }
        return info.isDead();
    }

    /** Whether {@code url} is dead now: {@code false} for an endpoint the pack doesn't know. */
    public boolean isDead(String url) {
        EndpointInfo info = endpoints.get(url);
        return info != null && info.isDead();
    }

    /** Forgets what the pack knows about {@code url}: the next request is tried at once. */
    public void revive(String url) {
        endpoints.remove(url);
    }

    /** {@value Constants#CFGK_PER_URL_ATTEMPTS}: failed requests in a row before an endpoint is dead; at least 1. */
    public int perUrlAttempts() {
        return (int) Math.max(1, longSetting(Constants.CFGK_PER_URL_ATTEMPTS, Constants.DEFAULT_PER_URL_ATTEMPTS));
    }

    /** {@value Constants#CFGK_WAIT_TILL_REVIVE}: how long a dead endpoint isn't tried, in milliseconds. */
    public long waitTillReviveMs() {
        return longSetting(Constants.CFGK_WAIT_TILL_REVIVE, Constants.DEFAULT_WAIT_TILL_REVIVE);
    }

    /** Forgets every endpoint, as a restart would; for tests. */
    static void forgetEndpoints() {
        endpoints.clear();
    }

    /** A whole-number setting; its default if it isn't set or isn't a whole number (logged). */
    private long longSetting(String key, long fallback) {
        String candidate = pluginProps.get(key).strip();
        if (candidate.isEmpty()) {
            return fallback;
        }
        try {
            return Long.parseLong(candidate);
        } catch (NumberFormatException e) {
            logger.warning("Setting misconfigured: `" + key + "` must be a whole number, not `" + candidate
                    + "`; using " + fallback);
            return fallback;
        }
    }
}
