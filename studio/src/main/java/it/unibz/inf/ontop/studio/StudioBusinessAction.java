package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.UUID;
import java.util.function.Consumer;

import static it.unibz.inf.ontop.studio.StudioDesktopWindow.stacked;
import static it.unibz.inf.ontop.studio.StudioDesktopWindow.vertical;
import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;
import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

final class StudioBusinessAction {
    private static final String ID = "studio.business.action.";
    private static final String XSD = "http://www.w3.org/2001/XMLSchema#";
    private final StudioWorkspaceSession owner;
    private final StudioBusinessClient client;
    private final ResourceBundle messages = ResourceBundle.getBundle("dyontop.studio.action", Locale.getDefault());
    private Submission active;

    StudioBusinessAction(StudioWorkspaceSession owner, StudioBusinessClient client) {
        this.owner = owner;
        this.client = client;
    }

    boolean hasPending() {
        return active != null && active.pending != null;
    }

    boolean canClose() {
        if (!hasPending()) return true;
        owner.message(t("uncertain"), true);
        return false;
    }

    void open(StudioProject project, String iri, String title, JsonNode suggestion, Consumer<ObjectNode> finished) {
        if (active != null || owner.busy()) return;
        JsonNode type = suggestion.path("actionType");
        String target = type.path("targetParameter").asText();
        String status = suggestion.path("status").asText();
        if (!project.action().equals(type.path("apiName").asText())
                || !suggestion.path("parameters").path(target).isValueNode()
                || suggestion.path("parameters").path(target).isNull()
                || !type.path("parameters").isArray()) {
            owner.message(t("unavailable"), true);
            return;
        }
        if ("BLOCKED".equals(status)) {
            owner.message(ruleMessage(suggestion.path("message").asText(), project), true);
            return;
        }
        if (!"READY".equals(status) && !"INPUT_REQUIRED".equals(status)) {
            owner.message(t("unavailable"), true);
            return;
        }
        active = new Submission(project, title, suggestion, finished);
        active.dialog.setVisible(true);
        active = null;
    }

    private final class Submission {
        private final StudioProject project;
        private final String objectTitle;
        private final JsonNode suggestion;
        private final Consumer<ObjectNode> finished;
        private final JDialog dialog;
        private final JTextArea feedback = paragraph("", TEXT);
        private final JScrollPane feedbackScroll = scroll(feedback);
        private final JButton review = button(ID + "submit", t("review"), true);
        private final JButton retry = button(ID + "retry", t("retry"), true);
        private final JButton cancel = button(ID + "cancel", t("cancel"), false);
        private final JButton saveSkill = quietButton(ID + "saveSkill", owner.text.get("skill.saveAction"));
        private final ArrayList<Field> fields = new ArrayList<>();
        private ObjectNode pending;
        private boolean running;
        private boolean uncertain;

        Submission(StudioProject project, String objectTitle, JsonNode suggestion, Consumer<ObjectNode> finished) {
            this.project = project;
            this.objectTitle = objectTitle;
            this.suggestion = suggestion;
            this.finished = finished;
            dialog = new JDialog(owner.window(), project.actionLabel(), true);
            dialog.setName(ID + "form");
            dialog.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
            dialog.addWindowListener(new WindowAdapter() {
                @Override public void windowClosing(WindowEvent e) { close(); }
            });

            var form = vertical(PANEL);
            var heading = literalLabel(t("target", objectTitle));
            stacked(form, heading, 16);
            JsonNode type = suggestion.path("actionType");
            String target = type.path("targetParameter").asText();
            for (JsonNode schema : type.path("parameters")) {
                String name = schema.path("name").asText();
                if (target.equals(name)) continue;
                var field = new Field(schema, suggestion.path("parameters").path(name));
                fields.add(field);
                stacked(form, field.row, 12);
            }
            var scroll = new JScrollPane(form);
            scroll.setBorder(null);
            scroll.setPreferredSize(new Dimension(510, Math.min(380, 62 + fields.size() * 80)));
            feedback.setName(ID + "feedback");
            feedback.setRows(3);
            retry.setVisible(false);
            var commands = panel(new FlowLayout(FlowLayout.TRAILING, 8, 0), PANEL);
            saveSkill.setVisible(!type.path("actionVersion").asText().isBlank());
            commands.add(saveSkill);
            commands.add(cancel);
            commands.add(review);
            commands.add(retry);
            var bottom = vertical(PANEL);
            feedbackScroll.setPreferredSize(new Dimension(510, 64));
            feedbackScroll.setVisible(false);
            stacked(bottom, feedbackScroll, 8);
            stacked(bottom, commands, 0);
            var body = panel(new BorderLayout(0, 8), PANEL);
            body.setBorder(pad(20, 22));
            body.add(scroll, BorderLayout.CENTER);
            body.add(bottom, BorderLayout.SOUTH);
            dialog.setContentPane(body);
            dialog.getRootPane().setDefaultButton(review);
            dialog.pack();
            dialog.setLocationRelativeTo(owner.window());

            review.addActionListener(event -> validate());
            retry.addActionListener(event -> execute());
            cancel.addActionListener(event -> close());
            saveSkill.addActionListener(event -> {
                try {
                    owner.saveBusinessSkill(StudioBusinessSkill.Binding.published(project, type), project.actionLabel(),
                            owner.profile() == null ? project.workspace() : owner.workspaceDraft());
                } catch (IllegalArgumentException invalid) { feedback(t("unavailable")); }
            });
        }

