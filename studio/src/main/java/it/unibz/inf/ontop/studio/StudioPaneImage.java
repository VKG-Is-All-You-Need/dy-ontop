package it.unibz.inf.ontop.studio;

import javax.swing.JComponent;
import java.awt.Image;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.image.BufferedImage;

final class StudioPaneImage {
    private StudioPaneImage() {}

    static BufferedImage capture(JComponent pane) {
        var area = pane.getVisibleRect();
        if (area.isEmpty()) throw new IllegalArgumentException("The Studio view is not visible.");
        double scale = Math.min(1, Math.min(1400.0 / area.width, 1000.0 / area.height));
        var image = new BufferedImage(Math.max(1, (int) (area.width * scale)),
                Math.max(1, (int) (area.height * scale)), BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.scale(scale, scale);
            graphics.translate(-area.x, -area.y);
            pane.printAll(graphics);
        } finally {
            graphics.dispose();
        }
        return image;
    }

    static Image thumbnail(BufferedImage image) {
        double scale = Math.min(1, Math.min(150.0 / image.getWidth(), 75.0 / image.getHeight()));
        return image.getScaledInstance(Math.max(1, (int) (image.getWidth() * scale)),
                Math.max(1, (int) (image.getHeight() * scale)), Image.SCALE_SMOOTH);
    }

    static void copy(BufferedImage image) {
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new Transferable() {
            @Override public DataFlavor[] getTransferDataFlavors() { return new DataFlavor[] {DataFlavor.imageFlavor}; }
            @Override public boolean isDataFlavorSupported(DataFlavor flavor) { return DataFlavor.imageFlavor.equals(flavor); }
            @Override public Object getTransferData(DataFlavor flavor) throws UnsupportedFlavorException {
                if (!isDataFlavorSupported(flavor)) throw new UnsupportedFlavorException(flavor);
                return image;
            }
        }, null);
    }
}
