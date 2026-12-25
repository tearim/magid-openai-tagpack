package tagpacks.magid.openai.pack;

import com.fasterxml.jackson.databind.JsonNode;
import com.zarterstein.magid.api.tags.BadTagAttributeException;
import com.zarterstein.magid.api.tags.MagidAttribute;
import com.zarterstein.magid.api.tags.MagidXmlTag;
import com.zarterstein.magid.api.tags.MissingTagAttributeException;
import com.zarterstein.magid.api.tags.SemanticType;
import com.zarterstein.magid.api.tags.StoryNames;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagException;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.zarterstein.magid.api.tags.AttributeRequired.YES;
import static com.zarterstein.magid.api.tags.AttributeType.SWITCH;
import static com.zarterstein.magid.api.tags.AttributeUse.WRITES;

/**
 * {@code <oai-select>}: a model reads the player's input and picks one of the author's options; the option's value
 * goes into a symbol, and the story acts on it.
 * <pre>{@code
 * <oai-select input="{user.answer}" receiver="$verdict" model-id="judge">
 *     <oai-rule>Decide whether the answer is by a worthy person.</oai-rule>
 *     <oai-option value="worthy"   when="they think of others' happiness"/>
 *     <oai-option value="unworthy" when="they want things only for themselves"/>
 *     <oai-option value="unsure"   when="you can't tell, or they dodge the question" default="yes"/>
 *     <oai-flag   name="likes-food" when="the answer is about food or drink" receiver="$food"/>
 *     <oai-assess name="mood" one-of="calm, greedy, angry" ask="which mood speaks in this answer?" receiver="$mood"/>
 * </oai-select>
 * <if really="$({$verdict} == 'worthy')">
 *     <jump scene="throne-room"/>
 * </if>
 * }</pre>
 * <ul>
 *   <li>{@code receiver} (required): the symbol that gets the chosen option's {@code value};</li>
 *   <li>the other attributes ({@code input}, {@code rule}, {@code model-id}, …) and the children {@code <oai-rule>},
 *   {@code <oai-flag>} and {@code <oai-assess>} are those of every decision tag:
 *   {@link AbstractRuleBasedDecisionTag}.</li>
 * </ul>
 * <p><b>{@code <oai-option>}</b>, at least one:</p>
 * <ul>
 *   <li>{@code value}: what goes into {@code receiver} when the model picks this option; each value once;</li>
 *   <li>{@code when}: when the option fits, in plain words;</li>
 *   <li>{@code default="yes"} (Magid's yes/no rule): the option the model is told to pick when it is unsure; at
 *   most one.</li>
 * </ul>
 * <p>
 * It runs in an action or {@code <on-entry>} and prints nothing. If the answer can't be used, or the request fails,
 * no symbol is written (neither the receiver nor a flag or an assessment), so give {@code receiver} a value before the
 * tag if the story reads it afterwards.
 * </p>
 *
 * @author Mark-Marion Gondelman (Creator, Code)
 * @author Refactoring: Claude Code (human-supervised agentic refactoring: adapted from magid-ollama-pack, the chat
 *         route only)
 * @author JavaDocs: Claude Code (Model: claude-opus-5-5)
 */
@MagidXmlTag(target = "select", types = {SemanticType.DYNAMIC_GENERATOR})
@MagidAttribute(name = "receiver", required = YES, refersTo = StoryNames.SYMBOL, use = WRITES, evaluated = false,
                description = "The symbol that gets the value of the option the model picks")
@MagidAttribute(name = "value", on = "option", required = YES,
                description = "What goes into the receiver when the model picks this option")
@MagidAttribute(name = "when", on = "option", required = YES, description = "When the option fits, in plain words")
@MagidAttribute(name = "default", on = "option", type = SWITCH, defaultValue = "no",
                description = "The option the model picks when it is unsure; at most one")
public class SelectTag extends AbstractRuleBasedDecisionTag {

    /** The answer's key for the chosen option. */
    static final String CATEGORY = "category";

