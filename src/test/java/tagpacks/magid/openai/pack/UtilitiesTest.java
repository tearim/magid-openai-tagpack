package tagpacks.magid.openai.pack;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tagpacks.magid.openai.pack.utilities.Utilities;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

/**
 * How the pack reads an author's values: durations, temperatures, {@code stash-in}, model ids.
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (human-supervised agentic implementation)
 */
class UtilitiesTest {

    @Test
    @DisplayName("Durations: seconds, milliseconds, minutes, bare milliseconds, ISO-8601, any case and spaces")
    void durations() {
        assertEquals(Duration.ofSeconds(2), Utilities.parseDuration("2s"));
        assertEquals(Duration.ofMillis(1500), Utilities.parseDuration("1.5s"));
        assertEquals(Duration.ofMillis(500), Utilities.parseDuration("500ms"));
        assertEquals(Duration.ofSeconds(30), Utilities.parseDuration("0.5m"));
        assertEquals(Duration.ofMillis(1500), Utilities.parseDuration("1500"));
        assertEquals(Duration.ofSeconds(90), Utilities.parseDuration("PT1M30S"));
        assertEquals(Duration.ofSeconds(2), Utilities.parseDuration(" 2 S "));
    }

    @Test
    @DisplayName("A duration in no known form is refused")
    void badDuration() {
        assertThrows(NumberFormatException.class, () -> Utilities.parseDuration("soon"));
        assertThrows(NumberFormatException.class, () -> Utilities.parseDuration("2h"));
    }

    @Test
    @DisplayName("Temperatures: numbers from 0 up; anything else is none")
    void temperatures() {
        assertEquals(0.0, Utilities.parseTemperature("0"));
        assertEquals(1.7, Utilities.parseTemperature(" 1.7 "));
        assertNull(Utilities.parseTemperature(""));
        assertNull(Utilities.parseTemperature("warm"));
        assertNull(Utilities.parseTemperature("-1"));
        assertNull(Utilities.parseTemperature("NaN"));
    }

    @Test
    @DisplayName("stash-in: story (also empty) or caller, any case, with or without the colon")
    void stashIn() {
        assertEquals(Constants.STORY_STASH, Utilities.stashPrefix(""));
        assertEquals(Constants.STORY_STASH, Utilities.stashPrefix("Story"));
        assertEquals(Constants.CALLER_STASH, Utilities.stashPrefix("caller:"));
        assertNull(Utilities.stashPrefix("disk"));
    }

    @Test
    @DisplayName("Model ids: the place is dropped; the default model has the bare key")
    void modelIds() {
        assertEquals("gpt", Utilities.shortId("caller:gpt"));
        assertEquals("gpt", Utilities.shortId("story:gpt"));
        assertEquals("magid-openai-pack/model", Utilities.modelKey(""));
        assertEquals("magid-openai-pack/model/gpt:status", Utilities.settingKey("gpt", "status"));
    }
}
