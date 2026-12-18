import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.awt.event.WindowEvent;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;

public final class DesktopSmokeAgent {
    private DesktopSmokeAgent() {}

    public static void premain(String options, Instrumentation instrumentation) {
        // The Action-service child inherits JAVA_TOOL_OPTIONS. Only the desktop main starts the test.
        instrumentation.addTransformer(new ClassFileTransformer() {
            @Override
            public byte[] transform(ClassLoader loader, String name, Class<?> type, ProtectionDomain domain,
                                    byte[] bytecode) {
                if ("it/unibz/inf/ontop/studio/StudioDesktop".equals(name)) {
                    new Thread(DesktopSmokeAgent::run, "desktop-smoke").start();
                }
                return null;
            }
        });
    }

    private static void run() {
        Path report = Path.of(System.getProperty("desktop.smoke.report"));
        try {
            verify();
            Files.writeString(report, "OK\n");
            SwingUtilities.invokeLater(() -> {
                Window window = (Window) find("studio.window");
                window.dispatchEvent(new WindowEvent(window, WindowEvent.WINDOW_CLOSING));
            });
        } catch (Throwable failure) {
            try {
                var trace = new StringWriter();
                failure.printStackTrace(new PrintWriter(trace));
                Files.writeString(report, trace.toString());
            } catch (Exception writeFailure) {
                failure.addSuppressed(writeFailure);
            }
            failure.printStackTrace();
            System.exit(1);
        }
    }

    private static void verify() throws Exception {
        await("visible desktop window", () -> find("studio.window") != null);
        await("order 42 in the default inbox", () -> {
            var orders = (JTable) find("studio.orders.table");
            return orders != null && orders.isEnabled() && row("studio.orders.table", "42", "Pending") >= 0;
        });
        onEdt(() -> {
            var orders = (JTable) find("studio.orders.table");
            int order = row("studio.orders.table", "42", "Pending");
            orders.clearSelection();
            orders.changeSelection(order, 0, false, false);
            return null;
        });
        await("approval note enabled", () -> {
            var note = (JTextComponent) find("studio.orders.note");
            return note != null && note.isEnabled();
        });
        onEdt(() -> {
            var note = (JTextComponent) find("studio.orders.note");
            note.setText("Verified the safety equipment purchase");
            return null;
        });
        click("studio.orders.approve");
        click("studio.orders.confirm");
        await("approval receipt", () -> hasReceipt("studio.orders.receipt", "Order #42 approved.\nExecution receipt\n"));
        await("pending inbox updated", () -> {
            var filter = (JComboBox<?>) find("studio.orders.filter");
            return filter != null && filter.isEnabled() && row("studio.orders.table", "42") < 0;
        });
        onEdt(() -> {
            var filter = (JComboBox<?>) find("studio.orders.filter");
            filter.setSelectedIndex(0);
            return null;
        });
        await("order 42 approved", () -> row("studio.orders.table", "42", "Approved") >= 0);

        click("studio.nav.inventory");
        await("DuckDB inventory", () -> row("studio.inventory.table", "USB-C Cable") >= 0
                && row("studio.inventory.table", "Adapter") >= 0);

        click("studio.nav.orders");
        click("studio.orders.refresh");
        await("refreshed order 42 approved", () -> {
            var refresh = (AbstractButton) find("studio.orders.refresh");
            return refresh != null && refresh.isEnabled() && row("studio.orders.table", "42", "Approved") >= 0;
        });

        click("studio.nav.automation");
        click("studio.automation.run");
        await("successful automation receipt", DesktopSmokeAgent::automationSucceeded);
        String receipt = onEdt(() -> text("studio.automation.receipt"));
        click("studio.automation.run");
        await("automation returns the original receipt on replay", () -> {
            var run = (AbstractButton) find("studio.automation.run");
            return run != null && run.isEnabled() && receipt.equals(text("studio.automation.receipt"));
        });
        click("studio.nav.orders");
        await("automated order 1001 approved", () -> row("studio.orders.table", "1001", "Approved") >= 0);

        click("studio.nav.workbench");
        await("configuration source editor", () -> find("studio.config.editor") != null);
        click("studio.config.query");
        await("workbench query results", () -> {
            var results = (JTable) find("studio.config.results");
            return results != null && results.getRowCount() == 3;
        });
        click("studio.config.plan");
        await("workbench SQL plan", () -> text("studio.config.output").toUpperCase(java.util.Locale.ROOT).contains("SELECT"));
        if (Boolean.getBoolean("desktop.smoke.drivers")) {
            verifyDrivers();
        }
    }

