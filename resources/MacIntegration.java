package com.lawson.bpm.designer;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.runtime.Platform;
import org.eclipse.draw2d.FigureCanvas;
import org.eclipse.draw2d.Viewport;
import org.eclipse.draw2d.geometry.Point;
import org.eclipse.gef.GraphicalViewer;
import org.eclipse.gef.editparts.ZoomManager;
import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IContributionItem;
import org.eclipse.jface.action.IMenuManager;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.preference.PreferenceStore;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CCombo;
import org.eclipse.swt.custom.ST;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.Text;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IPartListener;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.actions.ActionFactory;
import org.eclipse.ui.internal.WorkbenchWindow;

import com.lawson.bpm.designer.actions.LoginAction;
import com.lawson.bpm.designer.editor.FlowEditor;
import com.lawson.bpm.designer.editor.FlowEditorInput;

/**
 * macOS port: everything that makes IPD behave like a Mac app.
 *
 * MacAppearance.createDisplay() calls install() right after the Display exists,
 * so nothing here needs a bytecode patch of its own:
 *  - Delete (Backspace) removes table rows and diagram nodes, not just Fn+Delete;
 *  - Cmd+A selects all in text fields that only listen for Ctrl+A;
 *  - About and Settings work from the application menu, and their duplicates (and
 *    Exit) leave the File, Window and Help menus;
 *  - .lpd files opened from Finder, the Dock or the command line open in an editor;
 *  - pinching on a diagram zooms it;
 *  - File > Export Diagram saves a PNG or PDF (see DiagramExporter);
 *  - the login window appears at startup, as it does on Windows. Put
 *    mac.loginAtStartup=false in bpm.properties to turn that off.
 *
 * Each piece is isolated: if one fails it logs a line and the rest still work.
 */
public final class MacIntegration {
    private static final String EXPORT_ID = "ipd.mac.exportDiagram";
    private static final int POLL_MS = 250;
    private static final int LOGIN_ATTEMPTS = 240;      // one minute

    private static final List<String> pendingFiles = new ArrayList<>();
    private static boolean ready;

    private MacIntegration() {}

    /** True on macOS; -Dipd.mac.force=true lets the tests exercise this elsewhere. */
    static boolean active() {
        return "cocoa".equals(SWT.getPlatform()) || Boolean.getBoolean("ipd.mac.force");
    }

    public static void install(Display display) {
        if (!active()) return;
        display.addFilter(SWT.KeyDown, MacIntegration::onKeyDown);
        display.addListener(SWT.OpenDocument, e -> open(e.text));
        guard("command line", () -> {
            for (String arg : Platform.getApplicationArgs()) {
                if (isProcess(arg)) open(arg);
            }
        });
        display.timerExec(POLL_MS, () -> waitForWorkbench(display));
    }

    private static void waitForWorkbench(Display display) {
        if (display.isDisposed()) return;
        IWorkbenchWindow window = null;
        if (PlatformUI.isWorkbenchRunning() && !PlatformUI.getWorkbench().isStarting()) {
            window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        }
        if (window == null || window.getActivePage() == null) {
            display.timerExec(POLL_MS, () -> waitForWorkbench(display));
            return;
        }
        final IWorkbenchWindow w = window;
        guard("application menu", () -> hookApplicationMenu(display, w));
        guard("menus", () -> adjustMenus(display, w));
        guard("pinch to zoom", () -> hookPinch(w));
        ready = true;
        boolean openedFiles = !pendingFiles.isEmpty();
        for (String f : new ArrayList<>(pendingFiles)) open(f);
        pendingFiles.clear();
        // Someone who double-clicked a file wants that file, not a login window.
        if (!openedFiles) guard("startup login", () -> promptLogin(display, w, LOGIN_ATTEMPTS));
        System.out.println("[MacIntegration] ready");
    }

    // ------------------------------------------------------------ keyboard ---

