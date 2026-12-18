package it.unibz.inf.ontop.studio;

import com.fasterxml.jackson.databind.node.ObjectNode;

import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Image;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioRuntime.JSON;

final class StudioDesktopWindow extends JFrame {
    final StudioRuntime runtime;
    final StudioText text;
    private final CardLayout cards = new CardLayout();
    private final JPanel pages = panel(cards, BASE);
    private final Map<String, JButton> navigation = new LinkedHashMap<>();
    private final JLabel status = label("", 12f, Font.PLAIN, MUTED);
    private final JProgressBar progress = new JProgressBar();
    private final StudioBusiness business;
    private final StudioWorkbench workbench;
    private boolean busy;
    private String active;

    StudioDesktopWindow(StudioRuntime runtime, StudioText text, Path icon, Path initialFile) {
        super(text.get("app.title"));
        this.runtime = runtime;
        this.text = text;
        setName("studio.window");
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setMinimumSize(new Dimension(940, 660));
        setSize(1336, 866);
        setLocationRelativeTo(null);
        business = new StudioBusiness(this);
        workbench = new StudioWorkbench(this, runtime.workspace(), initialFile);
        pages.add(business.inbox(), "orders");
        pages.add(business.inventory(), "inventory");
        pages.add(business.automation(), "automation");
        pages.add(workbench, "workbench");
        var content = panel(new BorderLayout(), BASE);
        content.add(header(icon), BorderLayout.NORTH);
        content.add(pages, BorderLayout.CENTER);
        content.add(footer(), BorderLayout.SOUTH);
        setContentPane(content);
        addWindowListener(new WindowAdapter() {
            @Override public void windowOpened(WindowEvent event) {
                navigate(initialFile == null && runtime.hasLocalOrders() ? "orders" : "workbench");
            }
            @Override public void windowClosing(WindowEvent event) {
                if (busy) {
                    message(text.get("wait.end"), false);
                } else if (business.canClose() && workbench.mayReplace()) {
                    dispose();
                    System.exit(0);
                }
            }
        });
    }

    private JPanel header(Path icon) {
        var header = panel(new BorderLayout(18, 0), PANEL);
        header.setBorder(pad(14, 21));
        var brand = panel(new FlowLayout(FlowLayout.LEADING, 9, 0), PANEL);
        if (Files.isRegularFile(icon)) {
            var original = new ImageIcon(icon.toString());
            setIconImage(original.getImage());
            brand.add(new JLabel(new ImageIcon(original.getImage().getScaledInstance(31, 31, Image.SCALE_SMOOTH))));
        }
        brand.add(label(text.get("app.title"), 18f, Font.BOLD, TEXT));
        header.add(brand, BorderLayout.WEST);
        var nav = panel(new FlowLayout(FlowLayout.LEADING, 6, 0), PANEL);
        addNavigation(nav, "orders", text.get("nav.orders"));
        addNavigation(nav, "inventory", text.get("nav.inventory"));
        addNavigation(nav, "automation", text.get("nav.automation"));
        header.add(nav, BorderLayout.CENTER);
        var setup = panel(new FlowLayout(FlowLayout.TRAILING, 0, 0), PANEL);
        addNavigation(setup, "workbench", text.get("nav.workbench"));
        header.add(setup, BorderLayout.EAST);
        return header;
    }

    private void addNavigation(JPanel toolbar, String id, String title) {
        var control = button("studio.nav." + id, title, false);
        control.addActionListener(event -> navigate(id));
        navigation.put(id, control);
        toolbar.add(control);
    }

    private JPanel footer() {
        var row = panel(new BorderLayout(12, 0), PANEL);
        row.setBorder(pad(9, 21));
        status.setName("studio.status");
        status.setText(text.get("app.local"));
        progress.setPreferredSize(new Dimension(124, 7));
        progress.setVisible(false);
        row.add(status, BorderLayout.CENTER);
        row.add(progress, BorderLayout.EAST);
        return row;
    }

