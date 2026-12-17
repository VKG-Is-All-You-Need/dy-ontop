package it.unibz.inf.ontop.action;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import it.unibz.inf.ontop.utils.R2RMLIRISafeEncoder;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.model.vocabulary.XSD;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static it.unibz.inf.ontop.action.TurtleActions.require;
import static it.unibz.inf.ontop.action.YamlActionMappings.fields;
import static it.unibz.inf.ontop.action.YamlActionMappings.required;
import static it.unibz.inf.ontop.action.YamlActionMappings.text;

/** Deployment-owned names and workflow rules. Business shapes and roles still come from the Action registry. */
public final class WorkflowConfiguration {
    final String ontology;
    final Map<String, Alias> actions;
    final Map<String, Agent> agents;
    final Map<String, Automation> automations;

    private WorkflowConfiguration(String ontology, Map<String, Alias> actions, Map<String, Agent> agents,
                                  Map<String, Automation> automations) {
        this.ontology = ontology;
        this.actions = Map.copyOf(actions);
        this.agents = Map.copyOf(agents);
        this.automations = Map.copyOf(automations);
    }

    public static WorkflowConfiguration load(InputStream input, ActionRegistry registry) throws IOException {
        JsonNode root = YamlActionMappings.read(input);
        fields(root, "schemaVersion", "ontology", "actionTypes", "agents", "automations");
        require(YamlActionMappings.integer(root, "schemaVersion") == 1, "Unsupported workflow schemaVersion");
        String ontology = name(text(root, "ontology"));
        var actions = new LinkedHashMap<String, Alias>();
        entries(required(root, "actionTypes")).forEachRemaining(entry -> {
            var node = entry.getValue();
            fields(node, "actionIri", "actionVersion", "objectType", "targetParameter", "targetIriTemplate", "parameterDefaults");
            var type = registry.describe(text(node, "actionIri"), text(node, "actionVersion"))
                    .orElseThrow(() -> new IllegalArgumentException("Unknown published Action " + entry.getKey()));
            String apiName = name(entry.getKey());
            var alias = new Alias(apiName, type, name(text(node, "objectType")), name(text(node, "targetParameter")),
                    text(node, "targetIriTemplate"), node.path("parameterDefaults"));
            actions.put(apiName, alias);
        });
        require(!actions.isEmpty(), "Expected at least one actionTypes entry");

        var agents = new LinkedHashMap<String, Agent>();
        entries(root.path("agents")).forEachRemaining(entry -> {
            var node = entry.getValue();
            fields(node, "actionType", "roles", "actionInputs");
            String apiName = name(entry.getKey());
            Alias action = existing(actions, text(node, "actionType"));
            JsonNode rolesNode = required(node, "roles");
            require(rolesNode.isArray() && !rolesNode.isEmpty(), "An agent must have caller roles");
            var roles = new LinkedHashSet<String>();
            for (JsonNode value : rolesNode) {
                String role = text(value);
                require(role.matches("[A-Za-z_][A-Za-z0-9_.:-]{0,63}") && roles.add(role), "Invalid or duplicate agent role");
            }
            Map<String, Value> inputs = action.inputs(node.path("actionInputs"), false);
            action.requireInputs(inputs);
            agents.put(apiName, new Agent(action, roles, inputs, signature(action, inputs, new java.util.TreeSet<>(roles).toString())));
        });

        var automations = new LinkedHashMap<String, Automation>();
        entries(root.path("automations")).forEachRemaining(entry -> {
            var node = entry.getValue();
            fields(node, "enabled", "trigger", "condition", "effect");
            String apiName = name(entry.getKey());
            JsonNode enabled = required(node, "enabled");
            require(enabled.isBoolean(), "Automation enabled must be a boolean");
            var trigger = required(node, "trigger");
            fields(trigger, "type", "actionType");
            require(text(trigger, "type").equals("objectAdded"), "Automation trigger must use objectAdded");
            Alias source = alias(actions, text(trigger, "actionType"));
            require(source.creates(), "objectAdded must reference a creating Action");
            var effect = required(node, "effect");
            fields(effect, "type", "actionType", "actionInputs");
            require(text(effect, "type").equals("action"), "Automation effect must use action");
            Alias action = existing(actions, text(effect, "actionType"));
            require(source.sameTarget(action), "Trigger and effect must use the same target identity");
            Long minimum = threshold(node.path("condition"), source);
            Map<String, Value> inputs = action.inputs(effect.path("actionInputs"), false);
            action.requireInputs(inputs);
            String revision = signature(action, inputs, source.type.getActionIri(), source.type.getActionVersion(),
                    source.template, String.valueOf(minimum));
            automations.put(apiName, new Automation(apiName, enabled.booleanValue(), source, action, inputs, minimum, revision));
        });
        return new WorkflowConfiguration(ontology, actions, agents, automations);
    }