        private void close() {
            if (!running && pending == null) dialog.dispose();
        }

        private void feedback(String message) {
            feedback.setText(message);
            boolean visible = !message.isBlank();
            if (visible != feedbackScroll.isVisible()) {
                feedbackScroll.setVisible(visible);
                dialog.pack();
            }
        }

        private void controls() {
            boolean editable = !running && pending == null;
            for (Field field : fields) field.editable(editable);
            review.setVisible(pending == null);
            review.setEnabled(editable);
            cancel.setEnabled(editable);
            saveSkill.setEnabled(editable);
            retry.setVisible(!running && pending != null);
            dialog.getRootPane().setDefaultButton(pending == null ? review : retry);
        }

        private void validate() {
            if (running || pending != null || owner.busy()) return;
            var request = JSON.createObjectNode().put("ontology", project.ontology()).put("action", project.action());
            String target = suggestion.path("actionType").path("targetParameter").asText();
            var parameters = request.putObject("parameters");
            parameters.set(target, suggestion.path("parameters").path(target));
            for (Field field : fields) {
                try {
                    field.write(parameters);
                } catch (IllegalArgumentException e) {
                    feedback(t("invalid", field.caption, field.hint));
                    field.editor.requestFocusInWindow();
                    return;
                }
            }
            running = true;
            controls();
            feedback(t("checking"));
            owner.work(t("checking"), trace -> client.action(project, request, trace), false, result -> {
                running = false;
                String revision = result.path("actionRevision").asText();
                String version = result.path("reviewedVersion").asText();
                if (!result.path("ok").asBoolean() || !revision.matches("[A-Za-z0-9_-]{43}")
                        || !version.matches("[0-9]{1,19}")) {
                    feedback(failure(result, project));
                    controls();
                    return;
                }
                if ("READY".equals(suggestion.path("status").asText())
                        && !version.equals(suggestion.path("reviewedVersion").asText())) {
                    owner.message(t("changed"), true);
                    dialog.dispose();
                    finished.accept(JSON.createObjectNode().put("ok", false).put("stale", true));
                    return;
                }
                controls();
                feedback("");
                if (!confirm(parameters)) return;
                pending = request.put("execute", true).put("key", UUID.randomUUID().toString())
                        .put("actionRevision", revision).put("reviewedVersion", version);
                execute();
            });
        }

        private boolean confirm(ObjectNode parameters) {
            var summary = new StringBuilder(t("confirm.body", project.actionLabel(), objectTitle));
            for (Field field : fields) {
                JsonNode value = parameters.path(field.name);
                if (!value.isMissingNode()) {
                    String display = value.isBoolean() ? t(value.booleanValue() ? "yes" : "no") : value.asText();
                    summary.append('\n').append(t("confirm.field", field.caption, display));
                }
            }
            var content = paragraph(summary.toString(), TEXT);
            content.setColumns(48);
            content.setRows(Math.min(12, 3 + fields.size()));
            var confirmation = new JDialog(dialog, t("confirm.title"), true);
            confirmation.setName(ID + "confirmation");
            confirmation.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            var submit = button(ID + "confirm", t("confirm"), true);
            var back = button(ID + "back", t("cancel"), false);
            var commands = panel(new FlowLayout(FlowLayout.TRAILING, 8, 0), PANEL);
            commands.add(back);
            commands.add(submit);
            var body = panel(new BorderLayout(0, 12), PANEL);
            body.setBorder(pad(20, 22));
            body.add(scroll(content), BorderLayout.CENTER);
            body.add(commands, BorderLayout.SOUTH);
            confirmation.setContentPane(body);
            confirmation.getRootPane().setDefaultButton(back);
            boolean[] accepted = {false};
            submit.addActionListener(event -> {
                accepted[0] = true;
                confirmation.dispose();
            });
            back.addActionListener(event -> confirmation.dispose());
            confirmation.pack();
            confirmation.setLocationRelativeTo(dialog);
            confirmation.setVisible(true);
            return accepted[0];
        }

        private void execute() {
            if (running || pending == null || owner.busy()) return;
            running = true;
            controls();
            feedback(t("submitting"));
            owner.work(t("submitting"), trace -> client.action(project, pending, trace), false, result -> {
                running = false;
                if (result.path("ok").asBoolean() && result.hasNonNull("executionId")) {
                    pending = null;
                    owner.message(t("success"), false);
                } else {
                    int status = result.path("status").asInt();
                    boolean rejected = status == 200 && "INVALID".equals(result.path("response")
                            .path("validation").path("result").asText());
                    boolean clientError = status >= 400 && status < 500 && status != 408 && status != 429;
                    if (uncertain || (!rejected && !clientError)) {
                        uncertain = true;
                        feedback(t("uncertain"));
                        owner.message(t("uncertain"), true);
                        controls();
                        return;
                    }
                    pending = null;
                    owner.message(failure(result, project), true);
                }
                dialog.dispose();
                finished.accept(result);
            });
        }
    }