    void navigate(String page) {
        if (busy || page.equals(active)) return;
        active = page;
        cards.show(pages, page);
        navigation.forEach((id, control) -> {
            control.setForeground(id.equals(page) ? MINT : TEXT);
            control.setFont(control.getFont().deriveFont(id.equals(page) ? Font.BOLD : Font.PLAIN));
        });
        message(text.get("app.local"), false);
        business.open(page);
    }

    boolean busy() { return busy; }

    void message(String message, boolean error) {
        status.setText(message);
        status.setForeground(error ? RED : MUTED);
        status.setToolTipText(message);
    }

    boolean confirm(String title, JComponent content, String id, String verb) {
        var dialog = new javax.swing.JDialog(this, title, true);
        dialog.setName("studio.confirmation");
        final boolean[] accepted = {false};
        var accept = button(id, verb, true);
        var cancel = button("studio.cancel", text.get("cancel"), false);
        accept.addActionListener(event -> {
            accepted[0] = true;
            dialog.dispose();
        });
        cancel.addActionListener(event -> dialog.dispose());
        var controls = panel(new FlowLayout(FlowLayout.TRAILING, 8, 0), PANEL);
        controls.add(cancel);
        controls.add(accept);
        var body = panel(new BorderLayout(0, 18), PANEL);
        body.setBorder(pad(20, 22));
        body.add(content, BorderLayout.CENTER);
        body.add(controls, BorderLayout.SOUTH);
        dialog.setContentPane(body);
        dialog.getRootPane().setDefaultButton(accept);
        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
        return accepted[0];
    }

    void run(String title, StudioRuntime.Operation operation, ObjectNode input, boolean diagnostics,
             Consumer<ObjectNode> finished) {
        work(title, trace -> runtime.run(operation, input, trace), diagnostics, finished);
    }

    void work(String title, StudioRun.Work<ObjectNode> task, boolean diagnostics, Consumer<ObjectNode> finished) {
        work(title, trace -> task.execute(), diagnostics, finished);
    }

    @FunctionalInterface
    private interface Task { ObjectNode perform(StudioRun trace) throws Exception; }

    private void work(String title, Task task, boolean diagnostics, Consumer<ObjectNode> finished) {
        if (busy) return;
        setBusy(true);
        message(title, false);
        if (diagnostics) workbench.started(title);
        new SwingWorker<ObjectNode, ObjectNode>() {
            @Override protected ObjectNode doInBackground() throws Exception {
                var trace = new StudioRun(event -> {
                    if (event.path("type").asText().equals("step")) publish(event);
                });
                try {
                    ObjectNode result = task.perform(trace);
                    trace.finish(result);
                    return result;
                } catch (Exception e) {
                    return trace.failed(e);
                }
            }

            @Override protected void process(List<ObjectNode> events) {
                if (diagnostics) events.forEach(workbench::step);
            }

            @Override protected void done() {
                ObjectNode result;
                try {
                    result = get();
                } catch (Exception e) {
                    result = JSON.createObjectNode().put("ok", false).put("message", text.get("failure.generic"));
                }
                setBusy(false);
                if (diagnostics) workbench.finished(title, result);
                finished.accept(result);
            }
        }.execute();
    }

    private void setBusy(boolean working) {
        busy = working;
        navigation.values().forEach(button -> button.setEnabled(!working));
        progress.setIndeterminate(working);
        progress.setVisible(working);
        business.updateControls();
        workbench.updateControls();
    }

    static JPanel vertical(java.awt.Color color) {
        var result = panel(null, color);
        result.setLayout(new BoxLayout(result, BoxLayout.Y_AXIS));
        return result;
    }

    static void stacked(JPanel target, JComponent component, int gap) {
        component.setAlignmentX(LEFT_ALIGNMENT);
        target.add(component);
        if (gap > 0) target.add(Box.createVerticalStrut(gap));
    }
}