    private static java.util.Iterator<Map.Entry<String, JsonNode>> entries(JsonNode root) {
        require(root.isMissingNode() || root.isObject(), "Expected a named configuration object");
        return root.fields();
    }

    private static Alias alias(Map<String, Alias> actions, String name) {
        Alias action = actions.get(name);
        require(action != null, "Unknown actionType " + name);
        return action;
    }

    private static Alias existing(Map<String, Alias> actions, String name) {
        Alias action = alias(actions, name);
        require(!action.creates(), "Expected an existing-object Action for " + name);
        return action;
    }

    private static Long threshold(JsonNode condition, Alias source) {
        if (condition.isMissingNode()) return null;
        fields(condition, "minimumPrimaryKey");
        JsonNode minimum = required(condition, "minimumPrimaryKey");
        require(XSD.INTEGER.stringValue().equals(source.type.targetKey().getDatatype())
                && minimum.isIntegralNumber() && minimum.canConvertToLong(), "Condition requires a long integer primary key");
        return minimum.longValue();
    }

    private static String name(String value) {
        require(value.matches("[A-Za-z][A-Za-z0-9_-]{0,63}"), "Invalid public API name " + value);
        return value;
    }

    private static String signature(Alias action, Map<String, Value> inputs, String... extras) {
        var parts = new ArrayList<>(List.of(action.name, action.type.getActionIri(), action.type.getActionVersion(), action.template));
        parts.addAll(List.of(extras));
        new TreeMap<>(inputs).forEach((name, value) -> {
            parts.add(name);
            parts.add(value.stringValue());
        });
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static final class Alias {
        final String name;
        final ActionRegistry.ActionType type;
        final String objectType;
        final String targetParameter;
        final String template;
        final Map<String, Value> defaults;
        final String legacyRevision;
        private final Map<String, ActionRegistry.Parameter> inputSchema;

        Alias(String name, ActionRegistry.ActionType type, String objectType, String targetParameter, String template,
              JsonNode defaults) {
            this.name = name;
            this.type = type;
            this.objectType = objectType;
            this.targetParameter = targetParameter;
            this.template = template;
            var schema = new LinkedHashMap<String, ActionRegistry.Parameter>();
            type.getInputs().forEach(parameter -> schema.put(parameter.getName(), parameter));
            this.inputSchema = Map.copyOf(schema);
            require(template.matches("[^{}]+/\\{tenant}/\\{key}")
                    && URI.create(template.replace("{tenant}", "tenant").replace("{key}", "key")).isAbsolute(),
                    "Expected an absolute targetIriTemplate ending in /{tenant}/{key}");
            if (creates()) {
                require(type.targetKey().getName().equals(targetParameter) && type.creationIriTemplate().orElseThrow().equals(template),
                        "Creation alias must match the existing Action key and IRI template");
            } else {
                require(!inputSchema.containsKey(targetParameter), "Target parameter overlaps an Action input");
            }
            require(!defaults.has(targetParameter), "The target parameter cannot have a default");
            this.defaults = inputs(defaults, false);
            this.legacyRevision = signature(this, Map.of(), targetParameter);
        }

        boolean creates() { return type.getTargetMode().equals("CREATE"); }

        boolean sameTarget(Alias other) {
            return type.getTargetClass().equals(other.type.getTargetClass()) && objectType.equals(other.objectType)
                    && template.equals(other.template) && java.util.Objects.equals(type.targetKey().getDatatype(), other.type.targetKey().getDatatype());
        }

        String target(ActionPrincipal principal, Value key) {
            return template.replace("{tenant}", R2RMLIRISafeEncoder.encode(principal.getTenantId()))
                    .replace("{key}", R2RMLIRISafeEncoder.encode(key.stringValue()));
        }

        Optional<Value> keyForTarget(ActionPrincipal principal, String target) {
            String prefix = template.replace("{tenant}", R2RMLIRISafeEncoder.encode(principal.getTenantId()))
                    .replace("{key}", "");
            if (!target.startsWith(prefix)) return Optional.empty();
            try {
                Value key = type.targetKey().parse(R2RMLIRISafeEncoder.decode(target.substring(prefix.length())));
                return target(principal, key).equals(target) ? Optional.of(key) : Optional.empty();
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }

        String reviewRevision(ActionPrincipal principal, String target, Map<String, Value> inputs) {
            return signature(this, inputs, targetParameter, target, principal.getActorId());
        }

        List<String> missingInputs(Map<String, Value> values) {
            return type.getInputs().stream().filter(parameter -> parameter.isRequired() && !values.containsKey(parameter.getName()))
                    .map(ActionRegistry.Parameter::getName).collect(Collectors.toUnmodifiableList());
        }

        Value key(JsonNode node) { return scalar(type.targetKey(), node); }

        Map<String, Value> inputs(JsonNode parameters, boolean hasTarget) {
            var converted = new LinkedHashMap<String, Value>();
            entries(parameters).forEachRemaining(entry -> {
                String name = entry.getKey();
                if (hasTarget && name.equals(targetParameter) && !creates()) return;
                var definition = inputSchema.get(name);
                require(definition != null, "Unknown Action parameter " + name);
                if (!entry.getValue().isNull()) converted.put(name, scalar(definition, entry.getValue()));
            });
            return Map.copyOf(converted);
        }

        void requireInputs(Map<String, Value> inputs) {
            inputSchema.values().forEach(parameter -> require(!parameter.isRequired() || inputs.containsKey(parameter.getName()),
                    "Missing required Action input " + parameter.getName()));
        }

        private static Value scalar(ActionRegistry.Parameter parameter, JsonNode node) {
            require(node != null && !node.isNull(), "Missing Action input " + parameter.getName());
            String datatype = parameter.getDatatype();
            if (XSD.BOOLEAN.stringValue().equals(datatype)) {
                require(node.isBoolean(), "Expected a boolean for " + parameter.getName());
            } else if (XSD.INTEGER.stringValue().equals(datatype)) {
                require(node.isIntegralNumber() || node.isTextual() && node.textValue().matches("[+-]?[0-9]+"),
                        "Expected an integer for " + parameter.getName());
            } else if (XSD.DECIMAL.stringValue().equals(datatype)) {
                require(node.isNumber() || node.isTextual(), "Expected a decimal for " + parameter.getName());
                if (node.isNumber()) return parameter.parse(node.decimalValue().toPlainString());
            } else {
                require(node.isTextual(), "Expected text for " + parameter.getName());
            }
            return parameter.parse(node.asText());
        }

        JsonNode primaryKey(Value value) {
            if (XSD.INTEGER.stringValue().equals(type.targetKey().getDatatype())) {
                var integer = new java.math.BigInteger(value.stringValue());
                if (integer.abs().bitLength() <= 53) return JsonNodeFactory.instance.numberNode(integer);
            }
            return JsonNodeFactory.instance.textNode(value.stringValue());
        }
    }

    static final class Agent {
        final Alias action;
        final Set<String> roles;
        final Map<String, Value> inputs;
        final String revision;

        Agent(Alias action, Set<String> roles, Map<String, Value> inputs, String revision) {
            this.action = action;
            this.roles = Set.copyOf(roles);
            this.inputs = inputs;
            this.revision = revision;
        }
    }

    static final class Automation {
        final String name;
        final boolean enabled;
        final Alias source;
        final Alias action;
        final Map<String, Value> inputs;
        final Long minimumPrimaryKey;
        final String revision;

        Automation(String name, boolean enabled, Alias source, Alias action, Map<String, Value> inputs,
                   Long minimumPrimaryKey, String revision) {
            this.name = name;
            this.enabled = enabled;
            this.source = source;
            this.action = action;
            this.inputs = inputs;
            this.minimumPrimaryKey = minimumPrimaryKey;
            this.revision = revision;
        }
    }
}