    private static void onKeyDown(Event e) {
        if (!(e.widget instanceof Control)) return;
        if (e.keyCode == SWT.BS && (e.stateMask & SWT.MODIFIER_MASK) == 0 && deletesItems(e.widget)) {
            // The Mac "delete" key is Backspace. IPD's tables and the Edit > Delete
            // binding both wait for the forward-delete key, so report that instead.
            e.keyCode = SWT.DEL;
            e.character = SWT.DEL;
        } else if (e.stateMask == SWT.COMMAND && e.keyCode == 'a' && selectAll(e.widget)) {
            e.doit = false;
            e.type = SWT.None;
        }
    }

    /** Widgets where Delete means "remove the selected item", never "erase text". */
    private static boolean deletesItems(Object w) {
        return w instanceof Table || w instanceof Tree || w instanceof FigureCanvas;
    }

    private static boolean selectAll(Object w) {
        if (w instanceof Text) ((Text) w).selectAll();
        else if (w instanceof StyledText) ((StyledText) w).invokeAction(ST.SELECT_ALL);
        else if (w instanceof Combo) {
            Combo c = (Combo) w;
            c.setSelection(new org.eclipse.swt.graphics.Point(0, c.getText().length()));
        } else if (w instanceof CCombo) {
            CCombo c = (CCombo) w;
            c.setSelection(new org.eclipse.swt.graphics.Point(0, c.getText().length()));
        } else return false;
        return true;
    }

    // --------------------------------------------------------------- menus ---

    private static void hookApplicationMenu(Display display, IWorkbenchWindow window) {
        Menu menu = display.getSystemMenu();
        if (menu == null) return;
        for (MenuItem item : menu.getItems()) {
            ActionFactory factory;
            if (item.getID() == SWT.ID_ABOUT) factory = ActionFactory.ABOUT;
            else if (item.getID() == SWT.ID_PREFERENCES) factory = ActionFactory.PREFERENCES;
            else continue;                      // Quit already closes the workbench
            item.setEnabled(true);
            item.addListener(SWT.Selection, e -> {
                IWorkbenchWindow w = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
                ActionFactory.IWorkbenchAction action = factory.create(w == null ? window : w);
                try { action.run(); } finally { action.dispose(); }
            });
        }
    }

    private static void adjustMenus(Display display, IWorkbenchWindow window) {
        MenuManager bar = ((WorkbenchWindow) window).getMenuManager();
        IMenuManager file = bar.findMenuUsingPath("file");
        if (file != null && file.find(EXPORT_ID) == null) {
            Action export = new Action("Export Diagram\u2026") {
                @Override public void run() { DiagramExporter.exportActive(); }
            };
            export.setId(EXPORT_ID);
            file.insertAfter(ActionFactory.PRINT.getId(), export);
        }
        // Only drop IPD's own entries when macOS really offers replacements.
        if (display.getSystemMenu() != null || Boolean.getBoolean("ipd.mac.force")) {
            for (IContributionItem top : bar.getItems()) {
                if (!(top instanceof IMenuManager)) continue;
                IMenuManager m = (IMenuManager) top;
                for (ActionFactory f : new ActionFactory[] {
                        ActionFactory.QUIT, ActionFactory.ABOUT, ActionFactory.PREFERENCES }) {
                    if (m.find(f.getId()) != null) m.remove(f.getId());
                }
            }
        }
        bar.updateAll(true);
    }

    // --------------------------------------------------------------- files ---

    private static boolean isProcess(String path) {
        return path != null && path.toLowerCase().endsWith(".lpd");
    }

    static void open(String path) {
        if (!isProcess(path)) return;
        if (!ready) {
            pendingFiles.add(path);
            return;
        }
        guard("open " + path, () -> {
            File f = new File(path).getAbsoluteFile();
            IWorkbenchWindow w = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
            if (!f.isFile()) {
                MessageDialog.openError(w == null ? null : w.getShell(), "Open Process", "File not found:\n\n" + f);
                return;
            }
            FlowEditor.openEditor(new FlowEditorInput(f.getPath()));
            if (w != null) {
                if (w.getShell().getMinimized()) w.getShell().setMinimized(false);
                w.getShell().forceActive();
            }
        });
    }