    /** Each option's value and when it fits, in the author's order. */
    private final Map<String, String> options = new LinkedHashMap<>();
    /** The option marked {@code default}; empty if none. */
    private String defaultOption = "";

    @Override
    protected String qualifiedNameOf(String name) {
        return "prompts/select." + name + ".prompt.txt";
    }

    @Override
    protected String builtInPrompt() {
        return Constants.DEFAULT_SELECT_PROMPT;
    }

    @Override
    protected Set<String> reservedKeys() {
        return Set.of(CATEGORY);
    }

    @Override
    public Map<String, String> process(TagElement element, String context) {
        prerequisites(element, context, List.of(this::requireReceiver));
        validateAndFillFlagsAndAssessments(element, Map.of(
                        prefix() + "rule", this::determineRule,
                        prefix() + "option", this::readOption),
                List.of(this::requireOptionsAndAddCategoryKey,
                        this::requireRule));
        buildChatSchema(List.of(this::addCategoryProperty));
        buildChatMessages(Map.of(
                "CATEGORIES", categoryText(options),
                "FALLBACK", defaultOption.isEmpty() ? "" : "If none fits, choose: " + defaultOption + "."));
        buildChatRequest();
        queryChatAndProcessResult(element);
        return Map.of();
    }

    /**
     * Reads the answer: {@code category} one of the options' values, then the flags and the assessments; writes them
     * only if all are valid.
     */
    @Override
    protected boolean updateSymbols(String raw) {
        JsonNode answer = parsedAnswer(raw, keys.size());
        if (answer == null) return false;
        Map<String, Object> values = new LinkedHashMap<>();             // receiver -> value, written at the end
        JsonNode category = answer.get(CATEGORY);
        if (category == null || !category.isTextual() || !options.containsKey(category.asText())) {
            return invalid("`" + CATEGORY + "` is not one of " + options.keySet());
        }
        values.put(element.attribute("receiver"), category.asText());
        if (!readFlagsAndAssessments(answer, values)) return false;
        values.forEach((symbol, value) -> tagContext.symbols().set(symbol, value));
        return true;
    }

    /** The symbol the chosen value goes into. */
    private void requireReceiver(TagElement element) {
        if (!element.hasAttribute("receiver")) {
            throw new MissingTagAttributeException(element, "receiver", "the symbol the model's decision goes into");
        }
    }

    /** Reads an {@code <oai-option>}: its value, when it fits, whether it is the default (at most one). */
    private void readOption(TagElement el) {
        String value = evaluated(el, "value");
        String isDefault = evaluated(el, "default");
        if (tagContext.isEnabled(isDefault.strip())) {
            if (!defaultOption.isEmpty()) {
                throw new BadTagAttributeException(el, "default", "only one option may be the default");
            }
            defaultOption = value;
        }
        if (options.putIfAbsent(value, evaluated(el, "when")) != null) {
            throw new BadTagAttributeException(el, "value", "two options have the value `" + value + "`");
        }
    }

    /** At least one option; {@code category} is the answer's first key. */
    private void requireOptionsAndAddCategoryKey() {
        if (options.isEmpty()) {
            throw new TagException("`" + element.name() + "` needs at least one <" + prefix() + "option>", element);
        }
        keys.add(CATEGORY);
    }

    /** {@code category}: one of the options' values. */
    private void addCategoryProperty(JsonObjectSchema.Builder schema) {
        schema.addEnumProperty(CATEGORY, new ArrayList<>(options.keySet()));
    }

    private String categoryText(Map<String, String> options) {
        StringBuilder sb = new StringBuilder();
        sb.append("CATEGORY NAMES ARE GIVEN AS ``name``.\n");
        for (Map.Entry<String, String> entry : options.entrySet()) {
            sb.append("CATEGORY: ``").append(entry.getKey()).append("`` WHEN THIS IS MOST LIKELY: ")
                    .append(entry.getValue()).append("\n");
        }
        return sb.toString();
    }
}
