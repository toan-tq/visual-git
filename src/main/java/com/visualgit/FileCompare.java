package com.visualgit;

import com.visualgit.SyntaxHighlighter.Language;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.custom.StyleRange;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.events.PaintEvent;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.FontMetrics;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.LineAttributes;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.MessageBox;
import org.eclipse.swt.widgets.Monitor;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Side-by-side (and unified) comparison of two texts, as a window of its own or embedded in GitLog.
 *
 * <p><b>Model and view.</b> The diff is always computed on the full text of both sides (the model).
 * Normally each pane shows its model directly and can be edited. With "Collapse" on, the panes show
 * a folded view in which long unchanged runs are replaced by a marker line; they are then read-only
 * and the model lives in {@link #foldedLeft} / {@link #foldedRight}. Saving, taking changes and the
 * unsaved-changes check always use the model, never the folded view.
 *
 * <p><b>Alignment.</b> Both panes use the same line pitch (see {@link #alignPanes}) and the shorter
 * side of every change gets a vertical indent, so equal lines sit at the same height and one scroll
 * position fits both panes.
 */
public class FileCompare {

    // ── Types ──────────────────────────────────────────────────────────────────

    private enum DiffType { EQUAL, ADDED, REMOVED, CHANGED, HIDDEN }

    /** One change: left model lines [ls, le) against right model lines [rs, re). */
    private static final class Block {
        final int ls, le, rs, re;
        final DiffType type;
        Block(int ls, int le, int rs, int re) {
            this.ls = ls; this.le = le; this.rs = rs; this.re = re;
            type = ls == le ? DiffType.ADDED : rs == re ? DiffType.REMOVED : DiffType.CHANGED;
        }
        int leftCount()  { return le - ls; }
        int rightCount() { return re - rs; }
    }

    // ── Layout constants ───────────────────────────────────────────────────────

    private static final int GUTTER_WIDTH = 44;
    private static final int OVERVIEW_WIDTH = 12;
    private static final int BAR_WIDTH = 3;            // change bar at the edge of the number column
    private static final int LN_PAD_LEFT = 10;         // bar + gap before the digits
    private static final int LN_PAD_RIGHT = 8;         // gap between digits and text
    private static final int LN_MIN_WIDTH = 40;
    private static final int UNI_COL_PAD = 6;          // padding inside each unified number column
    private static final int ICON = 16;                // toolbar icon box
    private static final int BTN_H = 28;
    private static final int MERGE_BTN = 16;           // gutter merge-arrow buttons
    private static final int COLLAPSE_THRESHOLD = 8;   // unchanged runs longer than this can fold
    private static final int RECOMPUTE_DELAY_MS = 150; // debounce after typing
    private static final int MAX_PRIMED_LINES = 400;
    private static final int INNER_MAX_LINE = 2000;    // longer lines get a prefix/suffix highlight
    private static final long INNER_MAX_CELLS = 250_000;
    private static final int PAIR_MAX_CELLS = 2500;    // similarity pairing inside a change block
    private static final int HATCH_STEP = 7;

    // ── Icons (16-unit grid, stroked; see drawIcon) ────────────────────────────

    private static final String IC_PREV = "M8 13 V3 M4 7 L8 3 L12 7";
    private static final String IC_NEXT = "M8 3 V13 M4 9 L8 13 L12 9";
    private static final String IC_TAKE_L2R = "M2 8 H11 M8 5 L11 8 L8 11 M14 3 V13";
    private static final String IC_TAKE_R2L = "M14 8 H5 M8 5 L5 8 L8 11 M2 3 V13";
    private static final String IC_SWAP = "M3 5 H13 M10 2 L13 5 L10 8 M13 11 H3 M6 8 L3 11 L6 14";
    private static final String IC_SAVE = "M2.5 2.5 H10.5 L13.5 5.5 V13.5 H2.5 Z M5 2.5 V5.5 H10 V2.5 M5 13.5 V9.5 H11 V13.5";
    private static final String IC_WHITESPACE = "M2 9 V12.5 H14 V9";
    private static final String IC_COLLAPSE = "M4.5 2 L8 5.5 L11.5 2 M4.5 14 L8 10.5 L11.5 14 M2 8 H14";
    private static final String IC_SIDE_BY_SIDE = "M2 3 H14 V13 H2 Z M8 3 V13";
    private static final String IC_UNIFIED = "M2 3 H14 V13 H2 Z M4.5 6.5 H11.5 M4.5 9.5 H11.5";
    private static final String IC_MINUS = "M4 8 H12";
    private static final String IC_PLUS = "M4 8 H12 M8 4 V12";
    private static final String IC_OPEN = "M2 4.5 H6.5 L8 6 H14 V12.5 H2 Z";
    private static final String IC_LOCK = "M4 7.5 H12 V13.5 H4 Z M5.5 7.5 V5.5 L6.5 3.5 H9.5 L10.5 5.5 V7.5";
    private static final String IC_CLOSE = "M4.5 4.5 L11.5 11.5 M11.5 4.5 L4.5 11.5";
    private static final String IC_ARROW_RIGHT = "M4 8 H12 M9 5 L12 8 L9 11";
    private static final String IC_ARROW_LEFT = "M12 8 H4 M7 5 L4 8 L7 11";

    // ── Configuration ──────────────────────────────────────────────────────────

    private final Display sharedDisplay;
    private final Shell parentShell;
    private boolean embedded;
    private FileSide leftSide, rightSide;
    private Language leftLang = Language.PLAIN, rightLang = Language.PLAIN;

    // ── Widgets ────────────────────────────────────────────────────────────────

    private Composite root;
    private Shell windowShell;
    private StyledText leftText, rightText, unifiedText;
    private Canvas leftNums, rightNums, unifiedNums, gutter, overview;
    private Canvas leftHeader, rightHeader, unifiedHeader, statusBar;
    private SashForm sash;
    private Composite unifiedPanel;
    private Label changeIndicator, contextLabel;
    private ToolButton prevBtn, nextBtn, takeL2RBtn, takeR2LBtn, swapBtn, saveBtn;
    private ToolButton wsBtn, collapseBtn, ctxMinusBtn, ctxPlusBtn, sideBySideBtn, unifiedBtn;
    private final boolean[] hoverOpen = new boolean[2];

    // Find
    private Composite findBar;
    private Text findField;
    private Label findCount;
    private final List<int[]> leftMatches = new ArrayList<>();
    private final List<int[]> rightMatches = new ArrayList<>();
    private int findIndex = -1;
    private StyledText lastFocused;

    // ── Resources ──────────────────────────────────────────────────────────────

    private Palette pal;
    private Font monoFont, uiFont, uiBold, uiSmall;  // uiFont is the system font: never disposed
    private int headerHeight = 28, statusHeight = 24, digitWidth = 8;
    private Display keyDisplay;
    private Listener keyFilter;
    private boolean resourcesDisposed;

    // ── Diff state (model coordinates) ─────────────────────────────────────────

    private String[] leftModel = { "" }, rightModel = { "" };
    private DiffType[] leftTypes = { DiffType.EQUAL }, rightTypes = { DiffType.EQUAL };
    private int[][] leftInner = new int[1][], rightInner = new int[1][];
    private boolean[] leftBlockState = new boolean[1], rightBlockState = new boolean[1];
    private final List<Block> blocks = new ArrayList<>();
    private int current = -1;   // selected change
    private int hovered = -1;   // change under the mouse in the gutter

    // ── View state ─────────────────────────────────────────────────────────────

    private boolean collapseEqual, ignoreWhitespace, unifiedMode;
    private int foldContext = 3;
    private final Set<Integer> expandedRegions = new HashSet<>();
    private String[] foldedLeft, foldedRight;   // the model while the panes show a folded view
    private int[] leftV2M, rightV2M;            // view line → model line (marker: -(hiddenStart + 2))
    private int[] leftM2V, rightM2V;            // model line → view line (hidden lines → their marker)
    private int pitch = 15;                     // shared line pitch: text height + line spacing
    private final List<Integer> leftIndented = new ArrayList<>(), rightIndented = new ArrayList<>();
    private int lineNumberWidth = LN_MIN_WIDTH, unifiedNumWidth = 2 * LN_MIN_WIDTH;
    private boolean leftDirty, rightDirty;
    private boolean suppressModify, syncingScroll, navigating;
    private int lastTopLeft = -1, lastTopRight = -1;
    private boolean recomputePending;
    private final Runnable recomputeTask = this::recomputeDiff;
    private String statusMessage;
    private boolean statusIsError;

    // Unified view
    private DiffType[] uniTypes = new DiffType[0];
    private int[] uniLeft = new int[0], uniRight = new int[0], uniHunkLine = new int[0];

    // ── Entry points ───────────────────────────────────────────────────────────

    public static void main(String[] args) {
        new FileCompare(args).run();
    }

    public FileCompare(String[] args) {
        this(args.length >= 1 ? args[0] : null, args.length >= 2 ? args[1] : null, null, null);
    }

    public FileCompare(String left, String right, Display sharedDisplay) {
        this(left, right, sharedDisplay, null);
    }

    /** Compare two files on disk; a path that does not exist yet shows as empty and can be created. */
    public FileCompare(String left, String right, Display sharedDisplay, Shell parentShell) {
        this(sideFor(left), sideFor(right), sharedDisplay, parentShell);
    }

    /** Compare two prepared sides, e.g. a git revision (read-only) against a working-tree file. */
    FileCompare(FileSide left, FileSide right, Display sharedDisplay, Shell parentShell) {
        this.leftSide = left != null ? left : FileSide.empty("", null);
        this.rightSide = right != null ? right : FileSide.empty("", null);
        this.sharedDisplay = sharedDisplay;
        this.parentShell = parentShell;
    }

    private static FileSide sideFor(String path) {
        return path == null || path.isEmpty() ? FileSide.empty("", null) : FileSide.fromFile(path, false);
    }

    public void run() {
        Display.setAppName("FileCompare");
        Display display = new Display();
        AppTheme.init(display);
        Shell shell = createShell(display);
        shell.open();
        while (!shell.isDisposed()) {
            if (!display.readAndDispatch()) display.sleep();
        }
        disposeResources();
        AppTheme.dispose();
        display.dispose();
    }

    public void openWindow() {
        createShell(sharedDisplay).open();
    }

    /** Create the diff view as an embedded, read-only panel inside the given parent. */
    public void createPanel(Composite parent) {
        embedded = true;
        initResources(parent.getDisplay());
        buildUI(parent);
        loadPanes();
    }

    /**
     * Show new content in the embedded panel. Labels such as {@code "HEAD:src/A.java"},
     * {@code "src/A.java (working tree)"} or {@code "(deleted)"} become a file name plus a badge.
     */
    public void setContent(String leftContent, String rightContent, String leftLabelText, String rightLabelText) {
        String[] l = parseLabel(leftLabelText), r = parseLabel(rightLabelText);
        setSides(FileSide.fromText(leftContent, l[0], l[1]), FileSide.fromText(rightContent, r[0], r[1]));
    }

    /** Replace both sides (embedded use). */
    void setSides(FileSide left, FileSide right) {
        leftSide = left != null ? left : FileSide.empty("", null);
        rightSide = right != null ? right : FileSide.empty("", null);
        if (leftText == null || leftText.isDisposed()) return;
        loadPanes();
    }

    private Shell createShell(Display display) {
        Shell shell = new Shell(display);
        windowShell = shell;
        Rectangle screen = getTargetMonitor(display).getClientArea();
        int w = (int) (screen.width * 0.9);
        int h = (int) (screen.height * 0.9);
        shell.setSize(w, h);
        shell.setLocation(screen.x + (screen.width - w) / 2, screen.y + (screen.height - h) / 2);
        shell.setLayout(new FillLayout());
        initResources(display);
        buildUI(shell);
        shell.addListener(SWT.Close, e -> {
            if (!confirmClose()) e.doit = false;
        });
        loadPanes();
        return shell;
    }

    /** The monitor the parent window is on, or the primary monitor. */
    private Monitor getTargetMonitor(Display display) {
        if (parentShell != null && !parentShell.isDisposed()) {
            Rectangle b = parentShell.getBounds();
            int cx = b.x + b.width / 2, cy = b.y + b.height / 2;
            for (Monitor m : display.getMonitors()) {
                if (m.getBounds().contains(cx, cy)) return m;
            }
        }
        return display.getPrimaryMonitor();
    }

    public void disposeResources() {
        if (resourcesDisposed) return;
        resourcesDisposed = true;
        if (keyFilter != null && keyDisplay != null && !keyDisplay.isDisposed()) {
            keyDisplay.removeFilter(SWT.KeyDown, keyFilter);
            keyDisplay.timerExec(-1, recomputeTask);
        }
        if (monoFont != null && !monoFont.isDisposed()) monoFont.dispose();
        if (uiBold != null && !uiBold.isDisposed()) uiBold.dispose();
        if (uiSmall != null && !uiSmall.isDisposed()) uiSmall.dispose();
        if (pal != null) pal.dispose();
    }

    // ── Resources ──────────────────────────────────────────────────────────────

    /** Light-theme colours, created per instance and disposed with it. */
    private static final class Palette {
        private final List<Color> all = new ArrayList<>();
        final Color modLine, modNum, modInner, modBar;
        final Color addLine, addNum, addInner, addBar;
        final Color delLine, delNum, delInner, delBar;
        final Color gapBase, gapHatch;
        final Color chrome, chromeBorder, divider, white;
        final Color numBg, numFg, numFgStrong;
        final Color text, textDim, textFaint;
        final Color badgeBg, badgeFg, dirty, outline, error;
        final Color foldBg, foldFg;
        final Color hover, pressed, toggledBg, toggledBorder, toggledFg, iconFg, iconFaded;
        final Color findMatch, findCurrent, mergeBtn, mergeBtnHover;

        Palette(Display d) {
            modLine = c(d, 0xECF2FD); modNum = c(d, 0xD7E4FA); modInner = c(d, 0xBCD2F6); modBar = c(d, 0x2F6FDB);
            addLine = c(d, 0xE8F6EC); addNum = c(d, 0xD2EFDA); addInner = c(d, 0xAEE3BD); addBar = c(d, 0x2DA44E);
            delLine = c(d, 0xFDEDED); delNum = c(d, 0xFAD6D6); delInner = c(d, 0xF4B6B6); delBar = c(d, 0xCF222E);
            gapBase = c(d, 0xF7F8FA); gapHatch = c(d, 0xE1E4E8);
            chrome = c(d, 0xF6F8FA); chromeBorder = c(d, 0xD0D7DE); divider = c(d, 0xE6E8EB); white = c(d, 0xFFFFFF);
            numBg = c(d, 0xFAFBFC); numFg = c(d, 0x8C959F); numFgStrong = c(d, 0x57606A);
            text = c(d, 0x1F2328); textDim = c(d, 0x656D76); textFaint = c(d, 0x8C959F);
            badgeBg = c(d, 0xEAEEF2); badgeFg = c(d, 0x424A53); dirty = c(d, 0xBF8700);
            outline = c(d, 0x57606A); error = c(d, 0xCF222E);
            foldBg = c(d, 0xF1F4F8); foldFg = c(d, 0x0969DA);
            hover = c(d, 0xE6EAEF); pressed = c(d, 0xD5DBE2);
            toggledBg = c(d, 0xDCEBFE); toggledBorder = c(d, 0x8DB8F0); toggledFg = c(d, 0x0B4FAE);
            iconFg = c(d, 0x3D444D); iconFaded = c(d, 0xB6BDC5);
            findMatch = c(d, 0xFFF0A0); findCurrent = c(d, 0xFFC266);
            mergeBtn = c(d, 0x57606A); mergeBtnHover = c(d, 0x24292F);
        }

        private Color c(Display d, int rgb) {
            Color col = new Color(d, (rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF);
            all.add(col);
            return col;
        }

        void dispose() {
            for (Color col : all) if (!col.isDisposed()) col.dispose();
        }
    }

    private void initResources(Display d) {
        AppTheme.init(d);
        if (pal != null) return;
        pal = new Palette(d);
        monoFont = new Font(d, AppTheme.MONO_FONT, AppTheme.MONO_SIZE, SWT.NORMAL);
        uiFont = d.getSystemFont();
        FontData base = uiFont.getFontData()[0];
        FontData bold = new FontData(base.getName(), base.getHeight(), SWT.BOLD);
        uiBold = new Font(d, bold);
        FontData small = new FontData(base.getName(), Math.max(8, base.getHeight() - 1), SWT.NORMAL);
        uiSmall = new Font(d, small);

        Image probe = new Image(d, 1, 1);
        GC gc = new GC(probe);
        try {
            gc.setFont(uiBold);
            headerHeight = Math.max(28, gc.getFontMetrics().getHeight() + 14);
            gc.setFont(uiSmall);
            statusHeight = Math.max(22, gc.getFontMetrics().getHeight() + 10);
            gc.setFont(monoFont);
            digitWidth = gc.textExtent("0").x;
        } finally {
            gc.dispose();
            probe.dispose();
        }
    }

    // ── UI construction ────────────────────────────────────────────────────────

    private static GridLayout grid(int columns, int marginW, int marginH, int hSpacing, int vSpacing) {
        GridLayout gl = new GridLayout(columns, false);
        gl.marginWidth = marginW;
        gl.marginHeight = marginH;
        gl.horizontalSpacing = hSpacing;
        gl.verticalSpacing = vSpacing;
        return gl;
    }

    private void buildUI(Composite parent) {
        root = new Composite(parent, SWT.NONE);
        if (parent.getLayout() instanceof GridLayout) {
            root.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        }
        root.setLayout(grid(1, 0, 0, 0, 0));
        root.setBackground(pal.chrome);
        root.addListener(SWT.Dispose, e -> disposeResources());

        createToolbar(root);
        hline(root);
        createFindBar(root);

        sash = new SashForm(root, SWT.HORIZONTAL | SWT.SMOOTH);
        sash.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        sash.setBackground(pal.chromeBorder);

        Composite leftPanel = new Composite(sash, SWT.NONE);
        leftPanel.setLayout(grid(2, 0, 0, 0, 0));
        leftPanel.setBackground(pal.white);
        leftHeader = createHeader(leftPanel, 2, true);
        leftNums = createNumberColumn(leftPanel);
        leftText = createText(leftPanel, true);

        Composite rightPanel = new Composite(sash, SWT.NONE);
        rightPanel.setLayout(grid(4, 0, 0, 0, 0));
        rightPanel.setBackground(pal.white);
        rightHeader = createHeader(rightPanel, 4, false);
        gutter = new Canvas(rightPanel, SWT.DOUBLE_BUFFERED);
        GridData ggd = new GridData(SWT.LEFT, SWT.FILL, false, true);
        ggd.widthHint = GUTTER_WIDTH;
        gutter.setLayoutData(ggd);
        rightNums = createNumberColumn(rightPanel);
        rightText = createText(rightPanel, false);
        overview = new Canvas(rightPanel, SWT.DOUBLE_BUFFERED);
        GridData ogd = new GridData(SWT.LEFT, SWT.FILL, false, true);
        ogd.widthHint = OVERVIEW_WIDTH;
        overview.setLayoutData(ogd);
        overview.setToolTipText("Overview of all changes — click to jump");
        sash.setWeights(new int[] { 50, 50 });

        unifiedPanel = new Composite(root, SWT.NONE);
        unifiedPanel.setLayout(grid(2, 0, 0, 0, 0));
        unifiedPanel.setBackground(pal.white);
        GridData ugd = new GridData(SWT.FILL, SWT.FILL, true, true);
        ugd.exclude = true;
        unifiedPanel.setLayoutData(ugd);
        unifiedPanel.setVisible(false);
        unifiedHeader = new Canvas(unifiedPanel, SWT.DOUBLE_BUFFERED);
        GridData uhd = new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1);
        uhd.heightHint = headerHeight;
        unifiedHeader.setLayoutData(uhd);
        unifiedHeader.addPaintListener(e -> paintUnifiedHeader(e.gc));
        unifiedNums = new Canvas(unifiedPanel, SWT.DOUBLE_BUFFERED);
        GridData und = new GridData(SWT.LEFT, SWT.FILL, false, true);
        und.widthHint = unifiedNumWidth;
        unifiedNums.setLayoutData(und);
        unifiedText = new StyledText(unifiedPanel, SWT.V_SCROLL | SWT.H_SCROLL | SWT.READ_ONLY);
        unifiedText.setFont(monoFont);
        unifiedText.setTabs(4);
        unifiedText.setLeftMargin(6);
        unifiedText.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        unifiedNums.addPaintListener(this::paintUnifiedNumbers);
        unifiedText.addPaintListener(e -> unifiedNums.redraw());

        if (!embedded) {
            hline(root);
            statusBar = new Canvas(root, SWT.DOUBLE_BUFFERED);
            GridData sgd = new GridData(SWT.FILL, SWT.BOTTOM, true, false);
            sgd.heightHint = statusHeight;
            statusBar.setLayoutData(sgd);
            statusBar.addPaintListener(e -> paintStatus(e.gc));
        }

        leftNums.addPaintListener(e -> paintNumbers(e, true));
        rightNums.addPaintListener(e -> paintNumbers(e, false));
        gutter.addPaintListener(this::paintGutter);
        overview.addPaintListener(this::paintOverview);
        setupGutterMouse();
        setupOverviewMouse();
        setupFoldClicks();
        installKeyFilter();
    }

    private void hline(Composite parent) {
        Label line = new Label(parent, SWT.NONE);
        GridData gd = new GridData(SWT.FILL, SWT.TOP, true, false);
        gd.heightHint = 1;
        line.setLayoutData(gd);
        line.setBackground(pal.chromeBorder);
    }

    private Canvas createNumberColumn(Composite parent) {
        Canvas c = new Canvas(parent, SWT.DOUBLE_BUFFERED);
        GridData gd = new GridData(SWT.LEFT, SWT.FILL, false, true);
        gd.widthHint = lineNumberWidth;
        c.setLayoutData(gd);
        return c;
    }

    private StyledText createText(Composite parent, boolean left) {
        StyledText st = new StyledText(parent, SWT.V_SCROLL | SWT.H_SCROLL);
        st.setFont(monoFont);
        st.setTabs(4);
        st.setLeftMargin(6);
        st.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        // Keep the widget text "\n"-only: Enter on Windows and pasted text may bring "\r\n"
        st.addVerifyListener(e -> {
            if (e.text != null && e.text.indexOf('\r') >= 0) e.text = FileSide.normalize(e.text);
        });
        st.addExtendedModifyListener(e -> {
            if (suppressModify) return;
            statusMessage = null;
            (left ? leftNums : rightNums).redraw();
            scheduleRecompute();
        });
        st.addListener(SWT.FocusIn, e -> lastFocused = st);
        st.addCaretListener(e -> {
            if (!navigating && !suppressModify) selectBlockAtCaret(left);
            if (statusBar != null && !statusBar.isDisposed()) statusBar.redraw();
        });
        st.addPaintListener(e -> onTextPaint(e, left));
        return st;
    }

    // ── Toolbar ────────────────────────────────────────────────────────────────

    private static String keys(String mac, String other) {
        return AppTheme.IS_MAC ? mac : other;
    }

    private void createToolbar(Composite parent) {
        Composite bar = new Composite(parent, SWT.NONE);
        bar.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        bar.setBackground(pal.chrome);

        prevBtn = new ToolButton(bar, IC_PREV, null,
            "Previous change  (" + keys("⌥⌘↑", "Alt+Up") + ", Shift+F7)", this::goToPrevChange);
        nextBtn = new ToolButton(bar, IC_NEXT, null,
            "Next change  (" + keys("⌥⌘↓", "Alt+Down") + ", F7)", this::goToNextChange);
        changeIndicator = new Label(bar, SWT.CENTER);
        changeIndicator.setBackground(pal.chrome);
        changeIndicator.setForeground(pal.textDim);
        GridData cid = new GridData(SWT.CENTER, SWT.CENTER, false, false);
        cid.widthHint = 86;
        changeIndicator.setLayoutData(cid);

        if (!embedded) {
            separator(bar);
            takeL2RBtn = new ToolButton(bar, IC_TAKE_L2R, null,
                "Copy the selected change to the right  (" + keys("⌥⌘→", "Alt+Right") + ")",
                () -> takeCurrent(true));
            takeR2LBtn = new ToolButton(bar, IC_TAKE_R2L, null,
                "Copy the selected change to the left  (" + keys("⌥⌘←", "Alt+Left") + ")",
                () -> takeCurrent(false));
            swapBtn = new ToolButton(bar, IC_SWAP, null, "Swap left and right", this::swapSides);
            separator(bar);
            saveBtn = new ToolButton(bar, IC_SAVE, "Save", "Save changes  (" + keys("⌘S", "Ctrl+S") + ")",
                this::saveFiles);
        }

        separator(bar);
        wsBtn = new ToolButton(bar, IC_WHITESPACE, "Ignore whitespace",
            "Treat lines that differ only in spaces or tabs as equal", this::toggleIgnoreWhitespace);
        collapseBtn = new ToolButton(bar, IC_COLLAPSE, "Collapse",
            "Hide long runs of unchanged lines", this::toggleCollapse);
        ctxMinusBtn = new ToolButton(bar, IC_MINUS, null, "Fewer context lines around changes",
            () -> changeContext(-1));
        contextLabel = new Label(bar, SWT.CENTER);
        contextLabel.setBackground(pal.chrome);
        contextLabel.setForeground(pal.textDim);
        contextLabel.setToolTipText("Context lines kept around each change when collapsed");
        GridData cld = new GridData(SWT.CENTER, SWT.CENTER, false, false);
        cld.widthHint = 22;
        contextLabel.setLayoutData(cld);
        ctxPlusBtn = new ToolButton(bar, IC_PLUS, null, "More context lines around changes",
            () -> changeContext(1));

        Label spacer = new Label(bar, SWT.NONE);
        spacer.setBackground(pal.chrome);
        spacer.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        sideBySideBtn = new ToolButton(bar, IC_SIDE_BY_SIDE, "Side by side", "Show both files next to each other",
            () -> setUnifiedMode(false));
        unifiedBtn = new ToolButton(bar, IC_UNIFIED, "Unified", "Show removed and added lines in one column",
            () -> setUnifiedMode(true));

        bar.setLayout(grid(bar.getChildren().length, 8, embedded ? 2 : 4, 2, 0));
    }

    private void separator(Composite bar) {
        Canvas sep = new Canvas(bar, SWT.NONE);
        sep.setBackground(pal.chrome);
        GridData gd = new GridData(SWT.CENTER, SWT.CENTER, false, false);
        gd.widthHint = 13;
        gd.heightHint = 18;
        sep.setLayoutData(gd);
        sep.addPaintListener(e -> {
            e.gc.setForeground(pal.chromeBorder);
            e.gc.drawLine(6, 0, 6, 18);
        });
    }

    /** Flat toolbar button painted on a canvas: vector icon, optional caption, hover/pressed/toggled. */
    private final class ToolButton {
        final Canvas canvas;
        final String icon, text;
        final Runnable action;
        boolean enabled = true, toggled, hover, pressed;

        ToolButton(Composite parent, String icon, String text, String tooltip, Runnable action) {
            this.icon = icon;
            this.text = text;
            this.action = action;
            canvas = new Canvas(parent, SWT.DOUBLE_BUFFERED | SWT.NO_FOCUS);
            canvas.setBackground(parent.getBackground());
            canvas.setToolTipText(tooltip);
            int width = 8 + ICON + 8;
            if (text != null) {
                GC gc = new GC(canvas);
                gc.setFont(uiFont);
                width += gc.textExtent(text).x + 2;
                gc.dispose();
            }
            GridData gd = new GridData(SWT.CENTER, SWT.CENTER, false, false);
            gd.widthHint = width;
            gd.heightHint = embedded ? BTN_H - 2 : BTN_H;
            canvas.setLayoutData(gd);
            canvas.addPaintListener(e -> paint(e.gc));
            canvas.addListener(SWT.MouseEnter, e -> { hover = true; canvas.redraw(); });
            canvas.addListener(SWT.MouseExit, e -> { hover = false; pressed = false; canvas.redraw(); });
            canvas.addListener(SWT.MouseDown, e -> {
                if (e.button == 1 && enabled) { pressed = true; canvas.redraw(); }
            });
            canvas.addListener(SWT.MouseUp, e -> {
                if (e.button != 1) return;
                boolean fire = pressed && enabled && canvas.getClientArea().contains(e.x, e.y);
                pressed = false;
                canvas.redraw();
                if (fire && this.action != null) this.action.run();
            });
        }

        void setEnabled(boolean on) {
            if (canvas.isDisposed() || enabled == on) return;
            enabled = on;
            canvas.redraw();
        }

        void setToggled(boolean on) {
            if (canvas.isDisposed() || toggled == on) return;
            toggled = on;
            canvas.redraw();
        }

        private void paint(GC gc) {
            Rectangle r = canvas.getClientArea();
            gc.setBackground(canvas.getBackground());
            gc.fillRectangle(r);
            gc.setAntialias(SWT.ON);
            Color bg = null;
            if (toggled) bg = pal.toggledBg;
            if (enabled && pressed) bg = pal.pressed;
            else if (enabled && hover && !toggled) bg = pal.hover;
            if (bg != null) {
                gc.setBackground(bg);
                gc.fillRoundRectangle(r.x, r.y + 1, r.width - 1, r.height - 2, 8, 8);
            }
            if (toggled) {
                gc.setForeground(pal.toggledBorder);
                gc.drawRoundRectangle(r.x, r.y + 1, r.width - 1, r.height - 3, 8, 8);
            }
            Color fg = !enabled ? pal.iconFaded : toggled ? pal.toggledFg : pal.iconFg;
            int iy = (r.height - ICON) / 2;
            drawIcon(gc, icon, 8, iy, ICON, fg);
            if (text != null) {
                gc.setFont(uiFont);
                gc.setForeground(!enabled ? pal.iconFaded : toggled ? pal.toggledFg : pal.text);
                Point te = gc.textExtent(text);
                gc.drawText(text, 8 + ICON + 6, (r.height - te.y) / 2, true);
            }
        }
    }

    /**
     * Stroke a tiny SVG-like path ({@code M x y}, {@code L x y}, {@code H x}, {@code V y}, {@code Z};
     * absolute coordinates on a 16-unit grid) into a {@code size}-pixel box at (x, y).
     */
    private static void drawIcon(GC gc, String spec, float x, float y, float size, Color fg) {
        if (spec == null) return;
        float k = size / 16f;
        org.eclipse.swt.graphics.Path path = new org.eclipse.swt.graphics.Path(gc.getDevice());
        float cx = 0, cy = 0, sx = 0, sy = 0;
        char cmd = 'M';
        int i = 0, n = spec.length();
        float[] num = new float[1];
        while (i < n) {
            char ch = spec.charAt(i);
            if (ch == ' ' || ch == ',') { i++; continue; }
            if (Character.isLetter(ch)) {
                cmd = ch;
                i++;
                if (cmd == 'Z') { path.close(); cx = sx; cy = sy; }
                continue;
            }
            i = readNumber(spec, i, num);
            float a = num[0];
            switch (cmd) {
                case 'M':
                    i = readNumber(spec, skipSpaces(spec, i), num);
                    cx = a; cy = num[0]; sx = cx; sy = cy;
                    path.moveTo(x + cx * k, y + cy * k);
                    cmd = 'L';
                    break;
                case 'L':
                    i = readNumber(spec, skipSpaces(spec, i), num);
                    cx = a; cy = num[0];
                    path.lineTo(x + cx * k, y + cy * k);
                    break;
                case 'H':
                    cx = a;
                    path.lineTo(x + cx * k, y + cy * k);
                    break;
                case 'V':
                    cy = a;
                    path.lineTo(x + cx * k, y + cy * k);
                    break;
                default:
                    break;
            }
        }
        gc.setAntialias(SWT.ON);
        gc.setForeground(fg);
        gc.setLineAttributes(new LineAttributes(Math.max(1.25f, 1.5f * k), SWT.CAP_ROUND, SWT.JOIN_ROUND));
        gc.drawPath(path);
        gc.setLineAttributes(new LineAttributes(1));
        path.dispose();
    }

    private static int skipSpaces(String s, int i) {
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == ',')) i++;
        return i;
    }

    private static int readNumber(String s, int i, float[] out) {
        int start = i;
        if (i < s.length() && (s.charAt(i) == '-' || s.charAt(i) == '+')) i++;
        while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.')) i++;
        out[0] = i > start ? Float.parseFloat(s.substring(start, i)) : 0f;
        return i;
    }

    /** Enable, disable and toggle toolbar controls to match the current state. */
    private void updateControls() {
        if (prevBtn == null || prevBtn.canvas.isDisposed()) return;
        boolean any = !blocks.isEmpty();
        prevBtn.setEnabled(any);
        nextBtn.setEnabled(any);
        boolean hasCurrent = current >= 0 && current < blocks.size() && !unifiedMode;
        if (takeL2RBtn != null) {
            takeL2RBtn.setEnabled(hasCurrent && canEdit(false));
            takeR2LBtn.setEnabled(hasCurrent && canEdit(true));
            saveBtn.setEnabled(anySavable());
        }
        wsBtn.setToggled(ignoreWhitespace);
        collapseBtn.setToggled(collapseEqual);
        ctxMinusBtn.setEnabled(collapseEqual && foldContext > 1);
        ctxPlusBtn.setEnabled(collapseEqual);
        contextLabel.setText(String.valueOf(foldContext));
        contextLabel.setForeground(collapseEqual ? pal.textDim : pal.iconFaded);
        sideBySideBtn.setToggled(!unifiedMode);
        unifiedBtn.setToggled(unifiedMode);

        String indicator;
        if (blocks.isEmpty()) indicator = leftModel.length + rightModel.length > 2 ? "No changes" : "";
        else if (current < 0) indicator = blocks.size() == 1 ? "1 change" : blocks.size() + " changes";
        else indicator = (current + 1) + " / " + blocks.size();
        if (!indicator.equals(changeIndicator.getText())) changeIndicator.setText(indicator);
        if (statusBar != null && !statusBar.isDisposed()) statusBar.redraw();
    }

    // ── Pane headers ───────────────────────────────────────────────────────────

    private Canvas createHeader(Composite parent, int span, boolean left) {
        Canvas c = new Canvas(parent, SWT.DOUBLE_BUFFERED);
        GridData gd = new GridData(SWT.FILL, SWT.TOP, true, false, span, 1);
        gd.heightHint = headerHeight;
        c.setLayoutData(gd);
        int idx = left ? 0 : 1;
        c.addPaintListener(e -> paintHeader(e.gc, c, left));
        c.addListener(SWT.MouseMove, e -> {
            boolean over = openButtonRect(c).contains(e.x, e.y);
            if (over != hoverOpen[idx]) { hoverOpen[idx] = over; c.redraw(); }
        });
        c.addListener(SWT.MouseExit, e -> {
            if (hoverOpen[idx]) { hoverOpen[idx] = false; c.redraw(); }
        });
        c.addListener(SWT.MouseUp, e -> {
            if (e.button == 1 && openButtonRect(c).contains(e.x, e.y)) openFile(left);
        });
        return c;
    }

    private Rectangle openButtonRect(Canvas c) {
        if (embedded) return new Rectangle(0, 0, 0, 0);
        Rectangle r = c.getClientArea();
        return new Rectangle(r.width - 8 - 26, (r.height - 22) / 2, 26, 22);
    }

    private void paintHeader(GC gc, Canvas c, boolean left) {
        Rectangle r = c.getClientArea();
        gc.setBackground(pal.chrome);
        gc.fillRectangle(r);
        gc.setForeground(pal.chromeBorder);
        gc.drawLine(0, r.height - 1, r.width, r.height - 1);
        gc.setAntialias(SWT.ON);
        FileSide side = left ? leftSide : rightSide;
        boolean dirty = left ? leftDirty : rightDirty;
        int x = (left ? 0 : GUTTER_WIDTH) + 10;
        int cy = r.height / 2;

        StringBuilder tip = new StringBuilder();
        String full = side.path != null ? side.path : side.displayPath;
        if (full != null && !full.isEmpty()) tip.append(full);
        if (side.badge != null) tip.append(tip.length() > 0 ? "\n" : "").append(side.badge);

        int right = r.width - 10;
        if (!embedded) {
            Rectangle ob = openButtonRect(c);
            if (hoverOpen[left ? 0 : 1]) {
                gc.setBackground(pal.hover);
                gc.fillRoundRectangle(ob.x, ob.y, ob.width, ob.height, 8, 8);
            }
            drawIcon(gc, IC_OPEN, ob.x + 5, ob.y + 3, ICON, pal.iconFg);
            right = ob.x - 8;
        }
        String format = side.loadError != null ? null : side.formatLabel();
        if (format != null && (side.path != null || !side.text.isEmpty())) {
            gc.setFont(uiSmall);
            Point fe = gc.textExtent(format);
            gc.setForeground(pal.textFaint);
            gc.drawText(format, right - fe.x, cy - fe.y / 2, true);
            right -= fe.x + 14;
            tip.append(tip.length() > 0 ? "\n" : "").append(format);
        }

        if (!embedded && !canEdit(left)) {
            drawIcon(gc, IC_LOCK, x, cy - 7, 14, pal.textFaint);
            x += 20;
            tip.append(tip.length() > 0 ? "\n" : "").append("Read-only");
        }

        String name = side.name();
        boolean placeholder = name.isEmpty() || name.startsWith("(");
        if (name.isEmpty()) name = side.path == null && side.badge == null ? "(empty)" : "";
        if (!name.isEmpty()) {
            gc.setFont(placeholder ? uiFont : uiBold);
            gc.setForeground(placeholder ? pal.textFaint : pal.text);
            Point ne = gc.textExtent(name);
            gc.drawText(name, x, cy - ne.y / 2, true);
            x += ne.x + 8;
        }
        if (dirty) {
            gc.setBackground(pal.dirty);
            gc.fillOval(x - 2, cy - 4, 8, 8);
            x += 12;
            tip.append("\nUnsaved changes");
        }
        if (side.badge != null) {
            x += drawBadge(gc, side.badge, x, cy, pal.badgeBg, pal.badgeFg) + 8;
        }
        if (side.loadError != null) {
            x += drawBadge(gc, side.binary ? "Binary" : "Unreadable", x, cy, pal.delNum, pal.error) + 8;
        } else if (side.absent) {
            x += drawBadge(gc, "Not on disk", x, cy, pal.badgeBg, pal.textDim) + 8;
        }
        String dir = side.directory();
        if (!dir.isEmpty() && right - x > 40) {
            gc.setFont(uiFont);
            String shown = elideLeft(gc, dir, right - x);
            gc.setForeground(pal.textDim);
            Point de = gc.textExtent(shown);
            gc.drawText(shown, x, cy - de.y / 2, true);
        }
        String tipText = tip.toString();
        if (!tipText.equals(c.getToolTipText() == null ? "" : c.getToolTipText())) {
            c.setToolTipText(tipText.isEmpty() ? null : tipText);
        }
    }

    private void paintUnifiedHeader(GC gc) {
        Rectangle r = unifiedHeader.getClientArea();
        gc.setBackground(pal.chrome);
        gc.fillRectangle(r);
        gc.setForeground(pal.chromeBorder);
        gc.drawLine(0, r.height - 1, r.width, r.height - 1);
        gc.setAntialias(SWT.ON);
        int cy = r.height / 2;
        int x = 10;
        String name = rightSide.name();
        if (name.isEmpty() || name.startsWith("(")) name = leftSide.name();
        if (!name.isEmpty()) {
            gc.setFont(uiBold);
            gc.setForeground(pal.text);
            Point ne = gc.textExtent(name);
            gc.drawText(name, x, cy - ne.y / 2, true);
            x += ne.x + 10;
        }
        String lb = leftSide.badge != null ? leftSide.badge : "Left";
        String rb = rightSide.badge != null ? rightSide.badge : "Right";
        x += drawBadge(gc, lb, x, cy, pal.delNum, pal.badgeFg) + 6;
        drawIcon(gc, IC_ARROW_RIGHT, x, cy - 7, 14, pal.textDim);
        x += 20;
        drawBadge(gc, rb, x, cy, pal.addNum, pal.badgeFg);
    }

    private int drawBadge(GC gc, String text, int x, int cy, Color bg, Color fg) {
        gc.setFont(uiSmall);
        Point te = gc.textExtent(text);
        int w = te.x + 14, h = te.y + 4, y = cy - h / 2;
        gc.setBackground(bg);
        gc.fillRoundRectangle(x, y, w, h, h, h);
        gc.setForeground(fg);
        gc.drawText(text, x + 7, y + 2, true);
        return w;
    }

    /** Shorten a path from the left ("…/visualgit") until it fits in {@code maxWidth}. */
    private static String elideLeft(GC gc, String s, int maxWidth) {
        if (gc.textExtent(s).x <= maxWidth) return s;
        int lo = 0, hi = s.length();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (gc.textExtent("…" + s.substring(mid)).x <= maxWidth) hi = mid; else lo = mid + 1;
        }
        return lo >= s.length() ? "" : "…" + s.substring(lo);
    }

    private void redrawHeaders() {
        if (leftHeader != null && !leftHeader.isDisposed()) leftHeader.redraw();
        if (rightHeader != null && !rightHeader.isDisposed()) rightHeader.redraw();
        if (unifiedHeader != null && !unifiedHeader.isDisposed()) unifiedHeader.redraw();
    }

    // ── Status bar (window only) ───────────────────────────────────────────────

    private void paintStatus(GC gc) {
        Rectangle r = statusBar.getClientArea();
        gc.setBackground(pal.chrome);
        gc.fillRectangle(r);
        gc.setAntialias(SWT.ON);
        gc.setFont(uiSmall);
        int cy = r.height / 2;

        String leftInfo = statusMessage;
        if (leftInfo == null) {
            StyledText st = lastFocused == rightText ? rightText : leftText;
            boolean left = st == leftText;
            int off = st.getCaretOffset();
            int v = st.getLineAtOffset(off);
            int m = modelOf(left, v);
            int col = off - st.getOffsetAtLine(v) + 1;
            leftInfo = (left ? "Left" : "Right") + "   Ln " + (m >= 0 ? m + 1 : v + 1) + ", Col " + col;
            if (unifiedMode) leftInfo = "Unified view";
        }
        gc.setForeground(statusIsError && statusMessage != null ? pal.error : pal.textDim);
        Point le = gc.textExtent(leftInfo);
        gc.drawText(leftInfo, 10, cy - le.y / 2, true);

        int modified = 0, added = 0, removed = 0;
        for (Block b : blocks) {
            if (b.type == DiffType.CHANGED) modified++;
            else if (b.type == DiffType.ADDED) added++;
            else removed++;
        }
        int x = r.width - 10;
        if (blocks.isEmpty()) {
            String s = "No differences";
            Point se = gc.textExtent(s);
            gc.setForeground(pal.textDim);
            gc.drawText(s, x - se.x, cy - se.y / 2, true);
            return;
        }
        x = legend(gc, x, cy, removed + " removed", pal.delNum, pal.delBar);
        x = legend(gc, x - 14, cy, added + " added", pal.addNum, pal.addBar);
        x = legend(gc, x - 14, cy, modified + " modified", pal.modNum, pal.modBar);
        String total = blocks.size() == 1 ? "1 change" : blocks.size() + " changes";
        gc.setForeground(pal.text);
        Point te = gc.textExtent(total);
        gc.drawText(total, x - 16 - te.x, cy - te.y / 2, true);
    }

    /** Draw "■ label" right-aligned to {@code right}; returns the new right edge. */
    private int legend(GC gc, int right, int cy, String label, Color fill, Color edge) {
        Point te = gc.textExtent(label);
        int tx = right - te.x;
        gc.setForeground(pal.textDim);
        gc.drawText(label, tx, cy - te.y / 2, true);
        int sx = tx - 14;
        gc.setBackground(fill);
        gc.fillRoundRectangle(sx, cy - 5, 10, 10, 3, 3);
        gc.setBackground(edge);
        gc.fillRectangle(sx, cy - 5, 3, 10);
        return sx;
    }

    private void showStatus(String message, boolean error) {
        statusMessage = message;
        statusIsError = error;
        if (statusBar != null && !statusBar.isDisposed()) statusBar.redraw();
    }

    // ── Loading content ────────────────────────────────────────────────────────

    /** Put both sides into the panes from scratch: folds, selection and find state are reset. */
    private void loadPanes() {
        cancelPendingRecompute();
        foldedLeft = foldedRight = null;
        leftV2M = rightV2M = leftM2V = rightM2V = null;
        expandedRegions.clear();
        current = hovered = -1;
        leftLang = languageFor(leftSide);
        rightLang = languageFor(rightSide);
        leftMatches.clear();
        rightMatches.clear();
        findIndex = -1;
        setWidgetText(leftText, leftSide.text);
        setWidgetText(rightText, rightSide.text);
        recomputeDiff();
        leftText.setTopPixel(0);
        rightText.setTopPixel(0);
        leftText.setHorizontalPixel(0);
        rightText.setHorizontalPixel(0);
        if (!blocks.isEmpty()) {
            current = 0;
            // A new window is not laid out yet: scroll once it has a size
            if (leftText.getClientArea().height > 0) scrollToCurrent();
            else leftText.getDisplay().asyncExec(() -> { if (!leftText.isDisposed()) scrollToCurrent(); });
        }
        statusMessage = null;
        updateControls();
        redrawHeaders();
        updateTitle();
    }

    /** Reload one side after Open… (the other side keeps any unsaved edits). */
    private void loadSide(boolean left, FileSide side) {
        flushRecompute();
        String[] keep = currentModel(!left);
        unfoldIntoWidgets();
        if (left) leftSide = side; else rightSide = side;
        leftLang = languageFor(leftSide);
        rightLang = languageFor(rightSide);
        setWidgetText(left ? leftText : rightText, side.text);
        setWidgetText(left ? rightText : leftText, String.join("\n", keep));
        current = -1;
        recomputeDiff();
        if (!blocks.isEmpty()) {
            current = 0;
            scrollToCurrent();
        }
        updateControls();
        redrawHeaders();
        updateTitle();
    }

    private void setWidgetText(StyledText st, String text) {
        suppressModify = true;
        try {
            st.setText(text == null ? "" : text);
        } finally {
            suppressModify = false;
        }
    }

    /** Make the panes show the model again (end a folded view) without recomputing. */
    private void unfoldIntoWidgets() {
        if (foldedLeft == null) return;
        String[] l = foldedLeft, r = foldedRight;
        foldedLeft = foldedRight = null;
        leftV2M = rightV2M = leftM2V = rightM2V = null;
        setWidgetText(leftText, String.join("\n", l));
        setWidgetText(rightText, String.join("\n", r));
    }

    private static Language languageFor(FileSide side) {
        String n = side.name().toLowerCase(Locale.ROOT);
        Language lang = SyntaxHighlighter.detectLanguage(n);
        if (lang != Language.PLAIN) return lang;
        if (n.endsWith(".json") || n.endsWith(".jsonc") || n.endsWith(".css") || n.endsWith(".scss")
                || n.endsWith(".less") || n.endsWith(".cs") || n.endsWith(".php") || n.endsWith(".dart")
                || n.endsWith(".scala") || n.endsWith(".groovy") || n.endsWith(".gradle")) {
            return Language.JAVASCRIPT;   // C-style comments, strings, numbers, true/false/null
        }
        return Language.PLAIN;
    }

    /** Turn a GitLog label into {display path, badge}. */
    static String[] parseLabel(String label) {
        if (label == null) return new String[] { "", null };
        String s = label.trim();
        if (s.isEmpty() || s.equals("Left file") || s.equals("Right file")) return new String[] { "", null };
        if (s.startsWith("(") && s.endsWith(")")) return new String[] { s, null };
        Matcher m = Pattern.compile("^(.+) \\((staged|index|working tree|ours|theirs)\\)$").matcher(s);
        if (m.matches()) {
            String b = m.group(2);
            return new String[] { m.group(1), Character.toUpperCase(b.charAt(0)) + b.substring(1) };
        }
        m = Pattern.compile("^(.+) @ (\\S+)$").matcher(s);
        if (m.matches()) return new String[] { m.group(1), m.group(2) };
        m = Pattern.compile("^((?:HEAD|[0-9a-fA-F]{4,40})(?:~\\d+|\\^\\d*)?):(.+)$").matcher(s);
        if (m.matches()) return new String[] { m.group(2), m.group(1) };
        return new String[] { s, null };
    }

    // ── Model access ───────────────────────────────────────────────────────────

    /** The full text of one side as lines: the folded model, or what the pane holds. */
    private String[] currentModel(boolean left) {
        if (foldedLeft != null) return left ? foldedLeft : foldedRight;
        return widgetLines(left ? leftText : rightText);
    }

    private static String[] widgetLines(StyledText st) {
        int n = st.getLineCount();
        String[] lines = new String[n];
        for (int i = 0; i < n; i++) lines[i] = st.getLine(i);
        return lines;
    }

    private boolean canEdit(boolean left) {
        FileSide s = left ? leftSide : rightSide;
        return !embedded && s != null && !s.readOnly && s.loadError == null && !s.binary;
    }

    private int viewOf(boolean left, int modelLine) {
        int[] map = left ? leftM2V : rightM2V;
        StyledText st = left ? leftText : rightText;
        if (map == null) return Math.min(modelLine, st.getLineCount());
        if (modelLine >= map.length) return st.getLineCount();
        return map[modelLine];
    }

    private int modelOf(boolean left, int viewLine) {
        int[] map = left ? leftV2M : rightV2M;
        if (map == null) return viewLine;
        return viewLine >= 0 && viewLine < map.length ? map[viewLine] : -1;
    }

    // ── Recompute (debounced) ──────────────────────────────────────────────────

    private void scheduleRecompute() {
        Display d = leftText.getDisplay();
        recomputePending = true;
        d.timerExec(-1, recomputeTask);
        d.timerExec(RECOMPUTE_DELAY_MS, recomputeTask);
    }

    private void cancelPendingRecompute() {
        if (recomputePending && leftText != null && !leftText.isDisposed()) {
            leftText.getDisplay().timerExec(-1, recomputeTask);
        }
        recomputePending = false;
    }

    /** Run a pending recompute now, so actions see a diff that matches the text. */
    private void flushRecompute() {
        if (recomputePending) recomputeDiff();
    }

    private void recomputeDiff() {
        if (leftText == null || leftText.isDisposed()) return;
        cancelPendingRecompute();
        int prevLeftStart = current >= 0 && current < blocks.size() ? blocks.get(current).ls : -1;

        computeDiff(currentModel(true), currentModel(false));
        updateLineNumberWidths();
        renderSideBySide();

        if (prevLeftStart >= 0 && !blocks.isEmpty()) {
            int best = 0, bestDist = Integer.MAX_VALUE;
            for (int i = 0; i < blocks.size(); i++) {
                int d = Math.abs(blocks.get(i).ls - prevLeftStart);
                if (d < bestDist) { bestDist = d; best = i; }
            }
            current = best;
        } else if (current >= blocks.size()) {
            current = -1;
        }
        if (unifiedMode) refreshUnifiedView();
        updateDirtyState();
        if (findBar != null && !findBar.isDisposed() && findBar.isVisible()) {
            searchForMatches(false);
            applyFindHighlights();
            updateFindCount();
        }
        updateControls();
        redrawAll();
    }

    // ── Diff computation ───────────────────────────────────────────────────────

    private void computeDiff(String[] l, String[] r) {
        leftModel = l;
        rightModel = r;
        String[] a = l, b = r;
        if (ignoreWhitespace) {
            a = new String[l.length];
            b = new String[r.length];
            for (int i = 0; i < l.length; i++) a[i] = normalizeWhitespace(l[i]);
            for (int i = 0; i < r.length; i++) b[i] = normalizeWhitespace(r[i]);
        }
        List<DiffEngine.Edit> edits = DiffEngine.diff(a, b);

        blocks.clear();
        leftTypes = new DiffType[l.length];
        rightTypes = new DiffType[r.length];
        Arrays.fill(leftTypes, DiffType.EQUAL);
        Arrays.fill(rightTypes, DiffType.EQUAL);
        leftInner = new int[l.length][];
        rightInner = new int[r.length][];
        for (DiffEngine.Edit e : edits) {
            Block blk = new Block(e.leftStart, e.leftEnd, e.rightStart, e.rightEnd);
            blocks.add(blk);
            DiffType lt = blk.type == DiffType.CHANGED ? DiffType.CHANGED : DiffType.REMOVED;
            DiffType rt = blk.type == DiffType.CHANGED ? DiffType.CHANGED : DiffType.ADDED;
            for (int i = blk.ls; i < blk.le; i++) leftTypes[i] = lt;
            for (int j = blk.rs; j < blk.re; j++) rightTypes[j] = rt;
            if (blk.type == DiffType.CHANGED) pairAndHighlight(blk, l, r);
        }
        leftBlockState = blockStates(l, leftLang);
        rightBlockState = blockStates(r, rightLang);
    }

    private static String normalizeWhitespace(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        boolean space = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                space = true;
            } else {
                if (space && sb.length() > 0) sb.append(' ');
                space = false;
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * For every line, whether it starts inside a block comment (C-style languages) or a fenced code
     * block (Markdown). Computed on the model so a folded view still colours correctly.
     */
    private boolean[] blockStates(String[] lines, Language lang) {
        boolean[] state = new boolean[lines.length];
        if (lang == Language.MARKDOWN) {
            boolean in = false;
            for (int i = 0; i < lines.length; i++) {
                state[i] = in;
                if (lines[i].stripLeading().startsWith("```")) in = !in;
            }
        } else if (SyntaxHighlighter.hasBlockComments(lang)) {
            boolean in = false;
            for (int i = 0; i < lines.length; i++) {
                state[i] = in;
                in = endsInBlockComment(lines[i], in);
            }
        }
        return state;
    }

    // ── Rendering the side-by-side panes ───────────────────────────────────────

    /** Show the current diff: fold or unfold, colour lines, align both panes, apply styles. */
    private void renderSideBySide() {
        List<String> lv = new ArrayList<>(), rv = new ArrayList<>();
        List<Integer> lm = new ArrayList<>(), rm = new ArrayList<>();
        boolean fold = collapseEqual && buildFoldView(lv, rv, lm, rm);
        int savedTop = leftText.getTopPixel();
        boolean textReplaced = false;

        leftText.setRedraw(false);
        rightText.setRedraw(false);
        try {
            if (fold) {
                foldedLeft = leftModel;
                foldedRight = rightModel;
                leftV2M = toArray(lm);
                rightV2M = toArray(rm);
                leftM2V = invert(leftV2M, leftModel.length);
                rightM2V = invert(rightV2M, rightModel.length);
                setWidgetText(leftText, String.join("\n", lv));
                setWidgetText(rightText, String.join("\n", rv));
                textReplaced = true;
            } else if (foldedLeft != null) {
                unfoldIntoWidgets();
                textReplaced = true;
            }
            leftText.setEditable(foldedLeft == null && canEdit(true));
            rightText.setEditable(foldedLeft == null && canEdit(false));
            applyLineBackgrounds(true);
            applyLineBackgrounds(false);
            alignPanes();
            applyStyles(true);
            applyStyles(false);
        } finally {
            leftText.setRedraw(true);
            rightText.setRedraw(true);
        }
        if (textReplaced) {
            syncingScroll = true;
            leftText.setTopPixel(savedTop);
            rightText.setTopPixel(leftText.getTopPixel());
            syncingScroll = false;
        }
        leftText.redraw();
        rightText.redraw();
    }

    private static int[] toArray(List<Integer> list) {
        int[] a = new int[list.size()];
        for (int i = 0; i < a.length; i++) a[i] = list.get(i);
        return a;
    }

    /** Model → view map; a hidden line maps to the marker line that stands for it. */
    private static int[] invert(int[] v2m, int modelLength) {
        int[] m2v = new int[modelLength];
        Arrays.fill(m2v, -1);
        for (int v = 0; v < v2m.length; v++) {
            if (v2m[v] >= 0 && v2m[v] < modelLength) m2v[v2m[v]] = v;
        }
        int next = v2m.length;
        for (int m = modelLength - 1; m >= 0; m--) {
            if (m2v[m] >= 0) next = m2v[m];
            else m2v[m] = Math.max(0, next - 1);
        }
        return m2v;
    }

    private Color lineColor(DiffType t) {
        switch (t) {
            case CHANGED: return pal.modLine;
            case ADDED:   return pal.addLine;
            case REMOVED: return pal.delLine;
            case HIDDEN:  return pal.foldBg;
            default:      return null;
        }
    }

    private Color numberColor(DiffType t) {
        switch (t) {
            case CHANGED: return pal.modNum;
            case ADDED:   return pal.addNum;
            case REMOVED: return pal.delNum;
            default:      return null;
        }
    }

    private Color barColor(DiffType t) {
        switch (t) {
            case CHANGED: return pal.modBar;
            case ADDED:   return pal.addBar;
            case REMOVED: return pal.delBar;
            default:      return null;
        }
    }

    private DiffType typeAt(boolean left, int modelLine) {
        if (modelLine < -1) return DiffType.HIDDEN;
        DiffType[] types = left ? leftTypes : rightTypes;
        return modelLine >= 0 && modelLine < types.length ? types[modelLine] : DiffType.EQUAL;
    }

    private void applyLineBackgrounds(boolean left) {
        StyledText st = left ? leftText : rightText;
        int n = st.getLineCount();
        st.setLineBackground(0, n, null);
        int runStart = 0;
        Color runColor = null;
        for (int v = 0; v <= n; v++) {
            Color c = v < n ? lineColor(typeAt(left, modelOf(left, v))) : null;
            if (v == n || c != runColor) {
                if (runColor != null) st.setLineBackground(runStart, v - runStart, runColor);
                runStart = v;
                runColor = c;
            }
        }
    }

    /**
     * Give both panes the same line pitch and open a gap on the shorter side of every change.
     *
     * <p>A line holding glyphs taller than the font (Vietnamese stacked accents, CJK, emoji) makes
     * StyledText grow its line height, but only while no line has a vertical indent. So the indents
     * are cleared first, the tall lines are measured, the shorter pane gets extra line spacing, and
     * the gaps are put back using that shared pitch.
     */
    private void alignPanes() {
        clearIndents(leftText, leftIndented);
        clearIndents(rightText, rightIndented);
        if (leftText.getLineSpacing() != 0) leftText.setLineSpacing(0);
        if (rightText.getLineSpacing() != 0) rightText.setLineSpacing(0);
        primeTallLines(leftText);
        primeTallLines(rightText);
        int lh = leftText.getLineHeight(), rh = rightText.getLineHeight();
        pitch = Math.max(lh, rh);
        if (pitch > lh) leftText.setLineSpacing(pitch - lh);
        if (pitch > rh) rightText.setLineSpacing(pitch - rh);

        int leftBottom = 0, rightBottom = 0;
        for (Block b : blocks) {
            int nl = b.leftCount(), nr = b.rightCount();
            if (nl < nr) leftBottom += addGap(true, b.le, (nr - nl) * pitch);
            else if (nr < nl) rightBottom += addGap(false, b.re, (nl - nr) * pitch);
        }
        if (leftText.getBottomMargin() != leftBottom) leftText.setBottomMargin(leftBottom);
        if (rightText.getBottomMargin() != rightBottom) rightText.setBottomMargin(rightBottom);
    }

    /** Open a gap of {@code px} above model line {@code modelLine}; past the end it becomes bottom margin. */
    private int addGap(boolean left, int modelLine, int px) {
        StyledText st = left ? leftText : rightText;
        int v = viewOf(left, modelLine);
        if (v >= st.getLineCount()) return px;
        st.setLineVerticalIndent(v, st.getLineVerticalIndent(v) + px);
        (left ? leftIndented : rightIndented).add(v);
        return 0;
    }

    private static void clearIndents(StyledText st, List<Integer> indented) {
        int n = st.getLineCount();
        for (int v : indented) {
            if (v < n && st.getLineVerticalIndent(v) != 0) st.setLineVerticalIndent(v, 0);
        }
        indented.clear();
    }

    /** Lay out one line per new non-ASCII character so StyledText learns the tallest glyph height. */
    private static void primeTallLines(StyledText st) {
        BitSet seen = new BitSet();
        int primed = 0;
        int n = st.getLineCount();
        for (int i = 0; i < n && primed < MAX_PRIMED_LINES; i++) {
            String line = st.getLine(i);
            boolean fresh = false;
            for (int k = 0; k < line.length(); k++) {
                char c = line.charAt(k);
                if (c > 0x7F && !seen.get(c)) {
                    seen.set(c);
                    fresh = true;
                }
            }
            if (fresh) {
                int off = st.getOffsetAtLine(i);
                st.getTextBounds(off, off);
                primed++;
            }
        }
    }

    /** Top of the text of view line {@code v} (below any gap above it), in widget coordinates. */
    private static int textTop(StyledText st, int v) {
        if (v >= st.getLineCount()) return st.getLinePixel(st.getLineCount());
        return st.getLinePixel(v) + st.getLineVerticalIndent(v);
    }

    /** Vertical extent [top, bottom) of a change in one pane, gap included, in widget coordinates. */
    private int[] blockSpan(Block b, boolean left) {
        StyledText st = left ? leftText : rightText;
        int start = left ? b.ls : b.rs;
        int count = left ? b.leftCount() : b.rightCount();
        int v = viewOf(left, start);
        int top = count > 0 ? textTop(st, v)
            : (v < st.getLineCount() ? st.getLinePixel(v) : st.getLinePixel(st.getLineCount()));
        return new int[] { top, top + Math.max(b.leftCount(), b.rightCount()) * pitch };
    }

    // ── Folding ────────────────────────────────────────────────────────────────

    /** Build the folded view of the model; returns false when nothing is worth folding. */
    private boolean buildFoldView(List<String> lv, List<String> rv, List<Integer> lm, List<Integer> rm) {
        String[] l = leftModel, r = rightModel;
        boolean any = false;
        int pl = 0, pr = 0;
        for (Block b : blocks) {
            any |= emitEqual(l, r, pl, b.ls, pr, lv, rv, lm, rm);
            for (int i = b.ls; i < b.le; i++) { lv.add(l[i]); lm.add(i); }
            for (int j = b.rs; j < b.re; j++) { rv.add(r[j]); rm.add(j); }
            pl = b.le;
            pr = b.re;
        }
        any |= emitEqual(l, r, pl, l.length, pr, lv, rv, lm, rm);
        return any;
    }

    private boolean emitEqual(String[] l, String[] r, int ls, int le, int rs,
                              List<String> lv, List<String> rv, List<Integer> lm, List<Integer> rm) {
        int count = le - ls;
        if (count <= 0) return false;
        int ctx = Math.min(foldContext, count / 2);
        int hidden = count - 2 * ctx;
        int hidStart = ls + ctx;
        if (count <= COLLAPSE_THRESHOLD || hidden < 2 || expandedRegions.contains(hidStart)) {
            for (int i = 0; i < count; i++) {
                lv.add(l[ls + i]); lm.add(ls + i);
                rv.add(r[rs + i]); rm.add(rs + i);
            }
            return false;
        }
        for (int i = 0; i < ctx; i++) {
            lv.add(l[ls + i]); lm.add(ls + i);
            rv.add(r[rs + i]); rm.add(rs + i);
        }
        String marker = foldMarkerText(hidden);
        lv.add(marker); lm.add(-(hidStart + 2));
        rv.add(marker); rm.add(-(hidStart + 2));
        for (int i = count - ctx; i < count; i++) {
            lv.add(l[ls + i]); lm.add(ls + i);
            rv.add(r[rs + i]); rm.add(rs + i);
        }
        return true;
    }

    private static String foldMarkerText(int hidden) {
        return "    ⋯  " + hidden + " unchanged lines — click to show";
    }

    private void toggleCollapse() {
        flushRecompute();
        collapseEqual = !collapseEqual;
        foldContext = 3;
        expandedRegions.clear();
        renderSideBySide();
        if (unifiedMode) refreshUnifiedView();
        updateControls();
        redrawAll();
    }

    private void changeContext(int delta) {
        if (!collapseEqual) return;
        int next = Math.max(1, Math.min(50, foldContext + delta));
        if (next == foldContext) return;
        foldContext = next;
        expandedRegions.clear();
        renderSideBySide();
        if (unifiedMode) refreshUnifiedView();
        updateControls();
        redrawAll();
    }

    private void expandRegion(int hiddenStart) {
        expandedRegions.add(hiddenStart);
        if (unifiedMode) {
            refreshUnifiedView();
        } else {
            renderSideBySide();
            redrawAll();
        }
    }

    private void setupFoldClicks() {
        for (boolean left : new boolean[] { true, false }) {
            StyledText st = left ? leftText : rightText;
            Canvas nums = left ? leftNums : rightNums;
            st.addListener(SWT.MouseUp, e -> {
                if (e.button == 1) clickFold(left, e.y);
            });
            st.addListener(SWT.MouseMove, e -> {
                Control c = (Control) e.widget;
                boolean on = markerAt(left, e.y) != null;
                c.setCursor(on ? c.getDisplay().getSystemCursor(SWT.CURSOR_HAND) : null);
            });
            nums.addListener(SWT.MouseUp, e -> {
                if (e.button == 1) clickFold(left, e.y + textOffsetY(st, nums));
            });
            nums.addListener(SWT.MouseMove, e -> {
                boolean on = markerAt(left, e.y + textOffsetY(st, nums)) != null;
                nums.setCursor(on ? nums.getDisplay().getSystemCursor(SWT.CURSOR_HAND) : null);
            });
        }
        unifiedText.addListener(SWT.MouseUp, e -> {
            if (e.button == 1) clickUnifiedFold(e.y);
        });
        unifiedText.addListener(SWT.MouseMove, e -> {
            boolean on = unifiedMarkerAt(e.y) >= 0;
            unifiedText.setCursor(on ? unifiedText.getDisplay().getSystemCursor(SWT.CURSOR_HAND) : null);
        });
        unifiedNums.addListener(SWT.MouseUp, e -> {
            if (e.button == 1) clickUnifiedFold(e.y + textOffsetY(unifiedText, unifiedNums));
        });
    }

    /** The hidden-start of the fold marker at widget y, or null. */
    private Integer markerAt(boolean left, int y) {
        if (foldedLeft == null) return null;
        StyledText st = left ? leftText : rightText;
        if (y < 0 || y >= textTop(st, st.getLineCount())) return null;
        int v = st.getLineIndex(y);
        int m = modelOf(left, v);
        if (m >= -1) return null;
        int top = textTop(st, v);
        if (y < top || y >= top + pitch) return null;   // in the gap above, not on the marker
        return -(m + 2);
    }

    private void clickFold(boolean left, int y) {
        Integer hs = markerAt(left, y);
        if (hs != null) expandRegion(hs);
    }

    private int unifiedMarkerAt(int y) {
        if (!collapseEqual || y < 0) return -1;
        int v = unifiedText.getLineIndex(y);
        if (v < 0 || v >= uniTypes.length || uniTypes[v] != DiffType.HIDDEN) return -1;
        return -(uniLeft[v] + 2);
    }

    private void clickUnifiedFold(int y) {
        int hs = unifiedMarkerAt(y);
        if (hs >= 0) expandRegion(hs);
    }

    /** Offset from a canvas's y to the y of a text widget in the same row. */
    private static int textOffsetY(StyledText st, Control other) {
        return other.toDisplay(0, 0).y - st.toDisplay(0, 0).y;
    }

    // ── Styles: syntax + inner-line highlights ─────────────────────────────────

    private void applyStyles(boolean left) {
        StyledText st = left ? leftText : rightText;
        Language lang = left ? leftLang : rightLang;
        boolean[] blockState = left ? leftBlockState : rightBlockState;
        int[][] inner = left ? leftInner : rightInner;
        int n = st.getLineCount();
        boolean syntax = n <= 100_000;
        List<StyleRange> all = new ArrayList<>();
        for (int v = 0; v < n; v++) {
            int m = modelOf(left, v);
            int off = st.getOffsetAtLine(v);
            String line = st.getLine(v);
            if (line.isEmpty()) continue;
            if (m < -1) {
                all.add(new StyleRange(off, line.length(), pal.foldFg, null));
                continue;
            }
            List<StyleRange> ls = new ArrayList<>();
            if (syntax && m >= 0) {
                boolean in = m < blockState.length && blockState[m];
                highlightSyntax(line, off, lang, in, ls);
            }
            if (m >= 0 && m < inner.length && inner[m] != null) {
                addInner(ls, inner[m], off, line.length(), pal.modInner);
            }
            all.addAll(mergeStyles(ls));
        }
        st.setStyleRanges(cleanStyles(all, st.getCharCount()));
    }

    private static void addInner(List<StyleRange> out, int[] ranges, int lineOffset, int lineLength, Color bg) {
        for (int r = 0; r + 1 < ranges.length; r += 2) {
            int s = Math.min(ranges[r], lineLength), e = Math.min(ranges[r + 1], lineLength);
            if (e > s) {
                StyleRange sr = new StyleRange();
                sr.start = lineOffset + s;
                sr.length = e - s;
                sr.background = bg;
                out.add(sr);
            }
        }
    }

    private void highlightSyntax(String line, int off, Language lang, boolean inBlock, List<StyleRange> out) {
        if (lang == Language.PLAIN) return;
        if (lang == Language.MARKDOWN) {
            SyntaxHighlighter.highlightMarkdownLine(line, off, inBlock, out);
            return;
        }
        int from = 0;
        if (inBlock) {
            int close = line.indexOf("*/");
            if (close < 0) {
                out.add(makeStyle(off, line.length(), AppTheme.commentColor, false, true));
                return;
            }
            out.add(makeStyle(off, close + 2, AppTheme.commentColor, false, true));
            from = close + 2;
        } else if (lang == Language.C_CPP && line.stripLeading().startsWith("#")) {
            out.add(makeStyle(off, line.length(), AppTheme.preprocColor, false, false));
            return;
        }
        SyntaxHighlighter.highlightLine(line, off, from, line.length(), lang, out);
    }

    /** Sort, drop invalid and trim overlapping ranges (setStyleRanges requires that). */
    private static StyleRange[] cleanStyles(List<StyleRange> styles, int charCount) {
        styles.removeIf(sr -> sr.start < 0 || sr.length <= 0 || sr.start + sr.length > charCount);
        styles.sort((a, b) -> a.start != b.start ? Integer.compare(a.start, b.start) : Integer.compare(a.length, b.length));
        List<StyleRange> out = new ArrayList<>(styles.size());
        int lastEnd = 0;
        for (StyleRange sr : styles) {
            if (sr.start < lastEnd) {
                int newLen = sr.length - (lastEnd - sr.start);
                if (newLen <= 0) continue;
                sr.start = lastEnd;
                sr.length = newLen;
            }
            out.add(sr);
            lastEnd = sr.start + sr.length;
        }
        return out.toArray(new StyleRange[0]);
    }

    /**
     * Combine syntax styles (foreground) with inner-line highlights (background only): split the
     * syntax ranges at highlight edges so each piece keeps its colour and gets the right background.
     */
    private static List<StyleRange> mergeStyles(List<StyleRange> styles) {
        List<StyleRange> bgs = new ArrayList<>(), fgs = new ArrayList<>();
        for (StyleRange sr : styles) {
            if (sr.foreground == null && sr.background != null && sr.fontStyle == 0) bgs.add(sr); else fgs.add(sr);
        }
        if (bgs.isEmpty()) return fgs;
        if (fgs.isEmpty()) return bgs;
        // Cut points: every edge of every range
        Set<Integer> cuts = new java.util.TreeSet<>();
        for (StyleRange sr : styles) { cuts.add(sr.start); cuts.add(sr.start + sr.length); }
        Integer[] pts = cuts.toArray(new Integer[0]);
        List<StyleRange> out = new ArrayList<>();
        for (int i = 0; i + 1 < pts.length; i++) {
            int s = pts[i], e = pts[i + 1];
            StyleRange fg = null, bg = null;
            for (StyleRange sr : fgs) if (sr.start <= s && sr.start + sr.length >= e) { fg = sr; break; }
            for (StyleRange sr : bgs) if (sr.start <= s && sr.start + sr.length >= e) { bg = sr; break; }
            if (fg == null && bg == null) continue;
            StyleRange piece = new StyleRange();
            piece.start = s;
            piece.length = e - s;
            if (fg != null) {
                piece.foreground = fg.foreground;
                piece.fontStyle = fg.fontStyle;
                piece.underline = fg.underline;
            }
            if (bg != null) piece.background = bg.background;
            out.add(piece);
        }
        return out;
    }

    private static StyleRange makeStyle(int start, int length, Color fg, boolean bold, boolean italic) {
        StyleRange sr = new StyleRange();
        sr.start = start;
        sr.length = length;
        sr.foreground = fg;
        if (bold) sr.fontStyle |= SWT.BOLD;
        if (italic) sr.fontStyle |= SWT.ITALIC;
        return sr;
    }

    /** Whether a line ends inside a C-style block comment. */
    private static boolean endsInBlockComment(String line, boolean startedInComment) {
        boolean in = startedInComment;
        int i = 0;
        while (i < line.length()) {
            char c = line.charAt(i);
            if (in) {
                if (c == '*' && i + 1 < line.length() && line.charAt(i + 1) == '/') { in = false; i += 2; }
                else i++;
            } else {
                if (c == '"' || c == '\'' || c == '`') { i = skipQuoted(line, i); continue; }
                if (c == '/' && i + 1 < line.length() && line.charAt(i + 1) == '/') break;
                if (c == '/' && i + 1 < line.length() && line.charAt(i + 1) == '*') { in = true; i += 2; continue; }
                i++;
            }
        }
        return in;
    }

    private static int skipQuoted(String line, int start) {
        char q = line.charAt(start);
        for (int i = start + 1; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\') { i++; continue; }
            if (c == q) return i + 1;
        }
        return q == '\'' ? start + 1 : line.length();   // a lone apostrophe is just a character
    }

    // ── Painting: text panes ───────────────────────────────────────────────────

    private void onTextPaint(PaintEvent e, boolean left) {
        StyledText st = left ? leftText : rightText;
        int top = st.getTopPixel();
        if (left ? top != lastTopLeft : top != lastTopRight) {
            if (left) lastTopLeft = top; else lastTopRight = top;
            (left ? leftNums : rightNums).redraw();
            gutter.redraw();
            overview.redraw();
            if (!syncingScroll) {
                syncingScroll = true;
                StyledText other = left ? rightText : leftText;
                other.setTopPixel(top);
                if (left) lastTopRight = other.getTopPixel(); else lastTopLeft = other.getTopPixel();
                (left ? rightNums : leftNums).redraw();
                syncingScroll = false;
            }
        }
        Rectangle area = st.getClientArea();
        paintGaps(e.gc, left, 0, area.width, 0, area.height);
        paintSelection(e.gc, left, 0, area.width, 0);
        paintLoadMessage(e.gc, st, left ? leftSide : rightSide, area);

        // A line with tall glyphs laid out for the first time can grow one pane's pitch: realign.
        if (!recomputePending && leftText.getLineHeight() + leftText.getLineSpacing()
                != rightText.getLineHeight() + rightText.getLineSpacing()) {
            scheduleRecompute();
        }
    }

    /** Hatch the gaps that stand in for lines that exist only on the other side. */
    private void paintGaps(GC gc, boolean left, int x, int width, int dy, int clipHeight) {
        StyledText st = left ? leftText : rightText;
        int n = st.getLineCount();
        for (Block b : blocks) {
            int mine = left ? b.leftCount() : b.rightCount();
            int other = left ? b.rightCount() : b.leftCount();
            if (mine >= other) continue;
            int v = viewOf(left, left ? b.le : b.re);
            int y = (v < n ? st.getLinePixel(v) : st.getLinePixel(n)) + dy;
            int h = (other - mine) * pitch;
            if (y + h < 0 || y > clipHeight) continue;
            hatch(gc, x, y, width, h, st.getTopPixel());
        }
    }

    private void hatch(GC gc, int x, int y, int w, int h, int scrollTop) {
        if (w <= 0 || h <= 0) return;
        gc.setBackground(pal.gapBase);
        gc.fillRectangle(x, y, w, h);
        Rectangle old = gc.getClipping();
        Rectangle clip = old.intersection(new Rectangle(x, y, w, h));
        if (clip.isEmpty()) return;
        gc.setClipping(clip);
        gc.setForeground(pal.gapHatch);
        gc.setLineWidth(1);
        gc.setAntialias(SWT.OFF);
        // Lines x + y = const, anchored to content coordinates so the pattern scrolls with the text
        int base = y + h + scrollTop;
        int start = x - h - Math.floorMod(x - h + base, HATCH_STEP);
        for (int k = start; k < x + w; k += HATCH_STEP) {
            gc.drawLine(k, y + h, k + h, y);
        }
        gc.setClipping(old);
    }

    /** Neutral lines above and below the selected change, across the whole width. */
    private void paintSelection(GC gc, boolean left, int x, int width, int dy) {
        if (current < 0 || current >= blocks.size()) return;
        int[] span = blockSpan(blocks.get(current), left);
        gc.setForeground(pal.outline);
        gc.setLineWidth(1);
        gc.setAntialias(SWT.OFF);
        gc.drawLine(x, span[0] + dy, x + width, span[0] + dy);
        gc.drawLine(x, span[1] - 1 + dy, x + width, span[1] - 1 + dy);
    }

    private void paintLoadMessage(GC gc, StyledText st, FileSide side, Rectangle area) {
        String msg = null;
        if (side.loadError != null) msg = side.loadError;
        else if (side.absent && st.getCharCount() == 0) msg = "This file does not exist yet — copying changes here creates it.";
        if (msg == null) return;
        gc.setFont(uiFont);
        gc.setForeground(side.loadError != null ? pal.textDim : pal.textFaint);
        Point te = gc.textExtent(msg);
        int y = side.loadError != null ? area.height / 3 : 40;
        gc.drawText(msg, Math.max(8, (area.width - te.x) / 2), y, true);
    }

    // ── Painting: line numbers ─────────────────────────────────────────────────

    private void updateLineNumberWidths() {
        int digits = String.valueOf(Math.max(1, Math.max(leftModel.length, rightModel.length))).length();
        int side = Math.max(LN_MIN_WIDTH, LN_PAD_LEFT + digits * digitWidth + LN_PAD_RIGHT);
        int uni = BAR_WIDTH + 2 * (digits * digitWidth + 2 * UNI_COL_PAD) + 4;
        if (side != lineNumberWidth) {
            lineNumberWidth = side;
            ((GridData) leftNums.getLayoutData()).widthHint = side;
            ((GridData) rightNums.getLayoutData()).widthHint = side;
            leftNums.getParent().layout(true);
            rightNums.getParent().layout(true);
        }
        if (uni != unifiedNumWidth) {
            unifiedNumWidth = uni;
            ((GridData) unifiedNums.getLayoutData()).widthHint = uni;
            unifiedNums.getParent().layout(true);
        }
    }

    private void paintNumbers(PaintEvent e, boolean left) {
        GC gc = e.gc;
        Canvas c = (Canvas) e.widget;
        Rectangle area = c.getClientArea();
        StyledText st = left ? leftText : rightText;
        gc.setBackground(pal.numBg);
        gc.fillRectangle(area);
        gc.setFont(monoFont);
        int dy = -textOffsetY(st, c);
        FontMetrics fm = gc.getFontMetrics();
        int baseline = Math.max(0, st.getBaseline() - fm.getAscent() - fm.getLeading());
        int n = st.getLineCount();

        paintGaps(gc, left, 0, area.width, dy, area.height);

        int first = Math.max(0, st.getLineIndex(0) - 1);
        for (int v = first; v < n; v++) {
            int y = textTop(st, v) + dy;
            if (y > area.height) break;
            if (y + pitch < 0) continue;
            int m = modelOf(left, v);
            DiffType t = typeAt(left, m);
            if (t == DiffType.HIDDEN) {
                gc.setBackground(pal.foldBg);
                gc.fillRectangle(0, y, area.width, pitch);
                gc.setForeground(pal.foldFg);
                String dots = "⋯";
                gc.drawText(dots, (area.width - gc.textExtent(dots).x) / 2, y + baseline, true);
                continue;
            }
            Color bg = numberColor(t);
            if (bg != null) {
                gc.setBackground(bg);
                gc.fillRectangle(0, y, area.width, pitch);
                gc.setBackground(barColor(t));
                gc.fillRectangle(0, y, BAR_WIDTH, pitch);
            }
            String num = String.valueOf((m >= 0 ? m : v) + 1);
            gc.setForeground(bg != null ? pal.numFgStrong : pal.numFg);
            gc.drawText(num, area.width - gc.textExtent(num).x - LN_PAD_RIGHT, y + baseline, true);
        }
        gc.setForeground(pal.divider);
        gc.drawLine(area.width - 1, 0, area.width - 1, area.height);
        paintSelection(gc, left, 0, area.width, dy);
    }

    // ── Painting: gutter between the panes ─────────────────────────────────────

    private void paintGutter(PaintEvent e) {
        GC gc = e.gc;
        Rectangle r = gutter.getClientArea();
        gc.setBackground(pal.chrome);
        gc.fillRectangle(r);
        int dy = -textOffsetY(leftText, gutter);
        for (int i = 0; i < blocks.size(); i++) {
            Block b = blocks.get(i);
            int[] span = blockSpan(b, true);
            int top = span[0] + dy, bottom = span[1] + dy;
            if (bottom < 0 || top > r.height) continue;
            gc.setBackground(numberColor(b.type));
            gc.fillRectangle(0, top, r.width, Math.max(2, bottom - top));
            if (i == current) {
                gc.setForeground(pal.outline);
                gc.drawLine(0, top, r.width, top);
                gc.drawLine(0, bottom - 1, r.width, bottom - 1);
            }
            if (i == hovered || i == current) paintMergeButtons(gc, r, top, bottom, i == hovered);
        }
        gc.setForeground(pal.chromeBorder);
        gc.drawLine(r.width - 1, 0, r.width - 1, r.height);
    }

    private int mergeButtonY(int top, int bottom) {
        int y = top + Math.min(4, Math.max(0, (bottom - top - MERGE_BTN) / 2));
        return Math.max(top, y);
    }

    private void paintMergeButtons(GC gc, Rectangle r, int top, int bottom, boolean strong) {
        int y = mergeButtonY(top, bottom);
        gc.setAntialias(SWT.ON);
        if (canEdit(false)) {
            gc.setBackground(strong ? pal.mergeBtnHover : pal.mergeBtn);
            gc.fillRoundRectangle(3, y, MERGE_BTN, MERGE_BTN, 6, 6);
            drawIcon(gc, IC_ARROW_RIGHT, 3, y, MERGE_BTN, pal.white);
        }
        if (canEdit(true)) {
            gc.setBackground(strong ? pal.mergeBtnHover : pal.mergeBtn);
            gc.fillRoundRectangle(r.width - MERGE_BTN - 4, y, MERGE_BTN, MERGE_BTN, 6, 6);
            drawIcon(gc, IC_ARROW_LEFT, r.width - MERGE_BTN - 4, y, MERGE_BTN, pal.white);
        }
    }

    /** -1 none, 0 "copy left → right" button, 1 "copy right → left" button, 2 the band itself. */
    private int gutterHit(int x, int y, int blockIndex) {
        Block b = blocks.get(blockIndex);
        int dy = -textOffsetY(leftText, gutter);
        int[] span = blockSpan(b, true);
        int top = span[0] + dy, bottom = Math.max(span[1] + dy, top + MERGE_BTN);
        if (y < top || y >= bottom) return -1;
        int by = mergeButtonY(top, bottom);
        int w = gutter.getClientArea().width;
        if (y >= by && y < by + MERGE_BTN) {
            if (x < 3 + MERGE_BTN + 2 && canEdit(false)) return 0;
            if (x >= w - MERGE_BTN - 6 && canEdit(true)) return 1;
        }
        return 2;
    }

    private void setupGutterMouse() {
        gutter.addListener(SWT.MouseMove, e -> {
            int old = hovered;
            hovered = -1;
            for (int i = 0; i < blocks.size(); i++) {
                if (gutterHit(e.x, e.y, i) >= 0) { hovered = i; break; }
            }
            int hit = hovered >= 0 ? gutterHit(e.x, e.y, hovered) : -1;
            gutter.setCursor(hit == 0 || hit == 1 ? gutter.getDisplay().getSystemCursor(SWT.CURSOR_HAND) : null);
            String tip = hit == 0 ? "Copy this change to the right" : hit == 1 ? "Copy this change to the left" : null;
            if (tip == null ? gutter.getToolTipText() != null : !tip.equals(gutter.getToolTipText())) gutter.setToolTipText(tip);
            if (old != hovered) gutter.redraw();
        });
        gutter.addListener(SWT.MouseExit, e -> {
            if (hovered >= 0) { hovered = -1; gutter.redraw(); }
            gutter.setCursor(null);
        });
        gutter.addListener(SWT.MouseUp, e -> {
            if (e.button != 1) return;
            flushRecompute();
            for (int i = 0; i < blocks.size(); i++) {
                int hit = gutterHit(e.x, e.y, i);
                if (hit < 0) continue;
                if (hit == 0) take(i, true);
                else if (hit == 1) take(i, false);
                else {
                    current = i;
                    scrollToCurrent();
                    updateControls();
                }
                return;
            }
        });
    }

    // ── Painting: overview ruler ───────────────────────────────────────────────

    private int contentHeight() {
        return rightText.getLinePixel(rightText.getLineCount()) + rightText.getTopPixel() + rightText.getBottomMargin();
    }

    private void paintOverview(PaintEvent e) {
        GC gc = e.gc;
        Rectangle r = overview.getClientArea();
        gc.setBackground(pal.chrome);
        gc.fillRectangle(r);
        gc.setForeground(pal.divider);
        gc.drawLine(0, 0, 0, r.height);
        int total = contentHeight();
        if (total <= 0 || r.height < 8) return;
        double k = (r.height - 4) / (double) Math.max(total, 1);
        int topPx = rightText.getTopPixel();
        for (int i = 0; i < blocks.size(); i++) {
            int[] span = blockSpan(blocks.get(i), false);
            int y = 2 + (int) ((span[0] + topPx) * k);
            int h = Math.max(3, (int) ((span[1] - span[0]) * k));
            gc.setBackground(barColor(blocks.get(i).type));
            gc.fillRectangle(3, y, r.width - 5, h);
        }
        int vy = 2 + (int) (topPx * k);
        int vh = Math.max(6, (int) (rightText.getClientArea().height * k));
        gc.setAlpha(40);
        gc.setBackground(pal.text);
        gc.fillRectangle(1, vy, r.width - 1, vh);
        gc.setAlpha(255);
    }

    private void setupOverviewMouse() {
        boolean[] dragging = { false };
        Listener jump = e -> {
            Rectangle r = overview.getClientArea();
            int total = contentHeight();
            if (total <= 0) return;
            double k = (r.height - 4) / (double) total;
            int target = (int) ((e.y - 2) / k) - rightText.getClientArea().height / 2;
            rightText.setTopPixel(Math.max(0, target));
        };
        overview.addListener(SWT.MouseDown, e -> {
            if (e.button == 1) { dragging[0] = true; jump.handleEvent(e); }
        });
        overview.addListener(SWT.MouseMove, e -> {
            if (dragging[0]) jump.handleEvent(e);
        });
        overview.addListener(SWT.MouseUp, e -> dragging[0] = false);
    }

    private void redrawAll() {
        lastTopLeft = -1;
        lastTopRight = -1;
        if (leftNums == null || leftNums.isDisposed()) return;
        leftNums.redraw();
        rightNums.redraw();
        gutter.redraw();
        overview.redraw();
        leftText.redraw();
        rightText.redraw();
        if (statusBar != null && !statusBar.isDisposed()) statusBar.redraw();
    }

    // ── Navigation ─────────────────────────────────────────────────────────────

    private void goToNextChange() {
        flushRecompute();
        if (blocks.isEmpty()) return;
        current = current < 0 ? firstBlockBelowTop() : (current + 1) % blocks.size();
        scrollToCurrent();
        updateControls();
    }

    private void goToPrevChange() {
        flushRecompute();
        if (blocks.isEmpty()) return;
        current = current <= 0 ? blocks.size() - 1 : current - 1;
        scrollToCurrent();
        updateControls();
    }

    private int firstBlockBelowTop() {
        if (unifiedMode) return 0;
        for (int i = 0; i < blocks.size(); i++) {
            if (blockSpan(blocks.get(i), true)[1] > 0) return i;
        }
        return 0;
    }

    private void scrollToCurrent() {
        if (current < 0 || current >= blocks.size()) return;
        if (unifiedMode) {
            if (current < uniHunkLine.length) {
                unifiedText.setTopIndex(Math.max(0, uniHunkLine[current] - 3));
                unifiedNums.redraw();
            }
            return;
        }
        Block b = blocks.get(current);
        navigating = true;
        try {
            StyledText st = lastFocused == rightText ? rightText : leftText;
            boolean left = st == leftText;
            int v = viewOf(left, left ? b.ls : b.rs);
            if (v < st.getLineCount()) st.setCaretOffset(st.getOffsetAtLine(v));
            int[] span = blockSpan(b, true);
            int height = leftText.getClientArea().height;
            if (span[0] < 0 || span[1] > height) {
                int top = leftText.getTopPixel();
                int target = top + span[0] - Math.max(3 * pitch, height / 4);
                // Snap to the top of a line so the first visible row is not cut in half
                int line = leftText.getLineIndex(target - top);
                target = Math.min(target, leftText.getLinePixel(line) + top);
                syncingScroll = true;
                leftText.setTopPixel(Math.max(0, target));
                rightText.setTopPixel(leftText.getTopPixel());
                syncingScroll = false;
            }
        } finally {
            navigating = false;
        }
        redrawAll();
    }

    /** Clicking or moving into a change selects it, so Take works on what the caret is in. */
    private void selectBlockAtCaret(boolean left) {
        StyledText st = left ? leftText : rightText;
        int m = modelOf(left, st.getLineAtOffset(st.getCaretOffset()));
        if (m < 0) return;
        for (int i = 0; i < blocks.size(); i++) {
            Block b = blocks.get(i);
            boolean inside = left ? m >= b.ls && m < b.le : m >= b.rs && m < b.re;
            if (inside) {
                if (i != current) {
                    current = i;
                    updateControls();
                    redrawAll();
                }
                return;
            }
        }
    }

    // ── Editing: take, swap, open, save ────────────────────────────────────────

    private void takeCurrent(boolean leftToRight) {
        flushRecompute();
        if (current >= 0 && current < blocks.size()) take(current, leftToRight);
    }

    /** Replace one side of a change with the other side's lines (works folded or not). */
    private void take(int index, boolean leftToRight) {
        flushRecompute();
        if (index < 0 || index >= blocks.size()) return;
        boolean targetLeft = !leftToRight;
        if (!canEdit(targetLeft)) {
            showStatus((targetLeft ? "Left" : "Right") + " side is read-only", true);
            return;
        }
        Block b = blocks.get(index);
        String[] src = leftToRight ? leftModel : rightModel;
        String[] dst = leftToRight ? rightModel : leftModel;
        int ss = leftToRight ? b.ls : b.rs, se = leftToRight ? b.le : b.re;
        int ts = leftToRight ? b.rs : b.ls, te = leftToRight ? b.re : b.le;
        String[] out = new String[ts + (se - ss) + (dst.length - te)];
        System.arraycopy(dst, 0, out, 0, ts);
        System.arraycopy(src, ss, out, ts, se - ss);
        System.arraycopy(dst, te, out, ts + (se - ss), dst.length - te);
        if (out.length == 0) out = new String[] { "" };

        hovered = -1;
        current = index;
        if (foldedLeft != null) {
            if (targetLeft) foldedLeft = out; else foldedRight = out;
        } else {
            replaceMinimal(targetLeft ? leftText : rightText, String.join("\n", out));
        }
        recomputeDiff();
        if (current >= blocks.size()) current = blocks.isEmpty() ? -1 : blocks.size() - 1;
        updateControls();
        redrawAll();
    }

    /** Change a widget's text by replacing only the part that differs (keeps scroll and caret). */
    private void replaceMinimal(StyledText st, String newText) {
        String old = st.getText();
        int max = Math.min(old.length(), newText.length());
        int p = 0;
        while (p < max && old.charAt(p) == newText.charAt(p)) p++;
        int s = 0;
        while (s < max - p && old.charAt(old.length() - 1 - s) == newText.charAt(newText.length() - 1 - s)) s++;
        suppressModify = true;
        try {
            st.replaceTextRange(p, old.length() - p - s, newText.substring(p, newText.length() - s));
        } finally {
            suppressModify = false;
        }
    }

    private void swapSides() {
        flushRecompute();
        String[] l = currentModel(true), r = currentModel(false);
        foldedLeft = foldedRight = null;
        leftV2M = rightV2M = leftM2V = rightM2V = null;
        expandedRegions.clear();
        FileSide t = leftSide;
        leftSide = rightSide;
        rightSide = t;
        Language lt = leftLang;
        leftLang = rightLang;
        rightLang = lt;
        setWidgetText(leftText, String.join("\n", r));
        setWidgetText(rightText, String.join("\n", l));
        recomputeDiff();
        redrawHeaders();
        updateTitle();
    }

    private void openFile(boolean left) {
        if (embedded) return;
        flushRecompute();
        if ((left ? leftDirty : rightDirty) && !confirmDiscard(left)) return;
        Shell shell = root.getShell();
        FileDialog dialog = new FileDialog(shell, SWT.OPEN);
        dialog.setText(left ? "Open Left File" : "Open Right File");
        FileSide cur = left ? leftSide : rightSide;
        if (cur.path != null) {
            java.nio.file.Path parent = Paths.get(cur.path).toAbsolutePath().getParent();
            if (parent != null) dialog.setFilterPath(parent.toString());
        }
        String path = dialog.open();
        if (path == null) return;
        loadSide(left, FileSide.fromFile(path, false));
    }

    private boolean confirmDiscard(boolean left) {
        FileSide s = left ? leftSide : rightSide;
        MessageBox mb = new MessageBox(root.getShell(), SWT.ICON_WARNING | SWT.YES | SWT.NO);
        mb.setText("Unsaved Changes");
        mb.setMessage("Discard your unsaved changes to " + displayName(s) + "?");
        return mb.open() == SWT.YES;
    }

    private static String displayName(FileSide s) {
        String n = s.name();
        return n.isEmpty() ? "this file" : n;
    }

    private boolean anySavable() {
        return (leftDirty && leftSide.canSave()) || (rightDirty && rightSide.canSave());
    }

    /** Save every side with unsaved edits. Returns false if anything was not saved. */
    private boolean saveFiles() {
        if (embedded) return true;
        flushRecompute();
        boolean ok = true;
        if (leftDirty) ok &= saveSide(true);
        if (rightDirty) ok &= saveSide(false);
        updateDirtyState();
        updateControls();
        return ok;
    }

    private boolean saveSide(boolean left) {
        FileSide side = left ? leftSide : rightSide;
        String name = displayName(side);
        if (!side.canSave()) {
            showStatus(name + " is read-only — not saved", true);
            return false;
        }
        String text = String.join("\n", currentModel(left));
        Shell shell = root.getShell();
        if (side.changedOnDisk()) {
            MessageBox mb = new MessageBox(shell, SWT.ICON_WARNING | SWT.YES | SWT.NO);
            mb.setText("File Changed on Disk");
            mb.setMessage(name + " was changed by another program after it was opened.\n\n"
                + "Overwrite it with your version?");
            if (mb.open() != SWT.YES) return false;
        }
        boolean wasMixed = side.mixedEol;
        try {
            side.save(text);
        } catch (CharacterCodingException e) {
            MessageBox mb = new MessageBox(shell, SWT.ICON_QUESTION | SWT.YES | SWT.NO);
            mb.setText("Encoding");
            mb.setMessage(name + " is saved as " + side.charset.name()
                + ", which cannot store some of the characters it now contains.\n\nSave it as UTF-8 instead?");
            if (mb.open() != SWT.YES) return false;
            side.charset = StandardCharsets.UTF_8;
            side.bom = false;
            side.guessedCharset = false;
            try {
                side.save(text);
            } catch (IOException e2) {
                return saveFailed(name, e2);
            }
        } catch (IOException e) {
            return saveFailed(name, e);
        }
        String eol = "\r\n".equals(side.eol) ? "CRLF" : "\r".equals(side.eol) ? "CR" : "LF";
        showStatus("Saved " + name + (wasMixed ? " (line endings made consistent: " + eol + ")" : ""), false);
        redrawHeaders();
        return true;
    }

    private boolean saveFailed(String name, IOException e) {
        showStatus("Could not save " + name + ": " + e.getMessage(), true);
        MessageBox mb = new MessageBox(root.getShell(), SWT.ICON_ERROR | SWT.OK);
        mb.setText("Save Failed");
        mb.setMessage("Could not save " + name + ".\n\n" + e.getMessage());
        mb.open();
        return false;
    }

    private boolean confirmClose() {
        flushRecompute();
        updateDirtyState();
        if (!leftDirty && !rightDirty) return true;
        MessageBox mb = new MessageBox(root.getShell(), SWT.ICON_WARNING | SWT.YES | SWT.NO | SWT.CANCEL);
        mb.setText("Unsaved Changes");
        mb.setMessage("Save your changes before closing?");
        int answer = mb.open();
        if (answer == SWT.CANCEL) return false;
        if (answer == SWT.YES) return saveFiles();
        return true;
    }

    private void updateDirtyState() {
        boolean l = canEdit(true) && !String.join("\n", leftModel).equals(leftSide.original);
        boolean r = canEdit(false) && !String.join("\n", rightModel).equals(rightSide.original);
        if (l == leftDirty && r == rightDirty) return;
        leftDirty = l;
        rightDirty = r;
        redrawHeaders();
        updateTitle();
    }

    private void updateTitle() {
        if (windowShell == null || windowShell.isDisposed()) return;
        String l = leftSide.name(), r = rightSide.name();
        if (l.startsWith("(")) l = "";
        if (r.startsWith("(")) r = "";
        String core = l.isEmpty() ? r : r.isEmpty() || r.equals(l) ? l : l + " ↔ " + r;
        boolean dirty = leftDirty || rightDirty;
        String title = (core.isEmpty() ? "" : core + " — ") + "File Compare";
        windowShell.setModified(dirty);
        windowShell.setText((dirty && !AppTheme.IS_MAC ? "* " : "") + title);
    }

    // ── Ignore whitespace / view mode ──────────────────────────────────────────

    private void toggleIgnoreWhitespace() {
        flushRecompute();
        ignoreWhitespace = !ignoreWhitespace;
        recomputeDiff();
    }

    private void setUnifiedMode(boolean on) {
        flushRecompute();
        if (unifiedMode == on) return;
        unifiedMode = on;
        ((GridData) sash.getLayoutData()).exclude = on;
        sash.setVisible(!on);
        ((GridData) unifiedPanel.getLayoutData()).exclude = !on;
        unifiedPanel.setVisible(on);
        if (on) refreshUnifiedView(); else if (collapseEqual) renderSideBySide();
        root.layout(true, true);
        updateControls();
        if (on) scrollToCurrent(); else redrawAll();
    }

    // ── Unified view ───────────────────────────────────────────────────────────

    private void refreshUnifiedView() {
        if (unifiedText == null || unifiedText.isDisposed()) return;
        String[] l = leftModel, r = rightModel;
        List<String> lines = new ArrayList<>();
        List<DiffType> types = new ArrayList<>();
        List<Integer> ol = new ArrayList<>(), or = new ArrayList<>();
        uniHunkLine = new int[blocks.size()];
        int pl = 0, pr = 0;
        for (int i = 0; i < blocks.size(); i++) {
            Block b = blocks.get(i);
            emitUnifiedEqual(l, r, pl, b.ls, pr, lines, types, ol, or);
            uniHunkLine[i] = lines.size();
            for (int k = b.ls; k < b.le; k++) { lines.add(l[k]); types.add(DiffType.REMOVED); ol.add(k); or.add(-1); }
            for (int k = b.rs; k < b.re; k++) { lines.add(r[k]); types.add(DiffType.ADDED); ol.add(-1); or.add(k); }
            pl = b.le;
            pr = b.re;
        }
        emitUnifiedEqual(l, r, pl, l.length, pr, lines, types, ol, or);
        uniTypes = types.toArray(new DiffType[0]);
        uniLeft = toArray(ol);
        uniRight = toArray(or);

        unifiedText.setRedraw(false);
        try {
            unifiedText.setText(String.join("\n", lines));
            int n = unifiedText.getLineCount();
            unifiedText.setLineBackground(0, n, null);
            List<StyleRange> all = new ArrayList<>();
            for (int v = 0; v < n && v < uniTypes.length; v++) {
                Color bg = uniTypes[v] == DiffType.HIDDEN ? pal.foldBg : lineColor(uniTypes[v]);
                if (bg != null) unifiedText.setLineBackground(v, 1, bg);
                String line = unifiedText.getLine(v);
                if (line.isEmpty()) continue;
                int off = unifiedText.getOffsetAtLine(v);
                if (uniTypes[v] == DiffType.HIDDEN) {
                    all.add(new StyleRange(off, line.length(), pal.foldFg, null));
                    continue;
                }
                boolean fromLeft = uniTypes[v] == DiffType.REMOVED;
                int m = fromLeft ? uniLeft[v] : uniRight[v];
                if (m < 0) continue;
                List<StyleRange> ls = new ArrayList<>();
                boolean[] state = fromLeft ? leftBlockState : rightBlockState;
                highlightSyntax(line, off, fromLeft ? leftLang : rightLang, m < state.length && state[m], ls);
                int[][] inner = fromLeft ? leftInner : rightInner;
                if (uniTypes[v] != DiffType.EQUAL && m < inner.length && inner[m] != null) {
                    addInner(ls, inner[m], off, line.length(), fromLeft ? pal.delInner : pal.addInner);
                }
                all.addAll(mergeStyles(ls));
            }
            unifiedText.setStyleRanges(cleanStyles(all, unifiedText.getCharCount()));
        } finally {
            unifiedText.setRedraw(true);
        }
        unifiedNums.redraw();
        unifiedHeader.redraw();
    }

    private void emitUnifiedEqual(String[] l, String[] r, int ls, int le, int rs,
                                  List<String> lines, List<DiffType> types, List<Integer> ol, List<Integer> or) {
        int count = le - ls;
        if (count <= 0) return;
        int ctx = Math.min(foldContext, count / 2);
        int hidden = count - 2 * ctx;
        int hidStart = ls + ctx;
        boolean fold = collapseEqual && count > COLLAPSE_THRESHOLD && hidden >= 2 && !expandedRegions.contains(hidStart);
        for (int i = 0; i < count; i++) {
            if (fold && i == ctx) {
                lines.add(foldMarkerText(hidden));
                types.add(DiffType.HIDDEN);
                ol.add(-(hidStart + 2));
                or.add(-(hidStart + 2));
                i = count - ctx - 1;
                continue;
            }
            lines.add(l[ls + i]);
            types.add(DiffType.EQUAL);
            ol.add(ls + i);
            or.add(rs + i);
        }
    }

    private void paintUnifiedNumbers(PaintEvent e) {
        GC gc = e.gc;
        Rectangle area = unifiedNums.getClientArea();
        gc.setBackground(pal.numBg);
        gc.fillRectangle(area);
        gc.setFont(monoFont);
        FontMetrics fm = gc.getFontMetrics();
        int baseline = Math.max(0, unifiedText.getBaseline() - fm.getAscent() - fm.getLeading());
        int dy = -textOffsetY(unifiedText, unifiedNums);
        int lineHeight = unifiedText.getLineHeight() + unifiedText.getLineSpacing();
        int colW = (area.width - BAR_WIDTH - 4) / 2;
        int split = BAR_WIDTH + colW;
        int n = unifiedText.getLineCount();
        for (int v = Math.max(0, unifiedText.getTopIndex() - 1); v < n && v < uniTypes.length; v++) {
            int y = unifiedText.getLinePixel(v) + dy;
            if (y > area.height) break;
            DiffType t = uniTypes[v];
            if (t == DiffType.HIDDEN) {
                gc.setBackground(pal.foldBg);
                gc.fillRectangle(0, y, area.width, lineHeight);
                gc.setForeground(pal.foldFg);
                String dots = "⋯";
                gc.drawText(dots, (area.width - gc.textExtent(dots).x) / 2, y + baseline, true);
                continue;
            }
            Color bg = numberColor(t);
            if (bg != null) {
                gc.setBackground(bg);
                gc.fillRectangle(0, y, area.width, lineHeight);
                gc.setBackground(barColor(t));
                gc.fillRectangle(0, y, BAR_WIDTH, lineHeight);
            }
            gc.setForeground(bg != null ? pal.numFgStrong : pal.numFg);
            if (uniLeft[v] >= 0) {
                String s = String.valueOf(uniLeft[v] + 1);
                gc.drawText(s, split - UNI_COL_PAD - gc.textExtent(s).x, y + baseline, true);
            }
            if (uniRight[v] >= 0) {
                String s = String.valueOf(uniRight[v] + 1);
                gc.drawText(s, area.width - 4 - UNI_COL_PAD - gc.textExtent(s).x, y + baseline, true);
            }
        }
        gc.setForeground(pal.divider);
        gc.drawLine(split, 0, split, area.height);
        gc.drawLine(area.width - 1, 0, area.width - 1, area.height);
    }

    // ── Keyboard ───────────────────────────────────────────────────────────────

    /**
     * Shortcuts, only while focus is inside this view (other windows keep their own keys):
     * <ul>
     *   <li>next / previous change: ⌥⌘↓ / ⌥⌘↑ on macOS, Alt+Down / Alt+Up elsewhere, and F7 / Shift+F7</li>
     *   <li>copy change right / left: ⌥⌘→ / ⌥⌘← on macOS, Alt+Right / Alt+Left elsewhere</li>
     *   <li>save ⌘S / Ctrl+S, find ⌘F / Ctrl+F, find next ⌘G / F3, go to line ⌘L / Ctrl+G</li>
     * </ul>
     * Modifiers must match exactly, so AltGr (Ctrl+Alt) text input and word navigation still work.
     */
    private void installKeyFilter() {
        keyDisplay = root.getDisplay();
        keyFilter = e -> {
            if (root == null || root.isDisposed()) return;
            if (!(e.widget instanceof Control) || !isInside((Control) e.widget)) return;
            if (handleKey(e)) e.doit = false;
        };
        keyDisplay.addFilter(SWT.KeyDown, keyFilter);
    }

    private boolean isInside(Control c) {
        for (Control p = c; p != null; p = p.getParent()) {
            if (p == root) return true;
            if (p instanceof Shell) return false;
        }
        return false;
    }

    private boolean handleKey(Event e) {
        int mods = e.stateMask & SWT.MODIFIER_MASK;
        int key = e.keyCode;
        boolean mac = AppTheme.IS_MAC;
        int nav = mac ? (SWT.MOD1 | SWT.MOD3) : SWT.MOD3;
        if (mods == nav) {
            switch (key) {
                case SWT.ARROW_UP:    goToPrevChange(); return true;
                case SWT.ARROW_DOWN:  goToNextChange(); return true;
                case SWT.ARROW_RIGHT: if (!embedded) takeCurrent(true); return !embedded;
                case SWT.ARROW_LEFT:  if (!embedded) takeCurrent(false); return !embedded;
                default: break;
            }
        }
        if (key == SWT.F7 && (mods == 0 || mods == SWT.SHIFT)) {
            if (mods == 0) goToNextChange(); else goToPrevChange();
            return true;
        }
        if (key == SWT.F3 && (mods == 0 || mods == SWT.SHIFT)) {
            if (mods == 0) goToNextFindMatch(); else goToPrevFindMatch();
            return true;
        }
        if (mods == SWT.MOD1) {
            if (key == 's' && !embedded) { saveFiles(); return true; }
            if (key == 'f') { showFind(); return true; }
            if (key == (mac ? 'l' : 'g')) { goToLine(); return true; }
            if (mac && key == 'g') { goToNextFindMatch(); return true; }
        }
        if (mac && mods == (SWT.MOD1 | SWT.SHIFT) && key == 'g') {
            goToPrevFindMatch();
            return true;
        }
        return false;
    }

    // ── Find ───────────────────────────────────────────────────────────────────

    private void createFindBar(Composite parent) {
        findBar = new Composite(parent, SWT.NONE);
        GridData gd = new GridData(SWT.FILL, SWT.CENTER, true, false);
        gd.exclude = true;
        findBar.setLayoutData(gd);
        findBar.setVisible(false);
        findBar.setBackground(pal.chrome);
        findBar.setLayout(grid(6, 8, 3, 4, 0));

        Label label = new Label(findBar, SWT.NONE);
        label.setText("Find");
        label.setBackground(pal.chrome);
        label.setForeground(pal.textDim);
        findField = new Text(findBar, SWT.BORDER | SWT.SINGLE | SWT.SEARCH);
        GridData fgd = new GridData(SWT.LEFT, SWT.CENTER, false, false);
        fgd.widthHint = 260;
        findField.setLayoutData(fgd);
        new ToolButton(findBar, IC_PREV, null, "Previous match  (Shift+Enter)", this::goToPrevFindMatch);
        new ToolButton(findBar, IC_NEXT, null, "Next match  (Enter)", this::goToNextFindMatch);
        findCount = new Label(findBar, SWT.NONE);
        findCount.setBackground(pal.chrome);
        findCount.setForeground(pal.textDim);
        GridData cgd = new GridData(SWT.FILL, SWT.CENTER, true, false);
        findCount.setLayoutData(cgd);
        new ToolButton(findBar, IC_CLOSE, null, "Close  (Esc)", this::hideFind);

        findField.addListener(SWT.Modify, e -> performFind());
        findField.addListener(SWT.KeyDown, e -> {
            if (e.keyCode == SWT.CR || e.keyCode == SWT.KEYPAD_CR) {
                if ((e.stateMask & SWT.SHIFT) != 0) goToPrevFindMatch(); else goToNextFindMatch();
                e.doit = false;
            } else if (e.keyCode == SWT.ESC) {
                hideFind();
                e.doit = false;
            }
        });
    }

    private void showFind() {
        if (findBar == null || findBar.isDisposed()) return;
        if (unifiedMode) setUnifiedMode(false);
        GridData gd = (GridData) findBar.getLayoutData();
        if (gd.exclude) {
            gd.exclude = false;
            findBar.setVisible(true);
            root.layout(true, true);
        }
        StyledText st = lastFocused == rightText ? rightText : leftText;
        String sel = st.getSelectionText();
        if (!sel.isEmpty() && sel.indexOf('\n') < 0) findField.setText(sel);
        findField.setFocus();
        findField.selectAll();
        if (!findField.getText().isEmpty()) performFind();
    }

    private void hideFind() {
        if (findBar == null || findBar.isDisposed()) return;
        GridData gd = (GridData) findBar.getLayoutData();
        gd.exclude = true;
        findBar.setVisible(false);
        root.layout(true, true);
        leftMatches.clear();
        rightMatches.clear();
        findIndex = -1;
        applyStyles(true);
        applyStyles(false);
        StyledText back = lastFocused != null && !lastFocused.isDisposed() ? lastFocused : leftText;
        back.setFocus();
    }

    private void performFind() {
        flushRecompute();
        searchForMatches(true);
        applyFindHighlights();
        scrollToCurrentMatch();
        updateFindCount();
    }

    private void searchForMatches(boolean resetIndex) {
        int keep = findIndex;
        leftMatches.clear();
        rightMatches.clear();
        findIndex = -1;
        String query = findField.getText();
        if (query.isEmpty()) return;
        String q = query.toLowerCase(Locale.ROOT);
        collectMatches(leftText.getText().toLowerCase(Locale.ROOT), q, leftMatches);
        collectMatches(rightText.getText().toLowerCase(Locale.ROOT), q, rightMatches);
        if (lastFocused == rightText && !rightMatches.isEmpty()) findIndex = 0;
        else if (!leftMatches.isEmpty()) { findIndex = 0; lastFocused = leftText; }
        else if (!rightMatches.isEmpty()) { findIndex = 0; lastFocused = rightText; }
        if (!resetIndex && keep >= 0 && keep < currentMatches().size()) findIndex = keep;
    }

    private static void collectMatches(String text, String q, List<int[]> out) {
        int idx = 0;
        while ((idx = text.indexOf(q, idx)) != -1) {
            out.add(new int[] { idx, q.length() });
            idx += Math.max(1, q.length());
        }
    }

    private List<int[]> currentMatches() {
        return lastFocused == rightText ? rightMatches : leftMatches;
    }

    private void applyFindHighlights() {
        applyStyles(true);
        applyStyles(false);
        boolean onLeft = lastFocused != rightText;
        highlightMatches(leftText, leftMatches, onLeft ? findIndex : -1);
        highlightMatches(rightText, rightMatches, onLeft ? -1 : findIndex);
    }

    private void highlightMatches(StyledText st, List<int[]> matches, int currentIdx) {
        int charCount = st.getCharCount();
        for (int i = 0; i < matches.size(); i++) {
            int off = matches.get(i)[0], len = matches.get(i)[1];
            if (off < 0 || off + len > charCount) continue;
            Color bg = i == currentIdx ? pal.findCurrent : pal.findMatch;
            StyleRange[] existing = st.getStyleRanges(off, len);
            int pos = off, end = off + len;
            for (StyleRange sr : existing) {
                if (sr.start > pos) st.setStyleRange(new StyleRange(pos, sr.start - pos, null, bg));
                int s = Math.max(pos, sr.start), e = Math.min(end, sr.start + sr.length);
                if (e > s) {
                    StyleRange h = new StyleRange(s, e - s, sr.foreground, bg);
                    h.fontStyle = sr.fontStyle;
                    st.setStyleRange(h);
                }
                pos = Math.max(pos, sr.start + sr.length);
            }
            if (pos < end) st.setStyleRange(new StyleRange(pos, end - pos, null, bg));
        }
    }

    private void goToNextFindMatch() {
        List<int[]> m = currentMatches();
        if (m.isEmpty()) {
            if (findBar.isVisible()) return;
            showFind();
            return;
        }
        findIndex = findIndex < 0 ? 0 : (findIndex + 1) % m.size();
        applyFindHighlights();
        scrollToCurrentMatch();
        updateFindCount();
    }

    private void goToPrevFindMatch() {
        List<int[]> m = currentMatches();
        if (m.isEmpty()) return;
        findIndex = findIndex <= 0 ? m.size() - 1 : findIndex - 1;
        applyFindHighlights();
        scrollToCurrentMatch();
        updateFindCount();
    }

    private void scrollToCurrentMatch() {
        List<int[]> m = currentMatches();
        if (findIndex < 0 || findIndex >= m.size()) return;
        StyledText st = lastFocused == rightText ? rightText : leftText;
        st.setSelection(m.get(findIndex)[0], m.get(findIndex)[0] + m.get(findIndex)[1]);
        st.showSelection();
    }

    private void updateFindCount() {
        int total = leftMatches.size() + rightMatches.size();
        String s;
        if (total == 0) s = findField.getText().isEmpty() ? "" : "No matches";
        else if (findIndex >= 0) {
            int abs = (lastFocused == rightText ? leftMatches.size() : 0) + findIndex + 1;
            s = abs + " of " + total;
        } else s = total + " found";
        findCount.setText(s);
    }

    // ── Go to line ─────────────────────────────────────────────────────────────

    private void goToLine() {
        if (unifiedMode) return;
        StyledText target = lastFocused == rightText ? rightText : leftText;
        boolean left = target == leftText;
        Shell parent = target.getShell();
        Shell dialog = new Shell(parent, SWT.DIALOG_TRIM | SWT.APPLICATION_MODAL);
        dialog.setText("Go to Line");
        dialog.setLayout(grid(2, 12, 12, 8, 0));
        Label label = new Label(dialog, SWT.NONE);
        label.setText((left ? "Left" : "Right") + " line (1–" + (left ? leftModel : rightModel).length + "):");
        Text input = new Text(dialog, SWT.BORDER | SWT.SINGLE);
        GridData gd = new GridData(SWT.FILL, SWT.CENTER, true, false);
        gd.widthHint = 100;
        input.setLayoutData(gd);
        input.addListener(SWT.KeyDown, e -> {
            if (e.keyCode == SWT.CR || e.keyCode == SWT.KEYPAD_CR) {
                try {
                    int line = Integer.parseInt(input.getText().trim()) - 1;
                    String[] model = left ? leftModel : rightModel;
                    line = Math.max(0, Math.min(model.length - 1, line));
                    int v = viewOf(left, line);
                    if (v < target.getLineCount()) {
                        target.setCaretOffset(target.getOffsetAtLine(v));
                        target.setTopIndex(Math.max(0, v - 5));
                        target.setFocus();
                    }
                } catch (NumberFormatException ignored) {
                    // not a number: just close
                }
                dialog.close();
            } else if (e.keyCode == SWT.ESC) {
                dialog.close();
            }
        });
        dialog.pack();
        Rectangle pb = parent.getBounds();
        Point size = dialog.getSize();
        dialog.setLocation(pb.x + (pb.width - size.x) / 2, pb.y + (pb.height - size.y) / 3);
        dialog.open();
    }

    // ── Inner-line differences ─────────────────────────────────────────────────

    /** Pair the lines of a changed block by similarity and mark what changed inside each pair. */
    private void pairAndHighlight(Block b, String[] l, String[] r) {
        int n = b.leftCount(), m = b.rightCount();
        int[] pairOf = new int[n];
        Arrays.fill(pairOf, -1);
        if ((long) n * m <= PAIR_MAX_CELLS) {
            double[][] sim = new double[n][m];
            for (int i = 0; i < n; i++) {
                for (int j = 0; j < m; j++) sim[i][j] = similarity(l[b.ls + i], r[b.rs + j]);
            }
            double[][] best = new double[n + 1][m + 1];
            for (int i = 1; i <= n; i++) {
                for (int j = 1; j <= m; j++) {
                    double s = Math.max(best[i - 1][j], best[i][j - 1]);
                    double d = sim[i - 1][j - 1];
                    if (d >= 0.3) s = Math.max(s, best[i - 1][j - 1] + d);
                    best[i][j] = s;
                }
            }
            int i = n, j = m;
            while (i > 0 && j > 0) {
                double d = sim[i - 1][j - 1];
                if (d >= 0.3 && Math.abs(best[i][j] - (best[i - 1][j - 1] + d)) < 1e-9) {
                    pairOf[i - 1] = j - 1;
                    i--; j--;
                } else if (best[i - 1][j] >= best[i][j - 1]) {
                    i--;
                } else {
                    j--;
                }
            }
        } else {
            for (int i = 0; i < Math.min(n, m); i++) pairOf[i] = i;
        }
        for (int i = 0; i < n; i++) {
            if (pairOf[i] < 0) continue;
            int li = b.ls + i, ri = b.rs + pairOf[i];
            int[][] ranges = innerDiff(l[li], r[ri]);
            if (ranges != null) {
                leftInner[li] = ranges[0];
                rightInner[ri] = ranges[1];
            }
        }
    }

    /** Share of non-blank tokens the two lines have in common (0..1). */
    private static double similarity(String a, String b) {
        if (a.isBlank() && b.isBlank()) return 1;
        if (a.isBlank() || b.isBlank()) return 0;
        Map<String, Integer> counts = new HashMap<>();
        int na = 0, nb = 0, common = 0;
        for (Token t : tokenize(a)) {
            if (t.blank) continue;
            counts.merge(t.text, 1, Integer::sum);
            na++;
        }
        for (Token t : tokenize(b)) {
            if (t.blank) continue;
            nb++;
            Integer c = counts.get(t.text);
            if (c != null && c > 0) { common++; counts.put(t.text, c - 1); }
        }
        return na + nb == 0 ? 0 : 2.0 * common / (na + nb);
    }

    private static final class Token {
        final String text;
        final int start, end;
        final boolean blank;
        Token(String line, int start, int end) {
            this.text = line.substring(start, end);
            this.start = start;
            this.end = end;
            this.blank = text.isBlank();
        }
    }

    /** Words (letters/digits/_ in any script), runs of whitespace, and single other characters. */
    private static List<Token> tokenize(String line) {
        List<Token> tokens = new ArrayList<>();
        int i = 0, n = line.length();
        while (i < n) {
            int start = i;
            char c = line.charAt(i);
            if (Character.isWhitespace(c)) {
                while (i < n && Character.isWhitespace(line.charAt(i))) i++;
            } else if (Character.isLetterOrDigit(c) || c == '_') {
                while (i < n && (Character.isLetterOrDigit(line.charAt(i)) || line.charAt(i) == '_'
                        || Character.getType(line.charAt(i)) == Character.NON_SPACING_MARK)) i++;
            } else {
                i += Character.isHighSurrogate(c) && i + 1 < n ? 2 : 1;
            }
            tokens.add(new Token(line, start, i));
        }
        return tokens;
    }

    /**
     * Column ranges that differ between two paired lines, as {left[], right[]} of [start, end)
     * pairs, or null when the lines share too little for a highlight to help.
     */
    private int[][] innerDiff(String a, String b) {
        if (a.equals(b)) return null;
        if (a.length() > INNER_MAX_LINE || b.length() > INNER_MAX_LINE) return prefixSuffix(a, b);
        List<Token> ta = tokenize(a), tb = tokenize(b);
        if ((long) ta.size() * tb.size() > INNER_MAX_CELLS) return prefixSuffix(a, b);
        String[] ka = new String[ta.size()], kb = new String[tb.size()];
        for (int i = 0; i < ka.length; i++) ka[i] = ta.get(i).blank ? " " : ta.get(i).text;
        for (int i = 0; i < kb.length; i++) kb[i] = tb.get(i).blank ? " " : tb.get(i).text;
        boolean[] ca = new boolean[ka.length], cb = new boolean[kb.length];
        for (DiffEngine.Edit e : DiffEngine.diff(ka, kb)) {
            for (int i = e.leftStart; i < e.leftEnd; i++) ca[i] = true;
            for (int j = e.rightStart; j < e.rightEnd; j++) cb[j] = true;
        }
        if (mostlyChanged(ta, ca) && mostlyChanged(tb, cb)) return null;
        return new int[][] { changedRanges(ta, ca, a), changedRanges(tb, cb, b) };
    }

    private static boolean mostlyChanged(List<Token> tokens, boolean[] changed) {
        int same = 0, total = 0;
        for (int i = 0; i < tokens.size(); i++) {
            Token t = tokens.get(i);
            if (t.blank) continue;
            int len = t.end - t.start;
            total += len;
            if (!changed[i]) same += len;
        }
        return total > 0 && same < total * 0.25;
    }

    /** Changed tokens as column ranges: blanks trimmed, neighbours split by a space or one character joined. */
    private static int[] changedRanges(List<Token> tokens, boolean[] changed, String line) {
        List<int[]> spans = new ArrayList<>();
        for (int i = 0; i < tokens.size(); i++) {
            Token t = tokens.get(i);
            if (!changed[i] || t.blank) continue;
            if (!spans.isEmpty()) {
                int[] last = spans.get(spans.size() - 1);
                String gap = line.substring(last[1], t.start);
                if (gap.isBlank() || gap.length() <= 1) { last[1] = t.end; continue; }
            }
            spans.add(new int[] { t.start, t.end });
        }
        int[] out = new int[spans.size() * 2];
        for (int i = 0; i < spans.size(); i++) {
            out[2 * i] = spans.get(i)[0];
            out[2 * i + 1] = spans.get(i)[1];
        }
        return out;
    }

    /** Cheap highlight for very long lines: everything between the common prefix and suffix. */
    private static int[][] prefixSuffix(String a, String b) {
        int max = Math.min(a.length(), b.length());
        int p = 0;
        while (p < max && a.charAt(p) == b.charAt(p)) p++;
        int s = 0;
        while (s < max - p && a.charAt(a.length() - 1 - s) == b.charAt(b.length() - 1 - s)) s++;
        return new int[][] { trimRange(a, p, a.length() - s), trimRange(b, p, b.length() - s) };
    }

    private static int[] trimRange(String s, int start, int end) {
        while (start < end && Character.isWhitespace(s.charAt(start))) start++;
        while (end > start && Character.isWhitespace(s.charAt(end - 1))) end--;
        return end > start ? new int[] { start, end } : new int[0];
    }
}
