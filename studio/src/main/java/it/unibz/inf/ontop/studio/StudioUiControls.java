package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.node.ObjectNode;

import javax.swing.AbstractButton;
import javax.swing.JButton;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dialog;
import java.awt.Window;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.TEXT;
import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;
import static it.unibz.inf.ontop.studio.StudioWorkspaceTools.required;

/** Runs the same registered commands as the native menu and palette, on the Swing event thread. */
final class StudioUiControls {
    private static final Set<String> LIVE_GRAPH_NAVIGATION = Set.of(
            "studio.ontology.zoom.in", "studio.ontology.zoom.out", "studio.ontology.zoom.fit");
    private final StudioDesktopWindow window;
    private final StudioChrome chrome;
    final JButton review;
    private StudioDockLayout.Tab selected;
    private Catalog catalog;
    private Control pending;

    StudioUiControls(StudioDesktopWindow window, StudioChrome chrome) {
        this.window = window;
        this.chrome = chrome;
        review = button("studio.ui.review", window.text.get("ui.review"), true);
        review.setVisible(false);
        review.addActionListener(event -> review());
    }

    void contextChanged(StudioDockLayout.Tab tab) {
        if (!java.util.Objects.equals(tab, selected)) {
            selected = tab;
            catalog = null;
            clearRequest();
        }
        review.setEnabled(!window.busy());
    }

    ObjectNode call(StudioWorkspaceSession workspace, ObjectNode input) {
        if (selected == null || !selected.workspace.equals(workspace.id)) {
            throw new IllegalArgumentException("Select the Agent's workspace in Studio first.");
        }
        switch (required(input, "operation")) {
            case "commands":
                if (input.size() != 1) throw new IllegalArgumentException("Command discovery takes no arguments.");
                return commands(workspace);
            case "invoke":
                if (input.size() != 3) throw new IllegalArgumentException("Supply a command id and catalog token.");
                return invoke(workspace, required(input, "id"), required(input, "catalog"));
            default: throw new IllegalArgumentException("Unknown Studio command operation.");
        }
    }

    private ObjectNode commands(StudioWorkspaceSession workspace) {
        catalog = new Catalog(workspace.historyProject(), collect());
        var result = JSON.createObjectNode().put("ok", true).put("catalog", catalog.token)
                .put("workspace", workspace.name()).put("view", selected.view).put("busy", window.busy());
        var items = result.putArray("commands");
        catalog.controls.forEach((id, control) -> items.addObject().put("id", id).put("label", control.label)
                .put("enabled", control.enabled.getAsBoolean()).put("review", control.review));
        return result;
    }

    private ObjectNode invoke(StudioWorkspaceSession workspace, String id, String token) {
        if (catalog == null || !catalog.token.equals(token) || catalog.project != workspace.historyProject()) {
            throw new IllegalArgumentException("The command catalog changed. List the active commands again.");
        }
        var command = catalog.controls.get(id);
        if (command == null || !current(command)) throw new IllegalArgumentException("This command is no longer available.");
        if (pending != null) throw new IllegalArgumentException("Studio already has an Agent command awaiting review.");
        var result = JSON.createObjectNode().put("ok", true).put("label", command.label);
        if (!command.review && ready(command)) {
            // Return before navigation as some views do synchronous work upon activation.
            javax.swing.SwingUtilities.invokeLater(() -> {
                if (current(command) && ready(command)) command.run.run();
            });
            return result.put("state", "dispatched");
        }
        if (!command.enabled.getAsBoolean() && !window.busy()) throw new IllegalArgumentException("This command is disabled.");
        pending = command;
        review.setToolTipText(window.text.get("ui.review") + " · " + command.label);
        review.setEnabled(!window.busy());
        review.setVisible(true);
        return result.put("state", "awaitingReview");
    }

    private void review() {
        var command = pending;
        if (command == null) return;
        clearRequest();
        if (!current(command) || !ready(command)) {
            window.message(window.text.get("ui.stale"), true);
            return;
        }
        String label = command.label + "\n" + window.tabTitle(command.tab);
        if (window.confirm(window.text.get("ui.review"), paragraph(label, TEXT), "studio.ui.accept",
                window.text.get("ui.run")) && current(command) && ready(command)) command.run.run();
    }

    private void clearRequest() {
        pending = null;
        review.setVisible(false);
        review.setToolTipText(null);
    }

    private boolean ready(Control command) {
        if (window.busy() || !command.enabled.getAsBoolean()) return false;
        for (Window owned : window.getOwnedWindows()) {
            if (owned instanceof Dialog && ((Dialog) owned).isModal() && owned.isShowing()) return false;
        }
        return true;
    }

    private boolean current(Control command) {
        if (!command.tab.equals(selected) || command.project != window.active().historyProject()
                || command.selection != window.uiSelection()) return false;
        var actual = collect().get(command.id);
        return actual != null && actual.target == command.target && actual.label.equals(command.label);
    }

    private Map<String, Control> collect() {
        var result = new LinkedHashMap<String, Control>();
        var workspace = window.active();
        if (selected == null || workspace == null) return result;
        chrome.commands().forEach((id, command) -> {
            String key = "global." + id;
            result.put(key, new Control(key, command.title, command, command::isEnabled, command::go,
                    !id.startsWith("nav.") && !id.startsWith("appearance.") && !id.equals("sidebar")));
        });
        addButtons(window.view(selected), result);
        return result;
    }

    private void addButtons(Component component, Map<String, Control> result) {
        if (!component.isShowing() || result.size() >= 200) return;
        if (component instanceof AbstractButton) {
            var button = (AbstractButton) component;
            String name = button.getName();
            if (name == null || !name.startsWith("studio.") || button.getVisibleRect().isEmpty()) return;
            String label = button.getText();
            if (label == null || label.isBlank()) label = button.getAccessibleContext().getAccessibleName();
            if (label == null || label.isBlank()) label = button.getToolTipText();
            if (label == null || label.isBlank()) return;
            String key = "view." + name;
            for (int n = 2; result.containsKey(key); n++) key = "view." + name + "." + n;
            result.put(key, new Control(key, label, button, button::isEnabled, button::doClick, !LIVE_GRAPH_NAVIGATION.contains(name)));
        } else if (component instanceof Container) {
            for (var child : ((Container) component).getComponents()) addButtons(child, result);
        }
    }

    private final class Control {
        final String id;
        final String label;
        final Object target;
        final BooleanSupplier enabled;
        final Runnable run;
        final boolean review;
        final StudioDockLayout.Tab tab = selected;
        final long selection = window.uiSelection();
        final StudioAgentHistory project = window.active().historyProject();

        Control(String id, String label, Object target, BooleanSupplier enabled, Runnable run, boolean review) {
            this.id = id;
            this.label = label;
            this.target = target;
            this.enabled = enabled;
            this.run = run;
            this.review = review;
        }
    }

    private final class Catalog {
        final String token = UUID.randomUUID().toString();
        final StudioAgentHistory project;
        final Map<String, Control> controls;

        Catalog(StudioAgentHistory project, Map<String, Control> controls) {
            this.project = project;
            this.controls = controls;
        }
    }
}
