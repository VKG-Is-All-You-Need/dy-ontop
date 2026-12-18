package it.unibz.inf.ontop.studio;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.net.URI;
import java.nio.file.Path;
import java.util.Locale;

/** The native application launcher starts Studio and opens its local workspace in the default browser. */
public final class StudioDesktop {
    private StudioDesktop() {
    }

    public static void main(String[] args) throws Exception {
        int port = 0;
        boolean openBrowser = !GraphicsEnvironment.isHeadless();
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--no-browser")) openBrowser = false;
            else if (args[i].equals("--port") && i + 1 < args.length) port = Integer.parseInt(args[++i]);
            else throw new IllegalArgumentException("Unknown desktop option " + args[i]);
        }
        try {
            Path bundle = Path.of(StudioDesktop.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .getParent().getParent();
            System.setProperty("logback.configurationFile", bundle.resolve("log/logback.xml").toString());
            var server = new StudioServer(port, 8090, StudioWorkspace.sample(bundle).put("desktop", true),
                    System.getenv("DYONTOP_STUDIO_ACTION_TOKEN"), bundle, StudioMain.dataDirectory());
            Runtime.getRuntime().addShutdownHook(new Thread(server::close));
            server.start();
            URI address = URI.create("http://127.0.0.1:" + server.port() + "/");
            System.out.println("Dy-Ontop Studio " + address);
            if (openBrowser) SwingUtilities.invokeLater(() -> launch(address));
        } catch (Exception e) {
            if (!openBrowser) throw e;
            JOptionPane.showMessageDialog(null, e.getMessage(), "Dy-Ontop Studio", JOptionPane.ERROR_MESSAGE);
            System.exit(1);
        }
    }

    private static void launch(URI address) {
        boolean zh = Locale.getDefault().getLanguage().equals("zh");
        var window = new JFrame("Dy-Ontop Studio");
        window.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        var body = new JPanel(new BorderLayout(10, 10));
        body.setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));
        var status = new JLabel(zh ? "工作台已启动。退出此窗口会关闭本地示例。" : "Studio is running. Closing this window stops the local examples.");
        var target = new JTextField(address.toString(), 34);
        target.setEditable(false);
        var tools = new JPanel();
        var open = new JButton(zh ? "打开工作台" : "Open Studio");
        open.addActionListener(event -> browse(address, status, zh));
        var quit = new JButton(zh ? "退出" : "Quit");
        quit.addActionListener(event -> System.exit(0));
        tools.add(open);
        tools.add(quit);
        body.add(status, BorderLayout.NORTH);
        body.add(target, BorderLayout.CENTER);
        body.add(tools, BorderLayout.SOUTH);
        window.setContentPane(body);
        window.pack();
        window.setLocationByPlatform(true);
        window.setVisible(true);
        browse(address, status, zh);
    }

    private static void browse(URI address, JLabel status, boolean zh) {
        try {
            Desktop.getDesktop().browse(address);
        } catch (Exception e) {
            status.setText(zh ? "请将下方地址复制到浏览器。" : "Copy the address below into your browser.");
        }
    }
}