    private static void verifyDrivers() throws Exception {
        click("studio.config.drivers");
        await("driver catalog", () -> find("studio.drivers.catalog") instanceof JComboBox);
        onEdt(() -> {
            var catalog = (JComboBox<?>) find("studio.drivers.catalog");
            for (int i = 0; i < catalog.getItemCount(); i++) {
                if (String.valueOf(catalog.getItemAt(i)).startsWith("H2")) {
                    catalog.setSelectedIndex(i);
                    return null;
                }
            }
            throw new AssertionError("The H2 driver is missing from the catalog");
        });
        click("studio.drivers.install");
        await("H2 driver installed", () -> {
            var catalog = (JComboBox<?>) find("studio.drivers.catalog");
            return catalog != null && catalog.isEnabled()
                    && "H2  ·  Installed".equals(String.valueOf(catalog.getSelectedItem()));
        });
        click("studio.drivers.close");
        await("driver dialog closed", () -> find("studio.drivers") == null);
    }

    private static boolean hasReceipt(String name, String prefix) {
        String value = text(name);
        return value.startsWith(prefix) && !value.substring(prefix.length()).isBlank();
    }

    private static boolean automationSucceeded() {
        String[] lines = text("studio.automation.receipt").split("\\R");
        return lines.length == 5 && lines[0].contains("Order #1001 was created and approved automatically.")
                && lines[1].equals("Creation receipt") && !lines[2].isBlank()
                && lines[3].equals("Approval receipt") && !lines[4].isBlank() && !lines[4].equals(lines[2]);
    }

    private static int row(String tableName, String... values) {
        var table = (JTable) find(tableName);
        if (table == null) return -1;
        for (int row = 0; row < table.getRowCount(); row++) {
            boolean matches = true;
            for (String value : values) {
                boolean found = false;
                for (int col = 0; col < table.getColumnCount(); col++) {
                    found |= value.equals(String.valueOf(table.getValueAt(row, col)));
                }
                matches &= found;
            }
            if (matches) return row;
        }
        return -1;
    }

    private static String text(String name) {
        Component component = find(name);
        if (component instanceof JTextComponent) return ((JTextComponent) component).getText();
        if (component instanceof JLabel) return ((JLabel) component).getText();
        return "";
    }

    private static void click(String name) throws Exception {
        await(name + " enabled", () -> {
            var button = (AbstractButton) find(name);
            return button != null && button.isEnabled();
        });
        // A button may open a modal dialog. Post the event so the test can drive that dialog too.
        SwingUtilities.invokeLater(() -> ((AbstractButton) find(name)).doClick(0));
    }

    private static Component find(String name) {
        for (Window window : Window.getWindows()) {
            Component found = find(window, name);
            if (found != null) return found;
        }
        return null;
    }

    private static Component find(Component component, String name) {
        if (!component.isShowing()) return null;
        if (name.equals(component.getName())) return component;
        if (component instanceof Container) {
            for (Component child : ((Container) component).getComponents()) {
                Component found = find(child, name);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void await(String description, Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        do {
            if (onEdt(condition)) return;
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Timed out waiting for " + description + ". Studio status: "
                + onEdt(() -> text("studio.status")));
    }

    private static <T> T onEdt(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        SwingUtilities.invokeLater(task);
        return task.get(15, TimeUnit.SECONDS);
    }
}
