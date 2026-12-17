package tagpacks.magid.openai.pack;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The circuit breaker: an endpoint dies after {@code per-url-attempts} failures in a row, is tried again once after
 * {@code wait-till-revive-url-ms}, and lives again when a request succeeds.
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (human-supervised agentic implementation)
 */
class ServerWideConfigTest {

    private static final String URL = "https://endpoint.example/v1";

    private final Map<String, String> settings = new HashMap<>();
    private final ServerWideConfig breaker = new ServerWideConfig(settings::getOrDefault);

    @BeforeEach
    @AfterEach
    void forget() {
        ServerWideConfig.forgetEndpoints();
    }

    @Test
    @DisplayName("An unknown endpoint may be tried and isn't dead")
    void unknownEndpoint() {
        assertTrue(breaker.mayTry(URL));
        assertFalse(breaker.isDead(URL));
    }

    @Test
    @DisplayName("Dead after per-url-attempts failures in a row, not before")
    void deadAfterAttempts() {
        settings.put(Constants.CFGK_PER_URL_ATTEMPTS, "2");

        assertFalse(breaker.reportFailed(URL));
        assertTrue(breaker.mayTry(URL));
        assertTrue(breaker.reportFailed(URL));
        assertFalse(breaker.mayTry(URL));
    }

    @Test
    @DisplayName("A success in between starts the count again")
    void successResets() {
        settings.put(Constants.CFGK_PER_URL_ATTEMPTS, "2");

        breaker.reportFailed(URL);
        breaker.reportAlive(URL);
        assertFalse(breaker.reportFailed(URL));
    }

    @Test
    @DisplayName("A dead endpoint may be tried once the wait has passed; a success revives it")
    void triedAfterWait() throws InterruptedException {
        settings.put(Constants.CFGK_PER_URL_ATTEMPTS, "1");
        settings.put(Constants.CFGK_WAIT_TILL_REVIVE, "50");

        breaker.reportFailed(URL);
        assertFalse(breaker.mayTry(URL));
        Thread.sleep(80);
        assertTrue(breaker.mayTry(URL));
        breaker.reportAlive(URL);
        assertFalse(breaker.isDead(URL));
    }

    @Test
    @DisplayName("revive forgets the endpoint: it may be tried at once")
    void revive() {
        settings.put(Constants.CFGK_PER_URL_ATTEMPTS, "1");
        breaker.reportFailed(URL);

        breaker.revive(URL);
        assertTrue(breaker.mayTry(URL));
        assertFalse(breaker.isDead(URL));
    }

    @Test
    @DisplayName("Settings that aren't whole numbers take their defaults; attempts are at least 1")
    void settingDefaults() {
        settings.put(Constants.CFGK_PER_URL_ATTEMPTS, "many");
        settings.put(Constants.CFGK_WAIT_TILL_REVIVE, "soon");
        assertEquals(Constants.DEFAULT_PER_URL_ATTEMPTS, breaker.perUrlAttempts());
        assertEquals(Constants.DEFAULT_WAIT_TILL_REVIVE, breaker.waitTillReviveMs());

        settings.put(Constants.CFGK_PER_URL_ATTEMPTS, "0");
        assertEquals(1, breaker.perUrlAttempts());
    }
}