    // ---------------------------------------------------------------- zoom ---

    private static void hookPinch(IWorkbenchWindow window) {
        window.getPartService().addPartListener(new IPartListener() {
            @Override public void partOpened(IWorkbenchPart part) { hookPinch(part); }
            @Override public void partActivated(IWorkbenchPart part) { hookPinch(part); }
            @Override public void partBroughtToTop(IWorkbenchPart part) { }
            @Override public void partClosed(IWorkbenchPart part) { }
            @Override public void partDeactivated(IWorkbenchPart part) { }
        });
        for (IWorkbenchPage page : window.getPages()) {
            for (IEditorReference ref : page.getEditorReferences()) {
                IEditorPart editor = ref.getEditor(false);
                if (editor != null) hookPinch(editor);
            }
        }
    }

    private static void hookPinch(IWorkbenchPart part) {
        if (!(part instanceof IEditorPart)) return;
        GraphicalViewer viewer = part.getAdapter(GraphicalViewer.class);
        ZoomManager zoom = part.getAdapter(ZoomManager.class);
        if (viewer == null || zoom == null || !(viewer.getControl() instanceof Canvas)) return;
        Control canvas = viewer.getControl();
        if (canvas.getData(EXPORT_ID) != null) return;
        canvas.setData(EXPORT_ID, Boolean.TRUE);
        final double[] start = { zoom.getZoom() };
        canvas.addListener(SWT.Gesture, e -> {
            if (e.detail == SWT.GESTURE_BEGIN) start[0] = zoom.getZoom();
            else if (e.detail == SWT.GESTURE_MAGNIFY) zoomTo(zoom, start[0] * e.magnification, e.x, e.y);
        });
    }

    /** Zoom so that the diagram point under (x, y) stays under the fingers. */
    static void zoomTo(ZoomManager zoom, double target, int x, int y) {
        double before = zoom.getZoom();
        double after = Math.max(zoom.getMinZoom(), Math.min(zoom.getMaxZoom(), target));
        if (Double.isNaN(after) || Math.abs(after - before) < 0.005) return;
        Viewport port = zoom.getViewport();
        Point view = port.getViewLocation().getCopy();
        zoom.setZoom(after);
        double k = after / before;
        zoom.setViewLocation(new Point((int) Math.round((view.x + x) * k - x),
                                       (int) Math.round((view.y + y) * k - y)));
    }

    // --------------------------------------------------------------- login ---

    private static void promptLogin(Display display, IWorkbenchWindow window, int attempts) {
        PreferenceStore prefs = DesignerPreferenceStore.getBPMPreferenceStore();
        if ("false".equalsIgnoreCase(prefs.getString("mac.loginAtStartup").trim())) return;
        if (PFServerConnection.isLoggedIn()) return;
        // renderLogin() parents its window on the active shell and has no null check,
        // so wait until IPD is frontmost, and stay out of the way of any dialog.
        if (display.getActiveShell() != window.getShell()) {
            if (attempts > 0) {
                display.timerExec(POLL_MS, () -> {
                    if (!window.getShell().isDisposed()) {
                        guard("startup login", () -> promptLogin(display, window, attempts - 1));
                    }
                });
            }
            return;
        }
        display.asyncExec(() -> guard("startup login", () -> {
            IContributionItem item = findLogin(window);
            if (item instanceof org.eclipse.jface.action.ActionContributionItem) {
                ((org.eclipse.jface.action.ActionContributionItem) item).getAction().run();
            } else {
                new LoginAction(window).run();
            }
        }));
    }

    private static IContributionItem findLogin(IWorkbenchWindow window) {
        IMenuManager tools = ((WorkbenchWindow) window).getMenuManager().findMenuUsingPath("tools");
        return tools == null ? null : tools.find(LoginAction.ID);
    }

    // ------------------------------------------------------------- helpers ---

    private static void guard(String what, Runnable r) {
        try {
            r.run();
        } catch (Throwable t) {
            System.out.println("[MacIntegration] " + what + " failed: " + t);
            t.printStackTrace(System.out);
        }
    }
}
