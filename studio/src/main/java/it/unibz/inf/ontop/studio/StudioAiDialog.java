package it.unibz.inf.ontop.studio;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingWorker;
import javax.swing.WindowConstants;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.List;
import java.util.ResourceBundle;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

import static it.unibz.inf.ontop.studio.StudioDesktopWindow.stacked;
import static it.unibz.inf.ontop.studio.StudioDesktopWindow.vertical;
import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;

final class StudioAiDialog {
    @FunctionalInterface
    interface Designer {
        StudioAiDraft.Proposal generate(List<String> command, StudioAiCli.Provider provider, String request) throws Exception;
    }

    private final StudioWorkspaceSession owner;
    private final ResourceBundle words;
    private final boolean graph;
    private final Designer designer;
    private final Consumer<StudioAiDraft.Proposal> applyDraft;
    private final JDialog modal;
    private final JComboBox<StudioAiCli.Provider> providers = new JComboBox<>(StudioAiCli.Provider.DRAFTING.toArray(new StudioAiCli.Provider[0]));
    private final JTextField executable = new JTextField(28);
    private final JTextArea request = new JTextArea(5, 40);
    private final JLabel availability = label("", 12, Font.PLAIN, MUTED);
    private final JTextArea feedback = paragraph("", MUTED);
    private final JProgressBar progress = new JProgressBar();
    private final JTabbedPane review = new JTabbedPane();
    private final JButton browse;
    private final JButton generate;
    private final JButton apply;
    private final JButton saveSkill;
    private final JButton cancel;
    private SwingWorker<StudioAiDraft.Proposal, Void> worker;
    private StudioAiDraft.Proposal proposal;

    static void show(StudioWorkspaceSession owner, boolean graph, Designer designer,
                     Consumer<StudioAiDraft.Proposal> applyDraft) {
        show(owner, graph, "", designer, applyDraft);
    }

    static void show(StudioWorkspaceSession owner, boolean graph, String initialRequest, Designer designer,
                     Consumer<StudioAiDraft.Proposal> applyDraft) {
        var dialog = new StudioAiDialog(owner, graph, designer, applyDraft);
        dialog.request.setText(initialRequest);
        dialog.modal.setVisible(true);
    }

