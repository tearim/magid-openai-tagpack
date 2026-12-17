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
 * The pack in the real engine, as a server runs it: this module's {@code target/classes} and {@code target/lib} are
 * copied into a plugin directory as a directory pack, read by {@link PluginDirectory} (the pack gets its own class
 * loader), checked and installed by {@link PackDiscovery}, and the stories in {@code src/engine-test/resources/stories}
 * are played.
 * <p>
 * Runs in the Maven profile {@code engine}, which turns itself on where the engine is in the local Maven repository.
 * </p>
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (human-supervised agentic implementation, after magid-math's story test)
 */
class OpenAiStoryTest {

    private static final Path BUILD = Path.of("target");
    private static final Path STORIES = Path.of("src/engine-test/resources/stories");
    private static final String PACK_ID = "magid-openai-pack";

    @TempDir
    Path plugins;

    private Map<String, TagPack> savedPacks;
    private PluginDirectory directory;
    private SceneStager stager;

    @BeforeEach
    void installPack() throws IOException {
        savedPacks = TagPackRegistry.getTagPacks();
        Path pack = plugins.resolve(PACK_ID);
        assertTrue(Files.isRegularFile(BUILD.resolve("classes/META-INF/MANIFEST.MF")),
                "precondition: the pack is built, with its manifest in target/classes");
        assertTrue(Files.isDirectory(BUILD.resolve("lib")), "precondition: the pack's dependencies are in target/lib");
        copy(BUILD.resolve("classes"), pack.resolve("classes"));
        copy(BUILD.resolve("lib"), pack.resolve("lib"));
        directory = PluginDirectory.open(plugins, OpenAiStoryTest.class.getClassLoader());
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

    /** Copies a directory of the build into the pack. */
    private static void copy(Path from, Path to) throws IOException {
        try (Stream<Path> files = Files.walk(from)) {
            for (Path file : files.toList()) {
                Path target = to.resolve(from.relativize(file).toString());
                if (Files.isDirectory(file)) Files.createDirectories(target);
                else Files.copy(file, target);
            }
        }
    }

    private void load(String story) {
        stager = new SceneStager();
        new XmlBundleLoader(STORIES.resolve(story).toAbsolutePath().toString(), "localhost", stager)
                .parseXmlAndPrepareServer();
        stager.jumpTo("start");
    }

    /** Plays a command (empty: show the scene) and returns the turn's payload as text. */
    private String play(String command) {
        Object payload = stager.play(StoryCommands.singleRun(new ParametrizedInvocation(command, new HashMap<>())))
                .payload();
        return payload == null ? "" : payload.toString();
    }

    // ---- discovery ----

    @Test
    @DisplayName("The engine accepts the pack under the prefix oai, with its tags")
    void packIsDiscovered() {
        TagPack pack = TagPackRegistry.getTagPack(PACK_ID);

        assertNotNull(pack);
        assertEquals("oai", pack.getPrefix());
        for (String tag : List.of("persona", "provider", "config", "reset-model-info")) {
            assertNotNull(pack.getTag(tag), tag);
        }
    }

    @Test
    @DisplayName("The pack's classes come from its own loader, not the test class path")
    void classesFromPackLoader() {
        Class<?> persona = TagPackRegistry.getTagPack(PACK_ID).getTag("persona").tagClass();

        assertSame(directory.packLoader(directory.tagPacks().getFirst()), persona.getClassLoader());
    }

    // ---- providers and models ----

    @Test
    @DisplayName("<oai-provider> and <oai-config> in on-entry: a usable model is OK_STREAMING, one without url ERROR")
    void providerAndConfig() {
        load("config.xml");

        String turn = play("");
        assertTrue(turn.contains("CLERK: OK_STREAMING"), turn);
        assertTrue(turn.contains("BROKEN: ERROR"), turn);
    }

    // ---- persona ----

    @Test
    @DisplayName("<oai-persona> in on-entry keeps its evaluated rule, which the description prints")
    void personaInOnEntry() {
        load("persona.xml");

        String turn = play("");
        assertTrue(turn.contains("PERSONA: You are a butler. You answer politely."), turn);
    }

    @Test
    @DisplayName("A persona defined again with the same id has the new rule")
    void personaDefinedAgain() {
        load("persona.xml");
        play("");

        String turn = play("stern");
        assertTrue(turn.contains("NOW: You are a stern butler."), turn);
    }

    @Test
    @DisplayName("Under the story's own prefix the tag reads <ai-persona>")
    void personaUnderAnotherPrefix() {
        load("prefix.xml");

        String turn = play("");
        assertTrue(turn.contains("PERSONA: You are a clerk."), turn);
    }
}
