package it.unibz.inf.ontop.studio;

import javax.swing.JButton;
import javax.swing.SwingWorker;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.ExecutionException;

import static it.unibz.inf.ontop.studio.StudioLook.*;
import static it.unibz.inf.ontop.studio.StudioLook.Tone.*;

/** Keeps release checks and downloads off the Swing event thread. */
final class StudioUpdateUi {
    private final StudioDesktopWindow owner;
    private final StudioUpdate installed;
    final JButton invite;
    private StudioUpdate.Candidate offered;
    private StudioUpdate.Prepared ready;
    private boolean working;

    StudioUpdateUi(StudioDesktopWindow owner, StudioUpdate installed) {
        this.owner = owner;
        this.installed = installed;
        invite = button("studio.update.available", t("update.available"), false);
        invite.setVisible(false);
        invite.addActionListener(event -> showOffer());
    }

    String version() {
        return installed == null ? t("update.development") : installed.tag.substring("dyontop-studio-".length());
    }

    void started() {
        var result = owner.runtime.applicationData().resolve(StudioUpdateInstall.RESULT);
        if (Files.isRegularFile(result)) {
            try {
                var value = Files.readString(result).strip();
                Files.delete(result);
                owner.message(t(value.equals("updated") ? "update.installed" : "update.installFailed"), !value.equals("updated"));
            } catch (IOException ignored) {
                // The update result is optional; preferences and workspaces can still open.
            }
        }
        if (owner.preferences().checkUpdates && !Boolean.getBoolean("dyontop.updates.offline")) check(false);
    }

    void check(boolean manual) {
        if (working) return;
        if (offered != null) {
            if (manual) showOffer();
            return;
        }
        if (installed == null) {
            if (manual) owner.message(t("update.packageRequired"), false);
            return;
        }
        if (manual) owner.message(t("update.checking"), false);
        working = true;
        new SwingWorker<StudioUpdate.Candidate, Void>() {
            @Override protected StudioUpdate.Candidate doInBackground() throws Exception { return installed.check(); }

            @Override protected void done() {
                working = false;
                try {
                    offered = get();
                    invite.setVisible(offered != null);
                    if (manual) {
                        if (offered != null) showOffer();
                        else owner.message(t("update.current", version()), false);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    if (manual) owner.message(t("update.checkFailed"), true);
                }
            }
        }.execute();
    }

    private void showOffer() {
        if (working || offered == null) return;
        if (ready == null) {
            var body = paragraph(t("update.offer", offered.tag.substring("dyontop-studio-".length()),
                    (offered.size + 1024 * 1024 - 1) / (1024 * 1024)), TEXT);
            body.setColumns(45);
            body.setRows(4);
            if (owner.confirm(t("update.available"), body, "studio.update.download", t("update.download"))) download();
        } else {
            var body = paragraph(t("update.ready"), TEXT);
            body.setColumns(42);
            body.setRows(3);
            if (owner.confirm(t("update.available"), body, "studio.update.restart", t("update.restart"))) {
                owner.restartForUpdate(ready);
            }
        }
    }

    private void download() {
        working = true;
        invite.setText(t("update.downloading"));
        invite.setEnabled(false);
        owner.message(t("update.downloading"), false);
        new SwingWorker<StudioUpdate.Prepared, Void>() {
            @Override protected StudioUpdate.Prepared doInBackground() throws Exception { return installed.prepare(offered); }

            @Override protected void done() {
                working = false;
                invite.setText(t("update.available"));
                invite.setEnabled(true);
                try {
                    ready = get();
                    if (owner.isDisplayable()) owner.restartForUpdate(ready);
                    else ready.discard();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException | IOException e) {
                    owner.message(t("update.downloadFailed"), true);
                }
            }
        }.execute();
    }

    private String t(String key, Object... args) { return owner.text.get(key, args); }
}