    private StudioAiDialog(StudioWorkspaceSession owner, boolean graph, Designer designer,
                           Consumer<StudioAiDraft.Proposal> applyDraft) {
        this.owner = owner;
        this.graph = graph;
        this.designer = designer;
        this.applyDraft = applyDraft;
        words = ResourceBundle.getBundle("dyontop.studio.assistant", owner.text.locale());
        String title = t(graph ? "graph.title" : "action.title");
        modal = new JDialog(owner.window(), title, true);
        modal.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        modal.setName("studio.ai.dialog");
        providers.setName("studio.ai.provider");
        providers.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                                    boolean selected, boolean focus) {
                return super.getListCellRendererComponent(list, value == StudioAiCli.Provider.CUSTOM ? t("custom") : value,
                        index, selected, focus);
            }
        });
        executable.setName("studio.ai.executable");
        executable.putClientProperty("JTextField.placeholderText", t("path.auto"));
        feedback.setName("studio.ai.status");
        request.setName("studio.ai.request");
        request.setLineWrap(true);
        request.setWrapStyleWord(true);

        browse = button("studio.ai.browse", t("browse"), false);
        browse.addActionListener(event -> {
            var files = new JFileChooser();
            files.setDialogTitle(t("path"));
            if (files.showOpenDialog(modal) == JFileChooser.APPROVE_OPTION) executable.setText(files.getSelectedFile().getAbsolutePath());
        });
        generate = button("studio.ai.generate", t("generate"), true);
        generate.addActionListener(event -> run());
        apply = button("studio.ai.apply", t(graph ? "graph.apply" : "action.apply"), true);
        apply.setEnabled(false);
        apply.addActionListener(event -> {
            if (proposal == null || worker != null) return;
            modal.dispose();
            applyDraft.accept(proposal);
        });
        saveSkill = quietButton("studio.ai.saveSkill", owner.text.get("skill.saveAction"));
        saveSkill.setVisible(false);
        saveSkill.addActionListener(event -> {
            if (proposal != null && proposal.businessSkill != null) {
                owner.saveBusinessSkill(proposal.businessSkill, proposal.name, proposal.workspace);
            }
        });
        cancel = button("studio.ai.cancel", t("close"), false);
        cancel.addActionListener(event -> cancel());
        modal.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent event) { cancel(); }
        });
        modal.getRootPane().registerKeyboardAction(event -> cancel(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                javax.swing.JComponent.WHEN_IN_FOCUSED_WINDOW);

        var providerLine = panel(new FlowLayout(FlowLayout.LEADING, 8, 0), PANEL);
        var caption = label(t("provider"), 13, Font.BOLD, TEXT);
        caption.setLabelFor(providers);
        providerLine.add(caption);
        providerLine.add(providers);
        providerLine.add(availability);

        var selectedPath = panel(new BorderLayout(8, 0), PANEL);
        var pathCaption = label(t("path"), 13, Font.PLAIN, TEXT);
        pathCaption.setLabelFor(executable);
        selectedPath.add(pathCaption, BorderLayout.WEST);
        selectedPath.add(executable, BorderLayout.CENTER);
        selectedPath.add(browse, BorderLayout.EAST);

        var task = vertical(PANEL);
        var prompt = label(t("request"), 13, Font.BOLD, TEXT);
        prompt.setLabelFor(request);
        stacked(task, label(title, 21, Font.BOLD, TEXT), 10);
        stacked(task, providerLine, 8);
        stacked(task, selectedPath, 9);
        stacked(task, paragraph(t(graph ? "graph.context" : "action.context"), MUTED), 12);
        stacked(task, prompt, 4);
        stacked(task, new javax.swing.JScrollPane(request), 6);
        var example = button("studio.ai.example", t("example"), false);
        example.addActionListener(event -> request.setText(t(graph ? "graph.example" : "action.example")));
        stacked(task, example, 0);

        var controls = panel(new FlowLayout(FlowLayout.TRAILING, 8, 0), PANEL);
        controls.add(saveSkill);
        controls.add(cancel);
        controls.add(generate);
        controls.add(apply);
        progress.setIndeterminate(true);
        progress.setVisible(false);
        var footer = panel(new BorderLayout(0, 5), PANEL);
        footer.add(progress, BorderLayout.NORTH);
        footer.add(feedback, BorderLayout.CENTER);
        footer.add(controls, BorderLayout.SOUTH);

        review.setName("studio.ai.review");
        review.setPreferredSize(new Dimension(620, 190));
        review.addTab(t("review"), paragraph(t("review.empty"), MUTED));
        var content = panel(new BorderLayout(0, 12), PANEL);
        content.setBorder(pad(16, 20));
        content.add(task, BorderLayout.NORTH);
        content.add(review, BorderLayout.CENTER);
        content.add(footer, BorderLayout.SOUTH);
        modal.setContentPane(content);
        modal.setMinimumSize(new Dimension(565, 480));
        modal.getRootPane().setDefaultButton(generate);

        var prefs = owner.window().preferences();
        var initial = prefs.aiProvider;
        if (!prefs.aiPaths.containsKey(initial) && StudioAiCli.find(initial, "").isEmpty()) {
            for (var candidate : StudioAiCli.Provider.DRAFTING) {
                if (!StudioAiCli.find(candidate, prefs.aiPaths.getOrDefault(candidate, "")).isEmpty()) {
                    initial = candidate;
                    break;
                }
            }
        }
        providers.setSelectedItem(initial);
        executable.setText(prefs.aiPaths.getOrDefault(initial, ""));
        providers.addActionListener(event -> executable.setText(owner.window().preferences().aiPaths.getOrDefault(provider(), "")));
        executable.getDocument().addDocumentListener(changed(() -> {
            forgetProposal();
            refresh();
        }));
        request.getDocument().addDocumentListener(changed(() -> {
            forgetProposal();
            refresh();
        }));
        providers.addActionListener(event -> { forgetProposal(); refresh(); });
        refresh();
        modal.pack();
        modal.setLocationRelativeTo(owner.window());

        // The sample is an editor affordance. It is disabled during a request like the text area.
        request.addPropertyChangeListener("enabled", event -> example.setEnabled(request.isEnabled()));
    }

    private StudioAiCli.Provider provider() { return (StudioAiCli.Provider) providers.getSelectedItem(); }

    private void refresh() {
        boolean found = !StudioAiCli.find(provider(), executable.getText().strip()).isEmpty();
        availability.setText(t(found ? "found" : "missing"));
        foreground(availability, found ? ACCENT : AMBER);
        generate.setEnabled(worker == null && found && !request.getText().isBlank());
    }

    private void forgetProposal() {
        if (proposal == null) return;
        proposal = null;
        review.removeAll();
        review.addTab(t("review"), paragraph(t("review.empty"), MUTED));
        apply.setEnabled(false);
        saveSkill.setVisible(false);
        modal.getRootPane().setDefaultButton(generate);
    }

    private void run() {
        String goal = request.getText().strip();
        if (goal.isBlank() || goal.length() > 4000) {
            message(t("error.request"), true);
            return;
        }
        var chosen = provider();
        String path = executable.getText().strip();
        var command = StudioAiCli.find(chosen, path);
        if (command.isEmpty()) { refresh(); return; }
        owner.window().saveAssistant(chosen, path);
        forgetProposal();
        message(t("running"), false);
        worker = new SwingWorker<>() {
            @Override protected StudioAiDraft.Proposal doInBackground() throws Exception {
                return designer.generate(command, chosen, goal);
            }

            @Override protected void done() {
                worker = null;
                if (!modal.isDisplayable()) return;
                busy(false);
                try {
                    proposal = get();
                    ready();
                } catch (CancellationException ignored) {
                    message(t("cancelled"), false);
                } catch (ExecutionException e) {
                    var failure = e.getCause();
                    if (failure instanceof StudioAiCli.Failure) {
                        message(t("error." + ((StudioAiCli.Failure) failure).reason), true);
                    } else if (failure instanceof IllegalArgumentException && failure.getMessage() != null) {
                        String reason = failure.getMessage().replaceAll("[\\p{Cntrl}]", " ");
                        message(t("error.draft") + " " + reason.substring(0, Math.min(reason.length(), 260)), true);
                    } else {
                        message(t("error.draft"), true);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    message(t("cancelled"), false);
                }
            }
        };
        busy(true);
        worker.execute();
    }

    private void ready() {
        review.removeAll();
        var summary = new JTextArea(proposal.name + "\n\n" + String.join("\n", proposal.details));
        summary.setName("studio.ai.summary");
        summary.setEditable(false);
        summary.setLineWrap(true);
        summary.setWrapStyleWord(true);
        summary.setBorder(pad(8, 10));
        summary.setCaretPosition(0);
        review.addTab(t("review"), scroll(summary));
        var documents = proposal.workspace.path("documents");
        review.addTab(t(graph ? "ontology" : "definition"), source(documents.path(graph ? "ontology" : "definitions").asText()));
        review.addTab(t(graph ? "mapping" : "writes"), source(documents.path(graph ? "mapping" : "writes").asText()));
        if (!graph && !documents.path("workflows").asText().isBlank()) {
            review.addTab(t("workflows"), source(documents.path("workflows").asText()));
        }
        apply.setEnabled(true);
        saveSkill.setVisible(proposal.businessSkill != null);
        modal.getRootPane().setDefaultButton(apply);
        message(t(graph ? "graph.ready" : "action.ready"), false);
    }

    private static javax.swing.JScrollPane source(String raw) {
        var code = editor(false);
        code.setText(raw);
        code.setCaretPosition(0);
        return scroll(code);
    }

    private void busy(boolean busy) {
        providers.setEnabled(!busy);
        executable.setEnabled(!busy);
        browse.setEnabled(!busy);
        request.setEnabled(!busy);
        progress.setVisible(busy);
        cancel.setText(t(busy ? "cancel" : "close"));
        refresh();
    }

    private void message(String message, boolean error) {
        feedback.setText(message);
        foreground(feedback, error ? AMBER : MUTED);
    }

    private void cancel() {
        if (worker != null) worker.cancel(true);
        modal.dispose();
    }

    private String t(String key) { return words.getString(key); }

    private static DocumentListener changed(Runnable run) {
        return new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { run.run(); }
            @Override public void removeUpdate(DocumentEvent event) { run.run(); }
            @Override public void changedUpdate(DocumentEvent event) { run.run(); }
        };
    }
}
