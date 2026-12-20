package tagpacks.magid.openai.pack.engine;

import com.sun.net.httpserver.HttpServer;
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
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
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

    /** Where a story written by {@link #storyFor} lives: the engine reads a story's whole directory as its bundle. */
    @TempDir
    Path storyDir;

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
        loadFile(STORIES.resolve(story));
    }

    private void loadFile(Path story) {
        stager = new SceneStager();
        new XmlBundleLoader(story.toAbsolutePath().toString(), "localhost", stager).parseXmlAndPrepareServer();
        stager.jumpTo("start");
    }

    /**
     * Starts a fake OpenAI-compatible endpoint on a free local port that answers every chat with {@code answer} and
     * records the requests' bodies.
     */
    private static HttpServer fakeEndpoint(String answer, List<String> bodies) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = ("{\"id\":\"c1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"m\","
                    + "\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\","
                    + "\"content\":\"" + answer.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}}],\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,"
                    + "\"total_tokens\":2}}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        return server;
    }

    /** Writes the story with the fake endpoint's address in place of {@code %%URL%%}. */
    private Path storyFor(String story, HttpServer server) throws IOException {
        String text = Files.readString(STORIES.resolve(story))
                .replace("%%URL%%", "http://127.0.0.1:" + server.getAddress().getPort());
        Path file = storyDir.resolve(story);
        Files.writeString(file, text);
        return file;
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
        for (String tag : List.of("persona", "provider", "cfg", "reset-model-info", "reply", "select",
                "filter")) {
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
    @DisplayName("<oai-provider> and <oai-cfg> in on-entry: a usable model is OK_STREAMING, one without url ERROR")
    void providerAndConfig() {
        load("config.xml");

        String turn = play("");
        assertTrue(turn.contains("CLERK: OK_STREAMING"), turn);
        assertTrue(turn.contains("BROKEN: ERROR"), turn);
    }

    @Test
    @DisplayName("Without a prefix (as=\"none\"), <cfg> configures a model beside the story's own <config>")
    void configWithoutPrefix() {
        load("no-prefix.xml");

        String turn = play("");
        assertTrue(turn.contains("CLERK: OK_STREAMING"), turn);
        assertTrue(turn.contains("BROKEN: ERROR"), turn);
    }

    // ---- replies ----

    @Test
    @DisplayName("<oai-reply> in a description shows the endpoint's answer, sent with guideline, persona and fence")
    void replyInDescription() throws IOException {
        List<String> bodies = new CopyOnWriteArrayList<>();
        HttpServer server = fakeEndpoint("Good evening, I am the butler.", bodies);
        try {
            loadFile(storyFor("reply.xml", server));

            String turn = play("");
            assertTrue(turn.contains("REPLY: Good evening, I am the butler."), turn);
            assertFalse(bodies.isEmpty(), "precondition: the endpoint was asked");
            String body = bodies.getLast();
            assertTrue(body.contains("Do not use markdown.; You are a butler."), body);
            assertTrue(body.contains("<<<INPUT "), body);
            assertTrue(body.contains("Who are you?"), body);
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("<oai-reply receiver> in an action stores the answer silently; the story shows it itself")
    void replyInActionWithReceiver() throws IOException {
        HttpServer server = fakeEndpoint("A long hall.", new CopyOnWriteArrayList<>());
        try {
            loadFile(storyFor("reply.xml", server));
            play("");

            String turn = play("ask");
            assertTrue(turn.contains("STORED: A long hall. (SUCCESS)"), turn);
        } finally {
            server.stop(0);
        }
    }

    // ---- decisions ----

    @Test
    @DisplayName("<oai-select> in an action asks for a JSON answer and writes the chosen value")
    void selectInAction() throws IOException {
        List<String> bodies = new CopyOnWriteArrayList<>();
        HttpServer server = fakeEndpoint("{\"category\":\"worthy\"}", bodies);
        try {
            loadFile(storyFor("decide.xml", server));
            play("");

            String turn = play("judge");
            assertTrue(turn.contains("VERDICT: worthy"), turn);
            assertTrue(bodies.getLast().contains("\"json_schema\""), bodies.getLast());
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("<oai-filter> shows a hidden choice of the scene, and the story reads its counts")
    void filterShowsAChoice() throws IOException {
        HttpServer server = fakeEndpoint("{\"c1\":\"show\"}", new CopyOnWriteArrayList<>());
        try {
            loadFile(storyFor("decide.xml", server));
            String opening = play("");
            assertTrue(opening.contains("\"command-name\":\"triage\""), opening);
            assertFalse(opening.contains("\"command-name\":\"secret\""), opening);

            String turn = play("triage");
            assertTrue(turn.contains("DOORS: 1,0,0;;0,0,0"), turn);
            String scene = play("");
            assertTrue(scene.contains("\"command-name\":\"secret\""), scene);
        } finally {
            server.stop(0);
        }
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
