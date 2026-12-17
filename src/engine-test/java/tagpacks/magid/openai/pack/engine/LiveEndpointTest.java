package tagpacks.magid.openai.pack.engine;

import com.zarterstein.magid.ParametrizedInvocation;
import com.zarterstein.magid.SceneStager;
import com.zarterstein.magid.StoryCommands;
import com.zarterstein.magidml.XmlBundleLoader;
import com.zarterstein.magidml.tagpacks.PackDiscovery;
import com.zarterstein.magidml.tagpacks.PackReport;
import com.zarterstein.magidml.tagpacks.PackSource;
import com.zarterstein.magidml.tagpacks.TagPack;
import com.zarterstein.magidml.tagpacks.TagPackRegistry;
import com.zarterstein.storyserver.plugins.PluginDirectory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The pack in the engine against a real OpenAI-compatible endpoint. Runs only when asked, with the endpoint in system
 * properties:
 * <pre>{@code
 * mvn test -Dtest=LiveEndpointTest -Doai.live.url=http://localhost:11434/v1 -Doai.live.type=local -Doai.live.model=qwen3.5:4b \
 *          -Doai.live.reasoning=none
 * mvn test -Dtest=LiveEndpointTest -Doai.live.url=https://api.openai.com/v1 -Doai.live.model=gpt-4o-mini \
 *          -Doai.live.key=openai-main -Dmagid.plugin.magid-openai-pack.openai-main=sk-...
 * }</pre>
 * {@code oai.live.type} defaults to {@code openai}; {@code oai.live.reasoning} is the model's
 * {@code reasoning-effort} ({@code none} for a thinking model on Ollama); {@code oai.live.key} names the key in the pack's settings (as a
 * story's {@code api-key} would). {@code -Doai.live.example=true} also plays {@code examples/butler} (it talks to a
 * local Ollama).
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (human-supervised agentic implementation)
 */
@EnabledIfSystemProperty(named = "oai.live.url", matches = ".+")
class LiveEndpointTest {

    private static final Path BUILD = Path.of("target");
    private static final Path STORIES = Path.of("src/engine-test/resources/stories");
    private static final String PACK_ID = "magid-openai-pack";

    @TempDir
    Path plugins;
    @TempDir
    Path storyDir;

    private Map<String, TagPack> savedPacks;
    private PluginDirectory directory;
    private SceneStager stager;

    @BeforeEach
    void installPack() throws IOException {
        savedPacks = TagPackRegistry.getTagPacks();
        Path pack = plugins.resolve(PACK_ID);
        copy(BUILD.resolve("classes"), pack.resolve("classes"));
        copy(BUILD.resolve("lib"), pack.resolve("lib"));
        directory = PluginDirectory.open(plugins, LiveEndpointTest.class.getClassLoader());
        List<PackSource> sources = directory.tagPacks().stream()
                .map(p -> new PackSource(p.location().toString(), p.attributes(), directory.packLoader(p),
                        p.classNames()))
                .toList();
        List<PackReport> reports = PackDiscovery.discover(sources);
        PackDiscovery.requireValid(reports);
        PackDiscovery.install(reports);
        XmlBundleLoader.suppressInfoLogs();
    }

    @AfterEach
    void uninstallPack() throws IOException {
        TagPackRegistry.setTagPacks(savedPacks);
        if (directory != null) directory.close();
    }

    private static void copy(Path from, Path to) throws IOException {
        try (Stream<Path> files = Files.walk(from)) {
            for (Path file : files.toList()) {
                Path target = to.resolve(from.relativize(file).toString());
                if (Files.isDirectory(file)) Files.createDirectories(target);
                else Files.copy(file, target);
            }
        }
    }


    private String play(String command) {
        Object payload = stager.play(StoryCommands.singleRun(new ParametrizedInvocation(command, new HashMap<>())))
                .payload();
        return payload == null ? "" : payload.toString();
    }

    /** Loads {@code live.xml} with the endpoint of the system properties. */
    private void loadLiveStory() throws IOException {
        String key = System.getProperty("oai.live.key", "");
        String story = Files.readString(STORIES.resolve("live.xml"))
                .replace("%%URL%%", System.getProperty("oai.live.url"))
                .replace("%%TYPE%%", System.getProperty("oai.live.type", "openai"))
                .replace("%%MODEL%%", System.getProperty("oai.live.model", "gpt-4o-mini"))
                .replace("%%REASONING%%", System.getProperty("oai.live.reasoning", ""))
                .replace("%%KEY%%", key.isEmpty() ? "" : "api-key=\"" + key + "\"");
        Path file = storyDir.resolve("live.xml");
        Files.writeString(file, story);
        stager = new SceneStager();
        new XmlBundleLoader(file.toAbsolutePath().toString(), "localhost", stager).parseXmlAndPrepareServer();
        stager.jumpTo("start");
    }

    @Test
    @DisplayName("A real endpoint answers <oai-reply>: SUCCESS, an answer with a 5 in it")
    void liveReply() throws IOException {
        loadLiveStory();

        String opening = play("");
        assertTrue(opening.contains("STATUS: OK_STREAMING"), opening);
        String turn = play("ask");
        System.out.println("[live] " + turn.replaceAll("\\s+", " "));
        assertTrue(turn.contains("HOW: SUCCESS"), turn);
        assertTrue(turn.matches("(?s).*ANSWER: \\[[^\\]]*5[^\\]]*\\].*"), turn);
    }

    @Test
    @DisplayName("A real endpoint decides: <oai-select> with a flag and an assessment, <oai-filter> opening a choice")
    void liveDecisions() throws IOException {
        loadLiveStory();
        play("");

        String decided = play("decide");
        System.out.println("[live decide] " + decided.replaceAll("\\s+", " "));
        assertTrue(decided.contains("VERDICT: kind CHILD: true WARMTH: "), decided);

        String triaged = play("triage");
        System.out.println("[live triage] " + triaged.replaceAll("\\s+", " "));
        assertTrue(triaged.contains("DOORS: 1,0,0;;0,0,0"), triaged);
        assertTrue(play("").contains("\"command-name\":\"vault\""));
    }

    @Test
    @EnabledIfSystemProperty(named = "oai.live.example", matches = "true")
    @DisplayName("The example story's butler answers a prepared question in character")
    void liveExample() {
        stager = new SceneStager();
        new XmlBundleLoader(Path.of("examples/butler/butler.xml").toAbsolutePath().toString(), "localhost", stager)
                .parseXmlAndPrepareServer();
        stager.jumpTo("door");

        String opening = play("");
        assertFalse(opening.contains("can't speak"), opening);
        String turn = play("q1");
        System.out.println("[live example] " + turn.replaceAll("\\s+", " "));
        assertTrue(turn.contains("Who lives here?"), turn);
        assertFalse(turn.contains("Hobbs only bows"), turn);
    }
}