    private final class Field {
        private final String name;
        private final String caption;
        private final String datatype;
        private final boolean required;
        private final String hint;
        private final JPanel row = vertical(PANEL);
        private final JComponent editor;
        private final JCheckBox include;

        Field(JsonNode schema, JsonNode initial) {
            name = schema.path("name").asText();
            caption = schema.path("label").asText(humanize(name));
            String type = schema.path("datatype").asText();
            datatype = type.startsWith(XSD) ? type.substring(XSD.length()) : type;
            required = schema.path("required").asBoolean();
            hint = messages.containsKey("type." + datatype) ? t("type." + datatype)
                    : t(datatype.isEmpty() ? "type.resource" : "type.string");
            boolean populated = !initial.isMissingNode() && !initial.isNull();

            var label = literalLabel(t(required ? "field.required" : "field.optional", caption, hint));
            stacked(row, label, 4);
            if ("boolean".equals(datatype)) {
                var choices = required
                        ? new String[]{t("choose"), t("yes"), t("no")}
                        : new String[]{t("none"), t("yes"), t("no")};
                var combo = new JComboBox<>(choices);
                if (populated) combo.setSelectedIndex(initial.asBoolean() ? 1 : 2);
                editor = combo;
                include = null;
            } else {
                var entry = new JTextField(populated ? initial.asText() : "", 32);
                editor = entry;
                include = required ? null : new JCheckBox(t("include", caption), populated);
                if (include != null) {
                    include.setName(ID + "include." + name);
                    include.setOpaque(false);
                    include.addActionListener(event -> entry.setEnabled(include.isSelected()));
                    stacked(row, include, 4);
                }
            }
            editor.setName(ID + "field." + name);
            label.setLabelFor(editor);
            stacked(row, editor, 0);
            editor.setMaximumSize(editor.getPreferredSize());
            editable(true);
        }

        void editable(boolean enabled) {
            if (include != null) include.setEnabled(enabled);
            editor.setEnabled(enabled && (include == null || include.isSelected()));
        }

        void write(ObjectNode parameters) {
            if (editor instanceof JComboBox<?>) {
                int choice = ((JComboBox<?>) editor).getSelectedIndex();
                if (choice > 0) parameters.put(name, choice == 1);
                else if (required) throw new IllegalArgumentException();
                return;
            }
            if (include != null && !include.isSelected()) return;
            String raw = ((JTextField) editor).getText();
            String value = raw.strip();
            if (raw.indexOf('\0') >= 0 || raw.codePointCount(0, raw.length()) > 4096
                    || (required && value.isEmpty() && !"string".equals(datatype))) {
                throw new IllegalArgumentException();
            }
            try {
                switch (datatype) {
                    case "integer":
                        parameters.put(name, new BigInteger(value));
                        break;
                    case "decimal":
                        if (!value.matches("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)")) {
                            throw new IllegalArgumentException();
                        }
                        // The workflow API accepts decimal text, preserving precision through its JSON parser.
                        parameters.put(name, new BigDecimal(value).toPlainString());
                        break;
                    case "date":
                        parameters.put(name, LocalDate.parse(value).toString());
                        break;
                    case "dateTime":
                        OffsetDateTime.parse(value);
                        parameters.put(name, value);
                        break;
                    case "":
                        if (!URI.create(value).isAbsolute()) throw new IllegalArgumentException();
                        parameters.put(name, value);
                        break;
                    default:
                        if (required && raw.isEmpty()) throw new IllegalArgumentException();
                        parameters.put(name, raw);
                        break;
                }
            } catch (java.time.DateTimeException e) {
                throw new IllegalArgumentException(e);
            }
        }
    }

    private String failure(ObjectNode result, StudioProject project) {
        switch (result.path("validationCode").asText()) {
            case "PRECONDITION_FAILED":
                return ruleMessage(result.path("response").path("validation").path("submissionCriteria")
                        .path(0).path("configuredFailureMessage").asText(), project);
            case "WRITE_CONFLICT":
            case "TARGET_UNAVAILABLE":
                return t("changed");
            case "INVALID_INPUT":
                return t("inputs");
            default:
                return t("unavailable");
        }
    }

    private String ruleMessage(String message, StudioProject project) {
        String token = project.token();
        if (message.isBlank() || message.length() > 500
                || (token != null && !token.isEmpty() && message.contains(token))) return t("blocked");
        return message;
    }

    private JLabel literalLabel(String value) {
        var label = label("", 13f, Font.PLAIN, TEXT);
        label.putClientProperty("html.disable", true);
        label.setText(value);
        return label;
    }

    private static String humanize(String name) {
        String words = name.replaceAll("([a-z0-9])([A-Z])", "$1 $2").replace('_', ' ').replace('-', ' ');
        return words.isEmpty() ? words : Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }

    private String t(String key, Object... arguments) {
        return String.format(Locale.getDefault(), messages.getString(key), arguments);
    }
}
