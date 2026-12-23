package com.lawson.bpm.designer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

import org.eclipse.draw2d.Graphics;
import org.eclipse.draw2d.IFigure;
import org.eclipse.draw2d.Layer;
import org.eclipse.draw2d.SWTGraphics;
import org.eclipse.draw2d.geometry.Rectangle;
import org.eclipse.gef.GraphicalViewer;
import org.eclipse.gef.LayerConstants;
import org.eclipse.gef.editparts.LayerManager;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.SWTError;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.ImageLoader;
import org.eclipse.swt.graphics.PaletteData;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;

/**
 * macOS port: File > Export Diagram. Draws the whole process (not just the visible
 * part, and regardless of zoom) at twice its natural size and writes a PNG, or a
 * one-page PDF holding that image.
 */
public final class DiagramExporter {
    private static final int MARGIN = 20;
    private static final double SCALE = 2.0;
    private static final double MAX_PIXELS = 60_000_000;
    private static final double MAX_SIDE = 16_000;
    /** PDF readers reject pages longer than this many points. */
    private static final double MAX_PDF_SIDE = 14_400;

    private DiagramExporter() {}

    public static void exportActive() {
        IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        if (window == null || window.getActivePage() == null) return;
        Shell shell = window.getShell();
        IEditorPart editor = window.getActivePage().getActiveEditor();
        GraphicalViewer viewer = editor == null ? null : editor.getAdapter(GraphicalViewer.class);
        if (viewer == null) {
            MessageDialog.openInformation(shell, "Export Diagram", "Open a process first.");
            return;
        }
        String name = editor.getEditorInput().getName();
        if (name.toLowerCase(Locale.ROOT).endsWith(".lpd")) name = name.substring(0, name.length() - 4);
        FileDialog dialog = new FileDialog(shell, SWT.SAVE);
        dialog.setText("Export Diagram");
        dialog.setFilterNames(new String[] { "PNG image", "PDF document" });
        dialog.setFilterExtensions(new String[] { "*.png", "*.pdf" });
        dialog.setFileName(name);
        dialog.setOverwrite(true);
        String path = dialog.open();
        if (path == null) return;
        String lower = path.toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".png") && !lower.endsWith(".pdf")) {
            path += dialog.getFilterIndex() == 1 ? ".pdf" : ".png";
            // The panel only asked about the name without the extension.
            if (new File(path).exists() && !MessageDialog.openQuestion(shell, "Export Diagram",
                    new File(path).getName() + " already exists. Replace it?")) return;
        }
        try {
            export(viewer, new File(path));
            System.out.println("[DiagramExporter] wrote " + path);
        } catch (Exception | SWTError | OutOfMemoryError e) {
            fail(shell, e);
        }
    }

    private static void fail(Shell shell, Throwable e) {
        e.printStackTrace(System.out);
        MessageDialog.openError(shell, "Export Diagram", "The diagram could not be exported.\n\n" + e);
    }

    static void export(GraphicalViewer viewer, File file) throws IOException {
        LayerManager layers = (LayerManager) viewer.getEditPartRegistry().get(LayerManager.ID);
        IFigure root = layers.getLayer(LayerConstants.PRINTABLE_LAYERS);
        Rectangle area = contents(root);
        if (area == null) throw new IOException("the diagram is empty");
        area = area.getCopy().expand(MARGIN, MARGIN);

        double scale = Math.min(SCALE, Math.sqrt(MAX_PIXELS / ((double) area.width * area.height)));
        scale = Math.min(scale, MAX_SIDE / Math.max(area.width, area.height));
        ImageData data = render(viewer.getControl().getDisplay(), root, area, scale);

        // Write beside the target first, so a failure never leaves half a file.
        File dir = file.getAbsoluteFile().getParentFile();
        File tmp = File.createTempFile(".export", null, dir);
        try {
            try (OutputStream out = Files.newOutputStream(tmp.toPath())) {
                if (file.getName().toLowerCase(Locale.ROOT).endsWith(".pdf")) {
                    writePdf(data, area.width, area.height, out);
                } else {
                    ImageLoader loader = new ImageLoader();
                    loader.data = new ImageData[] { data };
                    loader.save(out, SWT.IMAGE_PNG);
                }
            }
            Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp.toPath());
        }
    }

    /** Union of what the layers hold; the layers themselves fill the whole viewport. */
    private static Rectangle contents(IFigure figure) {
        Rectangle all = null;
        for (Object o : figure.getChildren()) {
            IFigure child = (IFigure) o;
            if (!child.isVisible()) continue;
            Rectangle r = child instanceof Layer ? contents(child) : child.getBounds();
            if (r == null || r.isEmpty()) continue;
            all = all == null ? r.getCopy() : all.union(r);
        }
        return all;
    }

    private static ImageData render(Display display, IFigure root, Rectangle area, double scale) {
        int w = Math.max(1, (int) Math.ceil(area.width * scale));
        int h = Math.max(1, (int) Math.ceil(area.height * scale));
        Image image = new Image(display, w, h);
        try {
            GC gc = new GC(image);
            try {
                gc.setBackground(display.getSystemColor(SWT.COLOR_WHITE));
                gc.fillRectangle(0, 0, w, h);
                gc.setAntialias(SWT.ON);
                gc.setTextAntialias(SWT.ON);
                Graphics g = new SWTGraphics(gc);
                try {
                    g.scale(scale);
                    g.translate(-area.x, -area.y);
                    root.paint(g);
                } finally {
                    g.dispose();
                }
            } finally {
                gc.dispose();
            }
            return opaque(image.getImageData());
        } finally {
            image.dispose();
        }
    }

    /** Plain 24-bit RGB: no alpha, and a byte order both writers understand. */
    private static ImageData opaque(ImageData in) {
        ImageData out = new ImageData(in.width, in.height, 24, new PaletteData(0xFF0000, 0xFF00, 0xFF), 1,
                new byte[in.width * 3 * in.height]);
        int[] row = new int[in.width];
        PaletteData p = in.palette;
        for (int y = 0; y < in.height; y++) {
            in.getPixels(0, y, in.width, row, 0);
            int at = y * out.bytesPerLine;
            for (int x = 0; x < in.width; x++) {
                org.eclipse.swt.graphics.RGB c = p.isDirect ? null : p.getRGB(row[x]);
                out.data[at++] = (byte) (c != null ? c.red : channel(row[x], p.redMask, p.redShift));
                out.data[at++] = (byte) (c != null ? c.green : channel(row[x], p.greenMask, p.greenShift));
                out.data[at++] = (byte) (c != null ? c.blue : channel(row[x], p.blueMask, p.blueShift));
            }
        }
        return out;
    }

    private static int channel(int pixel, int mask, int shift) {
        int v = pixel & mask;
        return shift < 0 ? v >>> -shift : v << shift;
    }

    static void writePdf(ImageData rgb, double width, double height, OutputStream target) throws IOException {
        double fit = Math.min(1, MAX_PDF_SIDE / Math.max(width, height));
        String w = String.format(Locale.ROOT, "%.2f", width * fit);
        String h = String.format(Locale.ROOT, "%.2f", height * fit);

        ByteArrayOutputStream pixels = new ByteArrayOutputStream();
        try (DeflaterOutputStream z = new DeflaterOutputStream(pixels, new Deflater(Deflater.DEFAULT_COMPRESSION))) {
            z.write(rgb.data);
        }
        byte[] draw = ("q " + w + " 0 0 " + h + " 0 0 cm /Im0 Do Q").getBytes(StandardCharsets.US_ASCII);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        List<Integer> offsets = new ArrayList<>();
        put(out, "%PDF-1.4\n%\u00e2\u00e3\u00cf\u00d3\n");
        object(out, offsets, "<< /Type /Catalog /Pages 2 0 R >>", null);
        object(out, offsets, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>", null);
        object(out, offsets, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 " + w + " " + h + "]"
                + " /Resources << /XObject << /Im0 5 0 R >> >> /Contents 4 0 R >>", null);
        object(out, offsets, "<< /Length " + draw.length + " >>", draw);
        object(out, offsets, "<< /Type /XObject /Subtype /Image /Width " + rgb.width + " /Height " + rgb.height
                + " /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /FlateDecode /Length " + pixels.size() + " >>",
                pixels.toByteArray());
        int xref = out.size();
        put(out, "xref\n0 " + (offsets.size() + 1) + "\n0000000000 65535 f \n");
        for (int o : offsets) put(out, String.format(Locale.ROOT, "%010d 00000 n \n", o));
        put(out, "trailer\n<< /Size " + (offsets.size() + 1) + " /Root 1 0 R >>\nstartxref\n" + xref + "\n%%EOF\n");
        out.writeTo(target);
    }

    private static void object(ByteArrayOutputStream out, List<Integer> offsets, String dict, byte[] stream)
            throws IOException {
        offsets.add(out.size());
        put(out, offsets.size() + " 0 obj\n" + dict + "\n");
        if (stream != null) {
            put(out, "stream\n");
            out.write(stream);
            put(out, "\nendstream\n");
        }
        put(out, "endobj\n");
    }

    private static void put(ByteArrayOutputStream out, String s) throws IOException {
        out.write(s.getBytes(StandardCharsets.ISO_8859_1));
    }
}
