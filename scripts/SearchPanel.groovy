// Copyright (C) 2026  euu2021 (Github)
// SPDX-License-Identifier: GPL-2.0-or-later
// Discussion thread: https://github.com/freeplane/freeplane/discussions/3123
// Version: 1.0

/***************************************************************************

 Search Panel — cross-cutting search with lines linking each result to its node.

 A slimmed-down version of the search panel from UtilityPanels.groovy (v1.48), by euu2021:
 https://github.com/euu2021/Freeplane_UtilityPanels

 Kept from UtilityPanels: the cross-cutting search (one term on the node, the rest on ancestors),
 the lines linking each result to its node, and the retractable panel (expands on hover/focus).

 Added here, on top of that search:
   - LIVE MAP FILTER: while you type, the map shows only the results + the ancestor path down to
     them; folded branches are opened to reveal a result. Cleared search / closed panel RESTORE the
     folding to the pre-search state (unlike FP's native filter). View-only.
   - UN-MINIMIZE the result nodes so they are readable; restored to minimized on clear/close.
   - TERM HIGHLIGHT on the map nodes (same grifo as the list) -- both plain and HTML/wrapped/multi-line
     nodes. View-only, never touches the model.

 Credits: the cross-cutting search, and the way a result shows the chain of nodes that matched, come
 from the Jumper add-on, by lilive (https://github.com/lilive/Freeplane-Jumper). Filtering the map
 while typing was suggested by aaa1386 (https://github.com/freeplane/freeplane/issues/2926).

 The panel does NOT follow the active map: it attaches to the MapView it was launched on and stays
 there. Each tab has its own MapViewScrollPane, so each map can have its own panel.

 Usage:
   - launch the script      -> opens the panel; launching again while open TOGGLES it closed
   - ESC                    -> clears the search (text + filter + folding/minimize restore); panel stays
   - » on the title bar     -> TOGGLE: pins the panel wide (50% of the map), ignoring hover
   The selected node is always centered in the part of the map the panel leaves free.
   - ✕ on the title bar     -> closes the panel
   - ⌫ next to the field    -> clears the search
   - type                   -> live-filters the map, highlights the terms, auto-selects the result
                               CLOSEST to the node you were on when you started typing
   - ↑ / ↓ / Home / End     -> navigate the map through the results (changes the selection live)
   - click a result         -> goes to the node in the map
   - ENTER                  -> closes the panel, centered on the current result
   While there is text in the field, focus stays glued to it; on close, focus returns to the map so
   the arrow keys navigate the nodes.

 Widths: retracted (viewport/20) -> expanded on hover/focus (x4) -> fixed wide (» , 50%)

 *****************************************************************/

// @ExecutionModes({ON_SINGLE_NODE="/menu_bar/euu"})

import groovy.transform.CompileStatic
import groovy.transform.Field

import org.freeplane.core.ui.components.UITools
import org.freeplane.core.util.HtmlUtils
import org.freeplane.features.filter.Filter
import org.freeplane.features.filter.FilterController
import org.freeplane.features.filter.condition.ICondition
import org.freeplane.features.map.MapModel
import org.freeplane.features.map.NodeModel
import org.freeplane.features.text.ShortenedTextModel
import org.freeplane.features.map.clipboard.MapClipboardController
import org.freeplane.features.map.mindmapmode.MMapController
import org.freeplane.features.map.mindmapmode.InsertionRelation
import org.freeplane.features.mode.Controller
import org.freeplane.features.nodestyle.NodeStyleController
import org.freeplane.features.styles.LogicalStyleController.StyleOption
import org.freeplane.view.swing.map.MapView
import org.freeplane.view.swing.map.MapViewScrollPane
import org.freeplane.view.swing.map.NodeView
import org.freeplane.view.swing.map.ZoomableLabelUI

import javax.swing.*
import javax.swing.event.ChangeEvent
import javax.swing.event.ChangeListener
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.event.ListSelectionListener
import javax.swing.text.Position
import javax.swing.text.View

import java.awt.*
import java.awt.event.*
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.dnd.*

// after java.awt.*: without this, List becomes java.awt.List, which is not generic
import java.util.List


/*
 ↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓ User settings ↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓
*/

@Field String panelTextFontName = "Dialog"
@Field int panelTextFontSize = 15

// line 2 of each result: the breadcrumb (ancestor path), smaller than line 1
@Field int breadcrumbFontSize = 11

@Field int retractedWidthFactor = 20
@Field int expandedWidthFactor = 4

// the » button on the bar: pins the panel at this fraction of the viewport width, ignoring hover
@Field int wideWidthPercent = 50
@Field String wideOffSymbol = "»"
@Field String wideOnSymbol = "«"

@Field int maxNumberOfResults = 500

// which result is auto-selected when a search finishes: the one CLOSEST to the node you were on when
// you started typing, instead of the first one in document order. You are usually looking for
// something near where you already are. Distance = tree distance (steps up to the common ancestor +
// steps back down), so a child counts 1, a sibling 2, a nephew 3, and another branch much more; ties
// go to the first one in document order. The reference node is captured when the field goes from
// empty to non-empty and stays FROZEN while you keep typing -- otherwise each keystroke would measure
// from the result the previous keystroke selected, and the choice would drift down the map.
@Field boolean selectNearestResultFirst = true

// Live map filter: while you type, the MAP is filtered to show only the results found (plus the
// ancestor path down to each), the SAME set shown in the list. The folding opened to reveal a
// result is RESTORED when the search is cleared or the panel closes — unlike FP's native filter,
// which leaves it open. That restore is the whole point of this over LiveFilterPanel.groovy.
@Field boolean liveMapFilter = true
// what the map filter keeps visible besides the result nodes themselves:
@Field boolean showFilterAncestors = true      // the path down to each result (needed to see it)
@Field boolean showFilterDescendants = false   // the whole subtree under each result

// un-minimize (un-shorten) the result nodes so you can READ them, whatever autoMinimizerListener
// shortened. On clear/close they go back to the minimized state — except the node you landed on,
// which stays readable (same "leave me on my result" rule as the folding restore).
@Field boolean unminimizeResults = true

// paint the matched terms highlighted ON the map nodes too (same grifo as the list), as a
// translucent marker over the text. VIEW-ONLY: never touches the node model, so nothing can be
// saved/persisted — a sudden FP exit leaves the .mm untouched. Handles plain single-line nodes (via
// FontMetrics) AND HTML nodes (via the text View's modelToView, which also covers multi-line/wrapped
// nodes -- wrapped text in FP is always HTML, since the plain label never wraps).
@Field boolean mapTermHighlight = true
@Field int mapHighlightAlpha = 110   // 0 = invisible, 255 = opaque marker over the text
// HTML nodes = every wrapped/multi-line node. ON: cracked the ScaledHTML transform (modelToView
// returns unscaled coords, multiply by zoom -- see addHtmlTermHighlights).
@Field boolean mapHighlightHtml = true

// general debounce: coalesce fast typing before the whole pipeline (search + map filter +
// un-minimize) runs. The DocumentListener restart()s the timer, so this delays EVERYTHING, not just
// the filter. searchGeneration still guards any searches that overlap despite the debounce.
@Field int liveSearchDelayMs = 400
@Field int retractDelayMs = 400

// expand/retract transition: interpolates the width in short steps (ease-out) instead
// of jumping in a single frame. 0 or 1 = no animation
@Field int resizeAnimationSteps = 4
@Field int resizeAnimationStepMs = 15

// animation is skipped above this many results: painting one frame was MEASURED at
// ~690ms with 500 results (HTML cells ~520ms, lines overlay ~660ms; paintImmediately
// on the live panel, 25k-node map) -- a multi-frame transition is unfeasible there,
// and the cost is in the PAINT itself, not in the line recomputation.
@Field int resizeAnimationMaxResults = 50

// the lines linking each result in the list to its node on the map. OFF = the list still works the
// same (colored frame per item, selection tint, map filter, term highlights); only the drawn links
// disappear -- and, with many results, the paint gets a lot cheaper (see resizeAnimationMaxResults).
@Field boolean connectionLines = true

@Field float lineThickness = 5.5f

// hover/selection on a result: its line thickens and the others fade (low alpha)
@Field float emphasizedLineThickness = 9f
@Field int dimmedLineAlpha = 55   // 0 = invisible, 255 = full

@Field int widthOfTheClearButton = 30

// glyphs verified in the Dialog font (all exist; width in bold 13px):
//   ⌫ 17px erase-left   ⌦ 17px erase-right   ⎌ 9px undo
//   ✕ 11px  ✖ 11px  ✗ 11px  ⊗ 11px  ⨯ 9px  × 8px  X 9px
@Field String clearButtonSymbol = "⌫"
@Field String closeButtonSymbol = "✕"

@Field int titleBarHeight = 24
@Field String titleBarText = "Search"

// shown faded in the empty field; disappears on the first keystroke
@Field String searchFieldPlaceholder = "Type to search…"

// opaque background of the top and bottom bars. the text color comes from here on its own, via
// UITools.getTextColorForBackground (cutoff: luminance > 160 -> black, otherwise white).
//
// ⚠️ Do NOT use medium gray: between #767676 and #a0a0a0 the cutoff still yields WHITE text, but
// there is no longer any contrast. Measured: #808080 -> 3.95:1 and #a0a0a0 -> 2.61:1 (illegible);
// #a1a1a1 crosses the cutoff, turns to black text and jumps to 8.13:1.
// Safe: up to #767676 (white text) or from #a1a1a1 on (black text).
@Field Color barColor = new Color(0x50, 0x50, 0x50)

@Field int panelBorderThickness = 1
// 0 = invisible, 255 = full color (white over a dark map, black over a light map)
@Field int panelBorderOpacity = 150

// the highlighted text is always black over this color, so pick a light one.
// amber instead of #00ff00: pure lime green screamed on every result at once
@Field String highlightColorHex = "#ffd54f"

// arrows between the nodes of the result chain: one per level of distance
@Field String arrowSymbol = "»"

// Red chosen by sweeping, maximizing the WORST contrast among white background,
// #3d3d3d, #1e1e1e and black -- because the item background is the node's (or the map's) and can be
// any of them. Measured: white 3.52:1 · #3d3d3d 3.08:1 · black 5.96:1.
//
// ⚠️ Don't swap it for Jumper's #cc0000: it gives 5.89:1 on white but *1.85:1* on #3d3d3d.
// ⚠️ ~3.1:1 is the CEILING for a single color: 4.5:1 against white requires luminance <=0.18 and
//    against #3d3d3d requires >=0.38 -- impossible. To get past 3.1 you need TWO colors,
//    chosen by the item background (empty here = inherits the text color, always legible).
@Field String arrowColorHex = "#ff3c3c"

// Drag and drop between panel and map.
//  - dragging a result INTO the map: the map receives it as in an internal drag.
//  - dropping a map node ONTO a result: reparents the node as a child of the result.
// ⚠️ ACTION_MOVE reparents for real (destructive). Switch to DnDConstants.ACTION_COPY
// if you want dragging into the map to merely COPY. (UtilityPanels uses MOVE.)
@Field int dragDropAction = DnDConstants.ACTION_MOVE
// highlight of the target cell while a map node hovers over it
@Field Color dropHighlightColor = new Color(0xFF, 0xC1, 0x07)

/*
 ↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑ User settings ↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑
*/


@Field final String PANEL_NAME = "SearchPanel"
@Field final String OVERLAY_NAME = "SearchPanelLines"
@Field final String SEARCH_FIELD_NAME = "SearchPanelField"

// programmatic closer: the round that opens leaves here a closure that sees its own
// state (a fresh execution has empty @Fields and could not reach the listeners nor
// the supplier). This is what the re-trigger toggle calls.
@Field final String CLOSE_HANDLE_KEY = "SearchPanelCloseHandle"
@Field final String SUPPLIER_KEY = "SearchPanelReservedAreaSupplier"

// Harmonized palettes (Tableau/Material tones) in place of the saturated AWT constants
// (Color.CYAN, Color.MAGENTA... -- which gave an applet look; Color.CYAN.brighter()
// was even a no-op, the channels were already at 255). Similar lightness within
// each palette: dark enough for a light map, light enough for a dark map.
@Field final List<Color> COLORS_FOR_LIGHT_BG = [
        new Color(0x1f, 0x77, 0xb4),   // blue
        new Color(0xd6, 0x27, 0x28),   // red
        new Color(0x2c, 0xa0, 0x2c),   // green
        new Color(0x94, 0x67, 0xbd),   // purple
        new Color(0xe6, 0x51, 0x00),   // orange
        new Color(0x00, 0x83, 0x8f),   // teal
        new Color(0xc2, 0x18, 0x5b),   // magenta
        new Color(0x6d, 0x4c, 0x41),   // brown
]

@Field final List<Color> COLORS_FOR_DARK_BG = [
        new Color(0x4f, 0xc3, 0xf7),   // blue
        new Color(0xef, 0x53, 0x50),   // red
        new Color(0x81, 0xc7, 0x84),   // green
        new Color(0xba, 0x68, 0xc8),   // purple
        new Color(0xff, 0xb7, 0x4d),   // orange
        new Color(0x4d, 0xd0, 0xe1),   // cyan
        new Color(0xf0, 0x62, 0x92),   // pink
        new Color(0xff, 0xf1, 0x76),   // yellow
]

@Field MapView boundMapView
@Field MapViewScrollPane boundScrollPane
// Where the panel and the lines overlay actually hang. NOT the scroll pane: it reports
// isOptimizedDrawingEnabled() == true, promising Swing that its children never overlap — a
// promise broken the moment something sits over the viewport. Swing then repaints the
// viewport alone and wipes the overlay for a frame (the flicker with the Map Overview
// turned OFF; having the overview visible merely masked it). Its parent, Freeplane's own
// MapViewPane, is the sanctioned overlay host: isOptimizedDrawingEnabled() returns false
// ("enable overlap") and its layout ignores children added WITHOUT constraints — exactly
// how Freeplane hangs the Map Overview itself.
@Field Container overlayHost

@Field JPanel searchPanel
@Field JTextField searchField
// the field's own L&F background, captured at creation: the no-match tint blends into it
// and restores from it
@Field Color searchFieldDefaultBackground
@Field JLabel statusLabel
@Field JList<NodeModel> resultsList
@Field JScrollPane resultsScrollPane
@Field DefaultListModel<NodeModel> results = new DefaultListModel<NodeModel>()

@Field JPanel linesOverlay
@Field List<Map<String, Object>> lineData = []
@Field boolean linesRefreshPending = false
// term-highlight rectangles on the map nodes, in the OVERLAY's coordinates (view-only, recomputed
// on every refreshLines like the connection lines). Painted as a translucent marker over the text.
@Field List<Rectangle> highlightRects = []
@Field Object reservedAreaSupplier

@Field Timer liveSearchTimer
@Field Timer retractTimer
@Field Timer resizeAnimationTimer
@Field MouseListener hoverListener
@Field ComponentListener mapViewListener
@Field ComponentListener viewportListener
// keeps stray character keys off the MAP while the search field should own focus -- see installKeyGuard
@Field java.awt.KeyEventDispatcher keyGuard

@Field JButton wideButton
@Field boolean wideMode = false

@Field String searchText = ""
@Field String lastSearchText = ""
// the terms of the current search, in lowercase: the renderer builds the chain from them
@Field String[] currentTerms = new String[0]
@Field boolean mouseOverPanel = false

// where the user was when the current typing session started: the reference for
// selectNearestResultFirst. null = no session in progress (empty field), so the next typed character
// recaptures it.
@Field NodeModel nearestReferenceNode = null

// with live search at 0ms, two searches can be in flight at once and the one that
// FINISHES last would win, even if it's the older one. Each search (and each clear)
// increments the generation; a late done() compares the one it captured against the current
// one and discards itself. The FIX anchors on the EDT accesses (runSearch, clearSearch, done) --
// so an int is enough. doInBackground also reads the field, but only to ABORT EARLY a
// superseded search: reading a stale value off the EDT merely delays the abort; what keeps a
// stale result from winning is still the check in done().
@Field int searchGeneration = 0

// Live map filter state. nodesUnfoldedByFilter accumulates every branch WE opened to reveal a
// result; on clear/close we re-fold exactly those, so the folding returns to the pre-search state.
// It lives in THIS round's @Fields, which the closer (registered before the listeners) captures --
// so the folding is restored even across a restart/purge, the same mechanism the listeners rely on.
@Field boolean mapFilterActive = false
@Field final Set<NodeModel> nodesUnfoldedByFilter = new LinkedHashSet<NodeModel>()
// twin of the above for the minimized (shortened) state: every result WE un-minimized, to
// re-minimize on clear/close (except the node you land on).
@Field final Set<NodeModel> nodesUnminimizedByFilter = new LinkedHashSet<NodeModel>()

// HTML of each result, ready-made: the renderer runs on every repaint of every cell, so the
// expensive work (chain, highlight, escape) is done ONCE per search, in the SwingWorker. The map
// is built off the EDT and swapped wholesale in done() -- the renderer never reads it mid-build.
@Field Map<NodeModel, String> itemHtmlCache = [:]

// ONE JLabel PER RESULT, instead of the single shared component a ListCellRenderer normally reuses.
// ⚠️ This is the difference between a usable panel and a frozen one on a big map. A shared label gets
// setText(<a different HTML>) for every cell on every repaint, and each of those rebuilds the whole
// BasicHTML view: MEASURED at ~15 ms per cell (the breadcrumbs here reach 5 kB of <span style=…>), so
// the ~31 visible cells cost ~460 ms per frame -- and a pan repaints them all (see createLinesOverlay).
// With a label per result the text never changes, JLabel.setText short-circuits on an equal value, the
// parsed view survives, and the same 31 cells cost ~2,4 ms. Verified on the 22k-node test map.
// Rebuilt on every search (the highlight <span>s change with the terms), so it is dropped wherever
// itemHtmlCache is.
@Field Map<NodeModel, JLabel> cellLabelCache = [:]
// borders are per color, not per cell: a fresh MatteBorder on every render is pure churn
@Field final Map<Color, javax.swing.border.Border> cellBorderCache = [:]

// ⚠️ The single biggest win in the whole panel, and completely non-obvious. A JList paints its cells
// through a CellRendererPane, which ADDS the component to itself to paint it and REMOVES every cell
// at the end (BasicListUI.paint -> rendererPane.removeAll()). Entering and leaving a container fires
// "graphicsConfiguration" on the component -- and BasicLabelUI listens to that property and REBUILDS
// the HTML view from scratch. So the parsed HTML was thrown away and rebuilt twice per cell per
// repaint, no matter how well we cached the text.
// PROVED by sampling the EDT's stack during the paint: the hot frames were
// Component.setGraphicsConfiguration -> firePropertyChange -> BasicLabelUI.propertyChange ->
// BasicHTML.updateRenderer -> createHTMLView. Ignoring that one property took the result list's
// paint from 1180 ms to 11,5 ms (286 results, 31 cells on screen).
// The trade-off is real but tiny: if the label ever moved to a screen with a different graphics
// configuration, its HTML would not be re-created for the new one.
@Field javax.swing.plaf.basic.BasicLabelUI cachedCellLabelUi

javax.swing.plaf.basic.BasicLabelUI cellLabelUi() {
    if (cachedCellLabelUi == null) {
        cachedCellLabelUi = new javax.swing.plaf.basic.BasicLabelUI() {
            @Override
            void propertyChange(java.beans.PropertyChangeEvent event) {
                if ("graphicsConfiguration" == event.getPropertyName()) return
                super.propertyChange(event)
            }
        }
    }
    return cachedCellLabelUi
}

@Field Font cachedItemFont
@Field int cachedCellHeight = 0
@Field final Map<Character, Character> accentFoldCache = new java.util.concurrent.ConcurrentHashMap<Character, Character>()
@Field Stroke solidLineStroke
@Field Stroke dashedLineStroke
@Field Stroke emphasizedSolidStroke
@Field Stroke emphasizedDashedStroke

// result currently under the cursor (-1 = none). The active line = this one, or the selection when
// there is no hover; the overlay repaints when it changes. Only affects the EMPHASIS of the lines, no navigation.
@Field int hoveredResultIndex = -1


/*
 ↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓ Main code ↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓
*/

boundMapView = Controller.currentController.mapViewManager.mapView as MapView
// getAncestorOfClass is the Freeplane idiom (used everywhere): robust to changes in the
// hierarchy's depth and returns a clean null, vs .parent.parent which counts steps by hand
// and blows up midway.
boundScrollPane = SwingUtilities.getAncestorOfClass(MapViewScrollPane, boundMapView) as MapViewScrollPane
overlayHost = resolveOverlayHost()

if (focusPanelAlreadyOnThisMap()) return

// CRITICAL ORDER against leaks: the closer goes into the scrollPane BEFORE any
// listener exists. This way, EVERY listener we create below is already covered -- if this
// script dies midway, or we restart, the next round finds the closer and clears the
// listeners by reference. Registering last (as it was before) left the listeners
// orphaned and firing forever on every map movement -- the leak that degraded
// UtilityPanels over time.
boundScrollPane.putClientProperty(CLOSE_HANDLE_KEY, { -> closePanel() })

liveSearchTimer = new Timer(liveSearchDelayMs, { ActionEvent e -> runSearch() } as ActionListener)
liveSearchTimer.setRepeats(false)

retractTimer = new Timer(retractDelayMs, { ActionEvent e -> fitPanelBounds() } as ActionListener)
retractTimer.setRepeats(false)

createSearchPanel()
createLinesOverlay()
startListeners()

return

/*
 ↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑ Main code ↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑
*/


/*
 ↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓ Lifecycle ↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓
*/

// Triggering the script with the panel already open CLOSES it (toggle).
//
// "Healthy panel" = the component exists by name AND the closer exists in the client property.
// Since the closer is registered BEFORE the listeners, that dual presence guarantees the
// listeners are tracked. A panel by name WITHOUT a closer = leftover from an execution that
// broke; in that case we purge and create a new one, instead of focusing a zombie.
boolean focusPanelAlreadyOnThisMap() {
    JPanel existingPanel = overlayHost.components.find { it.name == PANEL_NAME } as JPanel
    boolean hasCloseHandle = boundScrollPane.getClientProperty(CLOSE_HANDLE_KEY) != null

    if (existingPanel != null && hasCloseHandle) {
        // TOGGLE: re-triggering the shortcut while the panel is open CLOSES it (back to the original
        // behavior). The close handle captured the OPENING round's @Fields; this fresh run's are empty,
        // so we can't call closePanel() directly -- we call the stored closer. Closing is now the
        // re-trigger or the ✕ button; ESC is only for clearing the search field.
        Object closer = boundScrollPane.getClientProperty(CLOSE_HANDLE_KEY)
        if (closer != null) closer.call()
        return true
    }

    // either there is no panel, or there is a zombie without a closer: clear everything reachable and
    // let main go on creating a fresh, clean panel
    purgeSearchPanelArtifacts()
    return false
}

// The MapViewPane, when it is really there. Recognised by name so the script needs no
// import of a package that is not part of the scripting API; falls back to the scroll pane
// (the old, flicker-prone spot) if Freeplane ever changes the hierarchy.
Container resolveOverlayHost() {
    Container parent = boundScrollPane.getParent()
    if (parent != null && parent.getClass().getSimpleName() == "MapViewPane") return parent
    return boundScrollPane
}

// bounds of one of our components expressed in the SCROLL PANE's coordinates — what the
// viewport's reserved-area logic expects (it subtracts the viewport's own x/y)
Rectangle boundsInScrollPane(Component component) {
    Rectangle bounds = component.getBounds()
    if (overlayHost.is(boundScrollPane)) return bounds
    return SwingUtilities.convertRectangle(overlayHost, bounds, boundScrollPane)
}

// the viewport rectangle in the HOST's coordinates, so the panel can be pinned to its edge
Rectangle viewportBoundsInHost() {
    Rectangle bounds = boundScrollPane.getViewport().getBounds()
    if (overlayHost.is(boundScrollPane)) return bounds
    return SwingUtilities.convertRectangle(boundScrollPane, bounds, overlayHost)
}

// the whole scroll pane in the HOST's coordinates
Rectangle scrollPaneBoundsInHost() {
    if (overlayHost.is(boundScrollPane)) {
        return new Rectangle(0, 0, boundScrollPane.getWidth(), boundScrollPane.getHeight())
    }
    return boundScrollPane.getBounds()
}

// The area the overlay covers: the scroll pane MINUS the panel's column.
//
// ⚠️ Not cosmetic — this is what keeps a pan usable. A transparent component drags into every repaint
// of its region EVERY component that region touches, and the panel (HTML cells, see cellLabelCache) is
// the most expensive thing on the screen. Since a pan repaints the overlay on every mouse move, an
// overlay that covered the panel repainted the whole result list dozens of times per second.
// MEASURED on the 22k-node map with 286 results: covering the panel column, 734 ms per frame;
// starting past it, 108 ms. The lines lose nothing: they already start at the panel's right edge.
Rectangle overlayBoundsInHost() {
    Rectangle bounds = scrollPaneBoundsInHost()
    if (searchPanel == null) return bounds
    int panelRight = searchPanel.getX() + searchPanel.getWidth()
    int x = Math.max(bounds.@x, panelRight)
    int width = bounds.@x + bounds.@width - x
    return new Rectangle(x, bounds.@y, Math.max(0, width), bounds.@height)
}

Component findByName(Container container, String name) {
    for (Component component : container.components) {
        if (name == component.getName()) return component
        if (component instanceof Container) {
            Component found = findByName((Container) component, name)
            if (found != null) return found
        }
    }
    return null
}

// Cleanup that does NOT depend on this instance's @Fields (they're born empty on each execution).
// Two layers:
//  1. the previous round's closer -- it's a closure that captured THAT round's @Fields,
//     so it removes the listeners and the supplier by reference (the only way to kill an
//     anonymous ComponentListener whose creating instance has already died);
//  2. a defensive pass by name/client property, for the case of a zombie without a closer.
void purgeSearchPanelArtifacts() {
    Object previousCloser = boundScrollPane.getClientProperty(CLOSE_HANDLE_KEY)
    if (previousCloser != null) previousCloser.call()

    overlayHost.components
            .findAll { it.name == PANEL_NAME || it.name == OVERLAY_NAME }
            .each { overlayHost.remove(it) }
    // leftovers from a round that hung them on the old host (the scroll pane)
    boundScrollPane.components
            .findAll { it.name == PANEL_NAME || it.name == OVERLAY_NAME }
            .each { boundScrollPane.remove(it) }

    Object leftoverSupplier = boundScrollPane.getClientProperty(SUPPLIER_KEY)
    if (leftoverSupplier != null) {
        boundScrollPane.removeReservedAreaSupplier(leftoverSupplier)
        boundScrollPane.putClientProperty(SUPPLIER_KEY, null)
    }
    boundScrollPane.putClientProperty(CLOSE_HANDLE_KEY, null)

    overlayHost.revalidate()
    overlayHost.repaint()
}

// Closing restores the map (filter off; folding back but keeping the selected node's path open;
// minimized state fully back), centers the selected node, and focuses it so the ARROW KEYS navigate
// the map again. Every close path (ENTER, ✕, re-trigger toggle) does this.
void closePanel() {
    liveSearchTimer.stop()
    retractTimer.stop()
    if (resizeAnimationTimer != null) {
        resizeAnimationTimer.stop()
        resizeAnimationTimer = null
    }

    // captured BEFORE removeMapFilter (which reads the selection but does not change it)
    NodeModel selectedNode = currentSelectedNode()

    // closing removes the filter AND restores folding (keeping the selected node's path open) + the
    // minimized state (fully). Since a search always ends on a result, closing leaves you on it.
    removeMapFilter(true)

    boundMapView.removeComponentListener(mapViewListener)
    boundScrollPane.viewport.removeComponentListener(viewportListener)
    if (keyGuard != null) {
        KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(keyGuard)
        keyGuard = null
    }

    if (reservedAreaSupplier != null) {
        boundScrollPane.removeReservedAreaSupplier(reservedAreaSupplier)
        reservedAreaSupplier = null
    }

    if (linesOverlay != null) {
        overlayHost.remove(linesOverlay)
        linesOverlay = null
    }
    if (searchPanel != null) {
        overlayHost.remove(searchPanel)
        searchPanel = null
    }

    results.clear()
    lineData.clear()
    highlightRects.clear()
    itemHtmlCache = [:]
    cellLabelCache = [:]   // one label per result: let them go with the panel

    boundScrollPane.putClientProperty(CLOSE_HANDLE_KEY, null)
    boundScrollPane.putClientProperty(SUPPLIER_KEY, null)

    overlayHost.revalidate()
    overlayHost.repaint()

    // In invokeLater, NOT synchronously: removing the focused search field triggers its own focus
    // transfer that runs AFTER this method and would override a synchronous request. Center the node,
    // then focus the SELECTED NODE'S view -- focusing the MapView itself does NOT let the arrow keys
    // navigate the map; the arrow bindings live on the node's MainView, which is what a normal
    // selection focuses (📖 MapView.java:2747, NodeView.java:1872 -> mainView.requestFocusInWindow()).
    SwingUtilities.invokeLater {
        if (selectedNode != null && isNodeInMap(selectedNode)) {
            def selection = boundMapView.getMapSelection()
            if (selection != null) selection.scrollNodeToCenter(selectedNode)
            NodeView nodeView = boundMapView.getNodeView(selectedNode)
            if (nodeView != null) nodeView.requestFocusInWindow()
            else boundMapView.requestFocusInWindow()
        } else {
            boundMapView.requestFocusInWindow()
        }
    }
}

void startListeners() {
    // direct refresh, WITHOUT debounce: Timer.restart() on every event never fires during
    // a continuous pan (only when it pauses) and the lines looked frozen. The per-event
    // recompute is cheap enough even with hundreds of results — measured by the user.
    mapViewListener = new ComponentAdapter() {
        @Override
        void componentMoved(ComponentEvent e) { refreshLines() }

        @Override
        void componentResized(ComponentEvent e) { refreshLines() }
    }
    boundMapView.addComponentListener(mapViewListener)

    viewportListener = new ComponentAdapter() {
        @Override
        void componentResized(ComponentEvent e) { fitPanelBounds() }
    }
    boundScrollPane.viewport.addComponentListener(viewportListener)

    installKeyGuard()
}

// Applying the filter / navigating a result STEALS keyboard focus to the map for a transient window
// (verified: MainView appears in the focus-owner sequence, twice, before it returns to the field). A
// character typed in that window reaches the map's DefaultNodeKeyListener.keyTyped -> startEditing,
// which -- with key_type_action = ADD_CHILD in this profile -- CREATES A CHILD NODE mid-typing. So a
// global guard: while the field has search text, any KEY_TYPED aimed OUTSIDE our panel is consumed and
// its character is typed into the field instead. Only KEY_TYPED (character input) is guarded -- real
// shortcuts are KEY_PRESSED (with modifiers) and pass through untouched, so the toggle etc. still work.
void installKeyGuard() {
    keyGuard = { KeyEvent e ->
        if (e.getID() != KeyEvent.KEY_TYPED) return false
        if (searchPanel == null || searchField == null) return false
        // The map view can be replaced under the panel (map closed/reloaded) without closePanel ever
        // running. The orphan guard then kept swallowing EVERY typed character into a field nobody
        // could see -- typing in nodes was dead until restart. A panel that left the window retires
        // its own guard; one that is merely hidden (another tab) just stands down.
        if (!searchPanel.isDisplayable()) {
            KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(keyGuard)
            keyGuard = null
            return false
        }
        if (!searchPanel.isShowing()) return false
        if (searchField.getText().trim().isEmpty()) return false   // only in the "focus glued" regime
        if ((e.getModifiersEx() & (KeyEvent.CTRL_DOWN_MASK | KeyEvent.ALT_DOWN_MASK | KeyEvent.META_DOWN_MASK)) != 0) return false
        Component src = e.getComponent()
        if (src != null && SwingUtilities.isDescendingFrom(src, searchPanel)) return false   // already ours

        char c = e.getKeyChar()
        if (c != KeyEvent.CHAR_UNDEFINED && !Character.isISOControl(c)) {
            searchField.requestFocusInWindow()
            searchField.replaceSelection(String.valueOf(c))   // land the character in the field, not the map
        }
        return true   // consume: the map's keyTyped (ADD_CHILD / edit) never runs
    } as KeyEventDispatcher
    KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(keyGuard)
}

/*
 ↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑ Lifecycle ↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑
*/


/*
 ↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓ Panel ↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓
*/

void createSearchPanel() {
    searchPanel = transparentPanel(new BorderLayout())
    searchPanel.setName(PANEL_NAME)
    // OPAQUE, filled with the map's own background so it looks the same as when the map showed
    // through it. ⚠️ This is a PERFORMANCE decision, not a cosmetic one: a non-opaque component makes
    // every repaint of itself climb to the nearest opaque ancestor, which here is the MapViewPane --
    // so scrolling the result list, or moving the selection, repainted the WHOLE MAP underneath.
    // Being opaque stops that climb at the panel. The descendants may stay transparent: their
    // repaints now stop here. (Measured before/after in the same session; see cellLabelCache.)
    searchPanel.setOpaque(true)
    searchPanel.setBackground(mapBackground())
    // the border goes into the panel's insets, so fittedHeight() already accounts for it on its own
    // (getPreferredSize includes insets).
    searchPanel.setBorder(BorderFactory.createLineBorder(panelBorderColor(), panelBorderThickness))

    JPanel header = transparentPanel(new BorderLayout())
    header.add(createTitleBar(), BorderLayout.NORTH)
    header.add(createSearchBox(), BorderLayout.CENTER)

    searchPanel.add(header, BorderLayout.NORTH)
    searchPanel.add(createResultsArea(), BorderLayout.CENTER)

    // ESC now CLEARS the search (text + filter + folding/minimize restore), keeping the panel open.
    // Closing is the re-trigger (toggle) or the ✕ button. Applies to focus on ANY descendant --
    // hence WHEN_ANCESTOR_OF_FOCUSED_COMPONENT on the panel, not WHEN_FOCUSED on the field.
    bindKey(searchPanel, JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT,
            KeyEvent.VK_ESCAPE, "clearSearchField", { clearSearch() })

    searchPanel.setBounds(viewportBoundsInHost().x as int, viewportBoundsInHost().y as int, retractedWidth(), fittedHeight(retractedWidth()))

    // no constraint, ON PURPOSE: the MapViewPane's layout only lays out constrained
    // children, so ours keeps the bounds we set by hand — the very contract the Map
    // Overview uses. (On the scroll-pane fallback the layout ignores it just as well.)
    overlayHost.add(searchPanel)
    // add() puts the component BEHIND its siblings; z-order 0 = painted last = in front
    overlayHost.setComponentZOrder(searchPanel, 0)

    reservedAreaSupplier = { ->
        searchPanel != null && searchPanel.isVisible() ? boundsInScrollPane(searchPanel) : MapViewScrollPane.EMPTY_RECTANGLE
    } as MapViewScrollPane.ViewportReservedAreaSupplier
    boundScrollPane.addViewportReservedAreaSupplier(reservedAreaSupplier)
    boundScrollPane.putClientProperty(SUPPLIER_KEY, reservedAreaSupplier)

    hoverListener = new MouseAdapter() {
        @Override
        void mouseEntered(MouseEvent e) {
            mouseOverPanel = true
            retractTimer.stop()
            fitPanelBounds()
        }

        @Override
        void mouseExited(MouseEvent e) {
            mouseOverPanel = false
            retractTimer.restart()
        }
    }
    addHoverListenerRecursively(searchPanel)

    overlayHost.revalidate()
    overlayHost.repaint()
    searchField.requestFocusInWindow()
}

JPanel createTitleBar() {
    Color barForeground = barTextColor()

    JPanel titleBar = new JPanel(new BorderLayout())
    titleBar.setOpaque(true)
    titleBar.setBackground(barColor)
    titleBar.setPreferredSize(new Dimension(0, titleBarHeight))

    JLabel title = new JLabel(" " + titleBarText)
    title.setFont(new Font(panelTextFontName, Font.BOLD, panelTextFontSize - 2))
    title.setForeground(barForeground)

    wideButton = createBarButton(wideOffSymbol, barForeground, wideTooltip(), { toggleWideMode() })

    JButton closeButton = createBarButton(closeButtonSymbol, barForeground, "Close the panel", { closePanel() })
    closeButton.addMouseListener(new MouseAdapter() {
        @Override
        void mouseEntered(MouseEvent e) { closeButton.setForeground(Color.RED) }

        @Override
        void mouseExited(MouseEvent e) { closeButton.setForeground(barForeground) }
    })

    JPanel barButtons = transparentPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0))
    barButtons.add(wideButton)
    barButtons.add(closeButton)

    titleBar.add(title, BorderLayout.CENTER)
    titleBar.add(barButtons, BorderLayout.EAST)
    return titleBar
}

JButton createBarButton(String symbol, Color barForeground, String tooltip, Closure action) {
    JButton button = new JButton(symbol)
    // explicit font: the L&F default here is Tahoma 22px, and the glyph would not fit
    button.setFont(new Font(panelTextFontName, Font.BOLD, panelTextFontSize - 2))
    button.setForeground(barForeground)
    button.setToolTipText(tooltip)
    button.setPreferredSize(new Dimension(titleBarHeight, titleBarHeight))
    button.setOpaque(false)
    button.setContentAreaFilled(false)
    button.setBorderPainted(false)
    button.setFocusPainted(false)
    // non-focusable so clicking » / ✕ never pulls focus off the search field (the focus-glued rule)
    button.setFocusable(false)
    // without this the glyph becomes "...": the L&F default margin ([2,14,2,14]) leaves NEGATIVE
    // usable width on a narrow button, and setBorderPainted(false) does not touch the insets.
    button.setMargin(new Insets(0, 0, 0, 0))
    // hover feedback: background one step lighter (the white foreground has nowhere to
    // lighten). contentAreaFilled stays false ALWAYS -- with true the L&F would paint its
    // themed body over our background; opaque(true) alone paints the flat color.
    Color hoverBackground = barHoverColor()
    button.addMouseListener(new MouseAdapter() {
        @Override
        void mouseEntered(MouseEvent e) {
            button.setOpaque(true)
            button.setBackground(hoverBackground)
            button.repaint()
        }

        @Override
        void mouseExited(MouseEvent e) {
            button.setOpaque(false)
            button.repaint()
        }
    })
    button.addActionListener({ ActionEvent e -> action.call() } as ActionListener)
    return button
}

String wideTooltip() {
    return wideMode ? "Restore the normal width" : "Expand to " + wideWidthPercent + "% of the map and pin"
}

// while on, the width ignores hover and focus -- fitPanelBounds() consults wideMode first.
//
// ⚠️ Do NOT extract this into a set*(arg) method: a method named setWideMode(x) IS the setter
// of the wideMode property in Groovy, so "setWideMode(true)" becomes the field write
// "wideMode = true" and the method BODY is ignored -- the field changes, but the resize and the
// button text never run, without throwing an exception. It cost a whole investigation. Keep it inline.
void toggleWideMode() {
    wideMode = !wideMode
    wideButton.setText(wideMode ? wideOnSymbol : wideOffSymbol)
    wideButton.setToolTipText(wideTooltip())
    fitPanelBounds()

    // the free area changed: bring the selected node back to its center. Not when the node is off
    // screen (the user panned away on purpose), nor when there is no search and nothing gets covered.
    NodeModel selectedNode = currentSelectedNode()
    Rectangle nodeBounds = nodeBoundsInViewport(selectedNode)
    if (nodeBounds == null) return
    Dimension viewportSize = boundScrollPane.getViewport().getExtentSize()
    if (!nodeBounds.intersects(new Rectangle(0, 0, viewportSize.@width, viewportSize.@height))) return
    int width = wideMode ? wideWidth() : expandedWidth()
    boolean covered = nodeBounds.intersects(new Rectangle(0, 0, width, fittedHeight(width)))
    if (results.size() > 0 || covered) centerBesidePanel(selectedNode)
}

Color mapBackground() {
    return boundMapView.getBackground() ?: Color.WHITE
}

Color barTextColor() {
    return UITools.getTextColorForBackground(barColor)
}

Color panelBorderColor() {
    Color base = UITools.getTextColorForBackground(mapBackground())
    return new Color(base.getRed(), base.getGreen(), base.getBlue(), panelBorderOpacity)
}

// linear blend base→tint; ratio 0 = base, 1 = tint
Color blendColors(Color base, Color tint, float ratio) {
    return new Color(
            (int) (base.getRed() + (tint.getRed() - base.getRed()) * ratio),
            (int) (base.getGreen() + (tint.getGreen() - base.getGreen()) * ratio),
            (int) (base.getBlue() + (tint.getBlue() - base.getBlue()) * ratio))
}

// bar hover: one step toward the text color (lightens a dark bar, darkens a light bar).
// 0.18 starting from #505050 gives ~#6f6f6f -- still short of the forbidden band
// #767676-#a0a0a0 where white text loses contrast (see the barColor warning).
Color barHoverColor() {
    return blendColors(barColor, barTextColor(), 0.18f)
}

JPanel createSearchBox() {
    searchField = new JTextField() {
        // placeholder painted by hand (Swing has no native one). Appears whenever the field is
        // empty -- even when focused: the field gains focus right at opening, and hiding it on focus
        // would mean no one ever sees it. Disappears on the first keystroke (the repaint comes from the document).
        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g)
            if (getText().isEmpty()) {
                Graphics2D g2 = (Graphics2D) g.create()
                try {
                    g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                    g2.setFont(getFont().deriveFont(Font.ITALIC))
                    g2.setColor(blendColors(getForeground(), getBackground(), 0.55f))
                    g2.drawString(searchFieldPlaceholder, getInsets().left,
                            getInsets().top + g2.getFontMetrics().getAscent())
                } finally {
                    g2.dispose()
                }
            }
        }
    }
    // it's by this name that a fresh execution finds the field again to return focus
    searchField.setName(SEARCH_FIELD_NAME)
    searchField.setFont(itemFont())
    searchFieldDefaultBackground = searchField.getBackground()
    // inner padding: without this the text (and the placeholder) stick to the L&F border
    searchField.setBorder(BorderFactory.createCompoundBorder(
            searchField.getBorder(), BorderFactory.createEmptyBorder(2, 6, 2, 6)))

    searchField.getDocument().addDocumentListener(new DocumentListener() {
        @Override
        void insertUpdate(DocumentEvent e) { liveSearchTimer.restart() }

        @Override
        void removeUpdate(DocumentEvent e) { liveSearchTimer.restart() }

        @Override
        void changedUpdate(DocumentEvent e) { liveSearchTimer.restart() }
    })

    searchField.addFocusListener(new FocusAdapter() {
        @Override
        void focusGained(FocusEvent e) { fitPanelBounds() }

        @Override
        void focusLost(FocusEvent e) {
            // PARADIGM: while the panel is open with text in the field, focus stays glued to it.
            // Applying the filter and navigating to a result both steal focus to the map -- pull it
            // back (invokeLater, so it runs AFTER the steal). With an EMPTY field, normal behavior:
            // let it retract and let focus leave.
            if (searchField != null && !searchField.getText().trim().isEmpty()) {
                SwingUtilities.invokeLater {
                    if (searchPanel != null && searchField != null
                            && !searchField.getText().trim().isEmpty() && !searchField.isFocusOwner()) {
                        searchField.requestFocusInWindow()
                    }
                }
            } else {
                retractTimer.restart()
            }
        }
    })

    // the arrows walk through the results AND navigate the map to each (selectResultAt centers it).
    // ENTER CLOSES the panel -- you are already on the selected result (auto-selected or arrowed to),
    // so ENTER = "commit and leave here". They live on the search field (not the list) because that's
    // where focus stays -- the list is setFocusable(false) and focus is glued here.
    bindKey(searchField, KeyEvent.VK_DOWN, "nextResult", { moveResultSelection(1) })
    bindKey(searchField, KeyEvent.VK_UP, "previousResult", { moveResultSelection(-1) })
    bindKey(searchField, KeyEvent.VK_ENTER, "closeOnEnter", { closePanel() })
    // Home/End jump to the first/last result. Accepted trade-off: they stop moving the
    // caret inside the query text (the left/right arrows still do that).
    bindKey(searchField, KeyEvent.VK_HOME, "firstResult", { selectResultAt(0) })
    bindKey(searchField, KeyEvent.VK_END, "lastResult", { selectResultAt(results.size() - 1) })

    // paints its own background: with contentAreaFilled off some look and feels (FlatLaf) fill an
    // opaque button with the PARENT's color, and the white glyph disappeared on a light map
    JButton clearButton = new JButton(clearButtonSymbol) {
        @Override
        protected void paintComponent(Graphics g) {
            g.setColor(getBackground())
            g.fillRect(0, 0, getWidth(), getHeight())
            super.paintComponent(g)
        }
    }
    clearButton.setToolTipText("Clear the search")
    // without an explicit font the button inherits the L&F's (Tahoma 22px here, scaled by FP) and
    // the glyph does not fit in the 30px -> becomes "..."
    clearButton.setFont(itemFont())
    clearButton.setPreferredSize(new Dimension(widthOfTheClearButton, 1))
    // same visual language as the title bar (flat in the bar color), in place of the
    // black-on-white with etched relief, which clashed with the flat » and ✕ buttons.
    // EMPTY border instead of setBorderPainted(false): hiding the border keeps its insets
    // and the glyph would become "..." (same trap as in createBarButton).
    clearButton.setForeground(barTextColor())
    clearButton.setBackground(barColor)
    clearButton.setContentAreaFilled(false)
    clearButton.setOpaque(false)
    clearButton.setBorder(BorderFactory.createEmptyBorder())
    clearButton.setFocusPainted(false)
    clearButton.setFocusable(false)   // never pull focus off the search field
    Color clearHoverBackground = barHoverColor()
    clearButton.addMouseListener(new MouseAdapter() {
        @Override
        void mouseEntered(MouseEvent e) { clearButton.setBackground(clearHoverBackground) }

        @Override
        void mouseExited(MouseEvent e) { clearButton.setBackground(barColor) }
    })
    clearButton.addActionListener({ ActionEvent e -> clearSearch() } as ActionListener)

    JPanel searchBox = transparentPanel(new BorderLayout())
    searchBox.add(searchField, BorderLayout.CENTER)
    searchBox.add(clearButton, BorderLayout.EAST)
    return searchBox
}

JPanel createResultsArea() {
    // the default getPreferredScrollableViewportSize uses visibleRowCount (8) × cell height,
    // not the list's real total. By returning the preferredSize (all cells), the panel
    // fits the whole list -- capped by the viewport in fittedHeight. Verified: without
    // this, the panel clipped results with room to spare. (Cells today have a FIXED
    // size -- see fixedCellHeightPx -- so the preferredSize is n×height, without measuring a cell.)
    resultsList = new JList<NodeModel>(results) {
        @Override
        Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize()
        }
    }
    resultsList.setFont(itemFont())
    resultsList.setOpaque(false)
    resultsList.setCellRenderer(createResultRenderer())
    // focus stays always on the search field: this way the arrows reach it while typing,
    // and the list needs no bindings of its own competing with its native ones.
    resultsList.setFocusable(false)

    // BEFORE this was in a ListSelectionListener, which made ANY selection navigate --
    // including the arrows'. Navigating is a decision of the click and of ENTER, not of the selection.
    resultsList.addMouseListener(new MouseAdapter() {
        @Override
        void mouseClicked(MouseEvent e) {
            if (!SwingUtilities.isLeftMouseButton(e)) return
            int index = resultsList.locationToIndex(e.getPoint())
            if (index < 0 || index >= results.size()) return
            Rectangle cell = resultsList.getCellBounds(index, index)
            if (cell == null || !cell.contains(e.getPoint())) return

            resultsList.setSelectedIndex(index)
            selectAndCenter(results.getElementAt(index))
        }
    })

    configureDragAndDrop()

    // hover on a result -> highlights its line. Only tracks the index and repaints the overlay;
    // does not navigate nor select. mouseExited (the list has no children) resets it on leaving.
    resultsList.addMouseMotionListener(new MouseMotionAdapter() {
        @Override
        void mouseMoved(MouseEvent e) { updateHoveredResult(cellIndexAt(e.getPoint())) }
        @Override
        void mouseDragged(MouseEvent e) { updateHoveredResult(cellIndexAt(e.getPoint())) }
    })
    resultsList.addMouseListener(new MouseAdapter() {
        @Override
        void mouseExited(MouseEvent e) { updateHoveredResult(-1) }
    })
    // without hover, the active line follows the SELECTION (arrows, click). This listener only repaints the
    // overlay -- it does not navigate (it was for navigating that the old ListSelectionListener was removed).
    resultsList.addListSelectionListener({ if (linesOverlay != null) linesOverlay.repaint() } as ListSelectionListener)

    resultsScrollPane = new JScrollPane(resultsList)
    resultsScrollPane.setOpaque(false)
    resultsScrollPane.getViewport().setOpaque(false)
    resultsScrollPane.setBorder(BorderFactory.createEmptyBorder())
    resultsScrollPane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED)
    resultsScrollPane.getViewport().addChangeListener({ ChangeEvent e -> refreshLines() } as ChangeListener)

    statusLabel = new JLabel(" ")
    statusLabel.setHorizontalAlignment(SwingConstants.CENTER)
    statusLabel.setFont(itemFont())
    statusLabel.setOpaque(true)
    statusLabel.setBackground(barColor)
    statusLabel.setForeground(barTextColor())

    JPanel resultsArea = transparentPanel(new BorderLayout())
    resultsArea.add(resultsScrollPane, BorderLayout.CENTER)
    resultsArea.add(statusLabel, BorderLayout.SOUTH)
    return resultsArea
}

// DnD in both directions. It all lives on resultsList, which is recreated on each opening and removed
// together with the panel in closePanel -> the DragGestureRecognizer and the DropTarget die with the
// list (both form a cycle with it alone), without leaking to MapView/scrollPane. That's why it needs
// no explicit cleanup, unlike the listeners tracked by CLOSE_HANDLE.
void configureDragAndDrop() {
    DragSource dragSource = DragSource.getDefaultDragSource()

    // PANEL -> MAP: dragging a result produces the canonical clipboard transferable, which
    // the map receives on drop just like an internal drag (moves/copies the node at the drop spot).
    dragSource.createDefaultDragGestureRecognizer(resultsList, dragDropAction, { DragGestureEvent dge ->
        NodeModel node = nodeAtPoint(dge.getDragOrigin())
        if (node == null || !isNodeInMap(node)) return   // a dead result does not drag

        // copy(Collection) returns MindMapNodesSelection directly -> avoids UtilityPanels'
        // IMapSelection stub. setDropAction matches the gesture (move vs copy).
        def transferable = MapClipboardController.getController().copy([node])
        // ⚠️ CRUCIAL: copy() does NOT attach the live nodes, so the Collection flavor is missing
        // (mindMapNodeObjectsFlavor). Without it the map does not enter the isLocalNodeMove branch
        // (MNodeDropListener) and falls into paste = COPIES instead of moving; and our own
        // drop-handler (which reads that flavor) finds nothing in list->list. setNodeObjects
        // with selectionContainsSingleNodes=false exposes precisely the flavor both check.
        transferable.setNodeObjects([node], false)
        transferable.setDropAction(dragDropAction)

        Cursor cursor = dragDropAction == DnDConstants.ACTION_COPY ? DragSource.DefaultCopyDrop : DragSource.DefaultMoveDrop
        dragSource.startDrag(dge, cursor, transferable, new DragSourceAdapter() {})
    } as DragGestureListener)

    // MAP -> PANEL: dropping a map node onto a result reparents the node as its child.
    new DropTarget(resultsList, DnDConstants.ACTION_COPY_OR_MOVE, new DropTargetAdapter() {
        @Override
        void dragOver(DropTargetDragEvent dtde) {
            resultsList.putClientProperty("dropTargetIndex", cellIndexAt(dtde.getLocation()))
            resultsList.repaint()
        }

        @Override
        void dragExit(DropTargetEvent dte) {
            resultsList.putClientProperty("dropTargetIndex", -1)
            resultsList.repaint()
        }

        @Override
        void drop(DropTargetDropEvent dtde) {
            resultsList.putClientProperty("dropTargetIndex", -1)
            resultsList.repaint()

            NodeModel target = nodeAtPoint(dtde.getLocation())
            // the map delivers the dragged nodes in the Collection flavor (live nodes)
            DataFlavor nodesFlavor = new DataFlavor("application/freeplane-nodes; class=java.util.Collection", "application/freeplane-nodes")
            // dead target rejected: reparenting into a deleted subtree would lose the node
            if (target == null || !isNodeInMap(target) || !dtde.isDataFlavorSupported(nodesFlavor)) {
                dtde.rejectDrop()
                return
            }

            try {
                dtde.acceptDrop(DnDConstants.ACTION_COPY_OR_MOVE)
                Object data = dtde.getTransferable().getTransferData(nodesFlavor)

                List<NodeModel> dragged = []
                if (data instanceof Collection) {
                    data.each { if (it instanceof NodeModel) dragged.add((NodeModel) it) }
                }

                // dropping onto the node itself (or nothing) does not move -- avoids a trivial/invalid reparent
                if (dragged.isEmpty() || dragged.contains(target)) {
                    dtde.dropComplete(true)
                    return
                }

                MMapController mapController = (MMapController) Controller.getCurrentModeController().getMapController()
                mapController.moveNodes(dragged, target, InsertionRelation.AS_CHILD)
                dtde.dropComplete(true)
            } catch (Exception e) {
                e.printStackTrace()
                dtde.dropComplete(false)
            }
        }
    })
}

// index of the cell EXACTLY under the point (locationToIndex alone clamps to the nearest,
// so dropping below the last row would return the last -- here it requires containing the point).
int cellIndexAt(Point point) {
    int index = resultsList.locationToIndex(point)
    if (index < 0 || index >= results.size()) return -1
    Rectangle cell = resultsList.getCellBounds(index, index)
    return (cell != null && cell.contains(point)) ? index : -1
}

NodeModel nodeAtPoint(Point point) {
    int index = cellIndexAt(point)
    return index < 0 ? null : results.getElementAt(index)
}

void updateHoveredResult(int index) {
    if (index == hoveredResultIndex) return
    hoveredResultIndex = index
    if (linesOverlay != null) linesOverlay.repaint()
}

// index of the line to emphasize: hover wins; without hover, the selection. -1 = nothing (all normal).
int activeLineIndex() {
    if (hoveredResultIndex >= 0) return hoveredResultIndex
    return resultsList != null ? resultsList.getSelectedIndex() : -1
}

void bindKey(JComponent component, int keyCode, String actionName, Closure action) {
    bindKey(component, JComponent.WHEN_FOCUSED, keyCode, actionName, action)
}

void bindKey(JComponent component, int condition, int keyCode, String actionName, Closure action) {
    component.getInputMap(condition).put(KeyStroke.getKeyStroke(keyCode, 0), actionName)
    component.getActionMap().put(actionName, new AbstractAction() {
        @Override
        void actionPerformed(ActionEvent e) { action.call() }
    })
}

// walks through the results, navigating the map to each (see selectResultAt). Wraps around at both
// ends, find-bar style: Down on the last result goes back to the first.
void moveResultSelection(int delta) {
    int size = results.size()
    if (size == 0) return

    int current = resultsList.getSelectedIndex()
    int next = current < 0 ? (delta > 0 ? 0 : size - 1)
                           : (current + delta + size) % size
    selectResultAt(next)
}

// selects a result by index (clamped), scrolls the list to it, and NAVIGATES the map to it.
// Arrows/Home/End change the map selection live (you always want to land on a result).
//
// selectAndCenter steals focus to the map (selectAsTheOnlyOneSelected -> requestFocusInWindow). We
// take it back SYNCHRONOUSLY here -- a LAST requestFocusInWindow on the field, in the same batch,
// supersedes the map's request so the map NEVER actually gets focus. Without this there was a one-
// EDT-cycle window (the focusLost re-grab runs in invokeLater) in which a keystroke reached the map
// and created/edited a node mid-typing. The focusLost handler stays as a backup.
void selectResultAt(int index) {
    int size = results.size()
    if (size == 0) return

    int clamped = Math.max(0, Math.min(size - 1, index))
    resultsList.setSelectedIndex(clamped)
    resultsList.ensureIndexIsVisible(clamped)
    selectAndCenter(results.getElementAt(clamped))
    if (searchField != null) searchField.requestFocusInWindow()
}

// which result the finished search lands on: the one CLOSEST to nearestReferenceNode (where the user
// was when this typing session started), or 0 when the feature is off / there is no usable reference.
// Ties keep document order, so with everything equidistant the behaviour is the old "first result".
int indexOfResultToAutoSelect(List<NodeModel> found) {
    if (!selectNearestResultFirst || nearestReferenceNode == null) return 0
    // the reference may have been deleted with the panel open; walking up a detached node would
    // measure against a subtree that is no longer in the map
    if (!isNodeInMap(nearestReferenceNode)) return 0

    // the reference's own path to the root, ONCE: node -> how many steps up from the reference it is.
    // Any other node's first hit in here is their lowest common ancestor, so
    //   distance = steps up from the result + steps up from the reference to that same ancestor.
    // Identity map because NodeModel does not override equals (and two nodes can share a text).
    Map<NodeModel, Integer> stepsUpFromReference = new IdentityHashMap<NodeModel, Integer>()
    int up = 0
    for (NodeModel n = nearestReferenceNode; n != null; n = n.getParentNode()) stepsUpFromReference.put(n, up++)

    int bestIndex = 0
    int bestDistance = Integer.MAX_VALUE
    for (int i = 0; i < found.size(); i++) {
        int distance = treeDistanceTo(found.get(i), stepsUpFromReference)
        if (distance < bestDistance) {
            bestDistance = distance
            bestIndex = i
            if (distance == 0) break   // the reference IS a result: nothing can beat it
        }
    }
    return bestIndex
}

// -1 would mean "no common ancestor", which cannot happen inside one map; MAX_VALUE keeps the
// caller's comparison honest if it ever does (another map's node smuggled into the list).
int treeDistanceTo(NodeModel node, Map<NodeModel, Integer> stepsUpFromReference) {
    int down = 0
    for (NodeModel n = node; n != null; n = n.getParentNode()) {
        Integer fromReference = stepsUpFromReference.get(n)
        if (fromReference != null) return down + fromReference.intValue()
        down++
    }
    return Integer.MAX_VALUE
}

// selectAsTheOnlyOneSelected only scrolls until the node is VISIBLE (MapView.java:2748 ->
// mapScroller.scrollNodeToVisible), which usually leaves it stuck to an edge.
void selectAndCenter(NodeModel node) {
    // the node may have died with the panel open (delete, undo of insert) -- navigating to
    // an orphan blows up inside the MapView. Activation is the single checkpoint.
    if (!isNodeInMap(node)) {
        pruneDeadResults()
        return
    }
    def selection = boundMapView.getMapSelection()
    selection.selectAsTheOnlyOneSelected(node)
    centerBesidePanel(node)
}

// Centers the node in the area the panel leaves FREE, not in the whole viewport.
//
// The reserved area registered for the panel does not help here: scrollNodeToCenter asks for a
// rectangle as big as the viewport, and MapViewPort.scrollRectToVisible ignores the reserved areas
// for a rectangle that large. So with the panel pinned at 50% half of the node ended up behind it.
//
// scrollNodeToCenter still goes first: it replaces the pending "scroll to visible" of the selection
// and arms the slow scrolling when that preference is on. The second request is of the same kind (a
// viewport-sized rectangle), so it simply retargets a slow scroll that has not started yet.
void centerBesidePanel(NodeModel node) {
    // ⚠️ Layout FIRST. Selecting a node invalidates the map, and on an invalid map scrollNodeToCenter is
    // only remembered: it would run after this method and undo the shift below.
    if (!boundMapView.isValid()) boundScrollPane.validate()
    boundMapView.getMapSelection().scrollNodeToCenter(node)

    NodeView nodeView = boundMapView.getNodeView(node)
    if (nodeView == null) return
    Dimension viewportSize = boundScrollPane.getViewport().getExtentSize()
    int viewportWidth = viewportSize.@width, viewportHeight = viewportSize.@height
    int covered = wideMode ? wideWidth() : expandedWidth()
    int free = viewportWidth - covered
    int nodeWidth = nodeView.getContent().getWidth()
    int nodeHeight = nodeView.getContent().getHeight()

    // a node wider than the free area starts right after the panel, so its beginning is readable
    int margin = 10
    int left = covered + Math.max(margin, (int) ((free - nodeWidth) / 2))
    int top = (int) ((viewportHeight - nodeHeight) / 2)

    Point location = boundMapView.getNodeContentLocation(nodeView)
    boundMapView.scrollRectToVisible(new Rectangle(location.@x - left, location.@y - top, viewportWidth, viewportHeight))
}

// the node's box in the viewport's coordinates, or null when it has no view
Rectangle nodeBoundsInViewport(NodeModel node) {
    NodeView nodeView = node == null ? null : boundMapView.getNodeView(node)
    if (nodeView == null) return null
    Component content = nodeView.getContent()
    return SwingUtilities.convertRectangle(content, new Rectangle(0, 0, content.getWidth(), content.getHeight()),
            boundScrollPane.getViewport())
}

// "alive" = walking up via getParentNode() reaches the MAP's root (not the view's: a node outside
// the jump-in is still alive). Delete nulls the parent of the removed node (NodeModel.java:508-513),
// so the top of a deleted subtree has a null parent without being the root. (isAttached()
// would answer directly, but it's package-private -- NodeModel.java:633.)
boolean isNodeInMap(NodeModel node) {
    NodeModel top = node
    while (top.getParentNode() != null) top = top.getParentNode()
    return top.is(boundMapView.getMap().getRootNode())
}

// No map listener, ON PURPOSE: a listener on the MapController would outlive the
// TAB closing (closePanel does not run in that case) and would leak. Instead, activating
// a dead result prunes ALL the dead ones at once. A ghost cell is inert until then:
// its line already disappears on its own (addLineData requires the view root in pathToRoot), and the
// renderer only reads caches. Accepted price: the per-index colors shift after the prune.
void pruneDeadResults() {
    for (int i = results.size() - 1; i >= 0; i--) {
        if (!isNodeInMap(results.getElementAt(i))) results.remove(i)
    }
    statusLabel.setText(results.size() + " results. Stale nodes removed.")
    fitPanelBounds()
    refreshLines()
}

// ⚠️ Deliberately NOT the usual "one shared component" renderer -- see cellLabelCache for the
// measurement. Everything that varies per cell (colors, border) is cheap to change; the TEXT is not,
// so each result keeps its own label and its own parsed HTML view.
ListCellRenderer<NodeModel> createResultRenderer() {
    return new ListCellRenderer<NodeModel>() {
        @Override
        Component getListCellRendererComponent(JList<? extends NodeModel> list, NodeModel node, int index, boolean isSelected, boolean cellHasFocus) {
            if (node == null) return new JLabel()

            JLabel label = cellLabelCache.get(node)
            if (label == null) {
                label = new JLabel()
                label.setUI(cellLabelUi())   // keeps the parsed HTML alive across repaints -- see cellLabelUi
                label.setFont(itemFont())
                label.setOpaque(true)
                // cells have a FIXED height of 2 lines (see fixedCellHeightPx); a 1-line
                // result (rare) aligns to the top instead of floating centered in the cell
                label.setVerticalAlignment(SwingConstants.TOP)
                label.setComponentOrientation(list.getComponentOrientation())
                // ready since the search; the fallback only covers a repaint between cache swaps
                String html = itemHtmlCache.get(node)
                label.setText(html != null ? html : resultItemHtml(node, currentTerms, new HashMap<NodeModel, String>()))
                cellLabelCache.put(node, label)
            }

            // the fallbacks must AGREE: independent fixed white/black defaults gave
            // black over a dark background (node with a defined bg and no text color) and vice versa.
            // a node without a bg appears over the map -- that's the color the text must be legible against.
            Color backgroundColor = NodeStyleController.getController().getBackgroundColor(node, StyleOption.FOR_UNSELECTED_NODE)
                    ?: mapBackground()
            Color fontColor = NodeStyleController.getController().getColor(node, StyleOption.FOR_UNSELECTED_NODE)
                    ?: UITools.getTextColorForBackground(backgroundColor)
            label.setBackground(backgroundColor)
            // ⚠️ "foreground" is one of the properties BasicLabelUI listens to, so a CHANGED value
            // rebuilds the HTML view (~15 ms). Setting the same Color again is free (firePropertyChange
            // drops equal values), which is the normal case; only the cell whose selection state just
            // flipped pays it, once.
            label.setForeground(fontColor)

            if (isSelected) {
                // integrated selection: tints the cell background with the color of the result's OWN
                // connection line, instead of the L&F blue, which fought with the colored frame and
                // with the node's background. The text becomes legible again against the tinted background.
                Color tinted = blendColors(backgroundColor, colorForIndex(index), 0.35f)
                label.setBackground(tinted)
                label.setForeground(UITools.getTextColorForBackground(tinted))
            }

            // cell under the cursor during a drop coming from the map (see configureDragAndDrop)
            Object dropIndex = list.getClientProperty("dropTargetIndex")
            if (dropIndex instanceof Integer && ((Integer) dropIndex) == index) {
                label.setBackground(dropHighlightColor)
                label.setForeground(UITools.getTextColorForBackground(dropHighlightColor))
            }

            Color frame = colorForIndex(index)
            def border = cellBorderCache.get(frame)
            if (border == null) {
                border = BorderFactory.createMatteBorder(2, 8, 2, 8, frame)
                cellBorderCache.put(frame, border)
            }
            label.setBorder(border)
            return label
        }
    }
}

@CompileStatic
String escapedPlainTextOf(NodeModel node) {
    return HtmlUtils.toXMLEscapedText(HtmlUtils.htmlToPlain(node.getText() ?: ""))
}

// The item shows the CHAIN that satisfied the search, Jumper-style:
//
//     aaa  »»  ccc          (»» = ccc is 2 levels below aaa)
//
// The chain includes the result node and every ancestor that contributes a term the node
// does not have directly. The arrows between two shown = the depth difference between them.
//
// breadcrumbs: the caller's cache for one search, see breadcrumbTextOf
@CompileStatic
String resultItemHtml(NodeModel node, String[] terms, Map<NodeModel, String> breadcrumbs) {
    // line 1: the chain that matched (Jumper-style). line 2: the full breadcrumb.
    StringBuilder html = new StringBuilder("<html>")
    if (terms.length == 0) {
        html.append(escapedPlainTextOf(node))
    } else {
        String nodeText = searchableTextOf(node)
        List<String> termsFromAncestors = new ArrayList<String>()
        for (String term : terms) if (!nodeText.contains(term)) termsFromAncestors.add(term)

        // most searches have a single term, which is always in the node itself: no path to read
        if (!termsFromAncestors.isEmpty()) {
            NodeModel[] path = node.getPathToRoot()
            int previousIndex = -1
            for (int i = 0; i < path.length - 1; i++) {
                String ancestorText = searchableTextOf(path[i])
                boolean contributes = false
                for (String term : termsFromAncestors) if (ancestorText.contains(term)) { contributes = true; break }
                if (!contributes) continue
                if (previousIndex >= 0) html.append(arrowsFor(i - previousIndex))
                html.append(highlightedFragmentOf(path[i], terms))
                previousIndex = i
            }
            if (previousIndex >= 0) html.append(arrowsFor(path.length - 1 - previousIndex))
        }
        html.append(highlightedFragmentOf(node, terms))
    }

    NodeModel parent = node.getParentNode()
    if (parent != null) {
        html.append('<br><span style="font-size:').append(breadcrumbFontSize).append('px;"><i>')
                .append(breadcrumbTextOf(parent, breadcrumbs)).append('</i></span>')
    }
    return html.append("</html>").toString()
}

// line 2 of the item: the full ancestor path (a › b › c), smaller and italic. Without
// a fixed color -> inherits the item's, which was already matched to the node's background -> legible on any
// node (fixing gray would break on nodes with a light/dark bg, as the arrow sweep already taught).
// The root (no ancestors) gets a single line.
//
// Cached per ancestor: the results of a search are mostly siblings and cousins, so the same path
// would be escaped and joined again for each one.
@CompileStatic
String breadcrumbTextOf(NodeModel node, Map<NodeModel, String> breadcrumbs) {
    String cached = breadcrumbs.get(node)
    if (cached != null) return cached
    NodeModel parent = node.getParentNode()
    String own = escapedPlainTextOf(node)
    String text = parent == null ? own : breadcrumbTextOf(parent, breadcrumbs) + " › " + own
    breadcrumbs.put(node, text)
    return text
}

@CompileStatic
String arrowsFor(int levels) {
    String glyphs = arrowSymbol * Math.max(1, levels)
    // empty color = inherits the item's, which was already matched to the background -> legible by construction
    String style = arrowColorHex.isEmpty() ? "" : ' style="color:' + arrowColorHex + ';"'
    return " <b" + style + ">" + glyphs + "</b> "
}

// ⚠️ NEVER go back to highlighting with sequential replace over the string that already has markup.
// It was like that (inherited from UtilityPanels) and it broke: searching "gama a", the 1st term wrapped
// "Gama" in a <span style="background-color:...">, and the 2nd term ("a") matched the "a"s
// INSIDE the tag -- spa[n], b[a]ckground -- shredding the markup, which leaked out as text.
// Even with a single term there was the twin of the bug: escaping before highlighting makes "gt" match
// inside "&gt;".
//
// Here the regex never sees markup: it finds the positions in the PLAIN text, merges the overlaps,
// and builds the output once, escaping each piece in isolation.
@CompileStatic
String highlightedFragmentOf(NodeModel node, String[] terms) {
    String plain = HtmlUtils.htmlToPlain(node.getText() ?: "")
    List<int[]> ranges = mergedMatchRanges(plain, terms)
    if (ranges.isEmpty()) return HtmlUtils.toXMLEscapedText(plain)

    // the green is fixed, so the text color has to be too: without this the highlighted
    // span inherits the node's font (white on a dark map) and disappears into the light green
    String openTag = '<span style="background-color:' + highlightColorHex + '; color:#000000;">'

    StringBuilder fragment = new StringBuilder()
    int cursor = 0
    for (int[] range : ranges) {
        fragment.append(HtmlUtils.toXMLEscapedText(plain.substring(cursor, range[0])))
        fragment.append(openTag)
        fragment.append(HtmlUtils.toXMLEscapedText(plain.substring(range[0], range[1])))
        fragment.append('</span>')
        cursor = range[1]
    }
    fragment.append(HtmlUtils.toXMLEscapedText(plain.substring(cursor)))
    return fragment.toString()
}

// all occurrences of all terms, sorted and with overlaps merged
// (searching "gama a" in "Gama" finds [0,4] and [1,2] and [3,4] -> a single [0,4])
@CompileStatic
List<int[]> mergedMatchRanges(String text, String[] terms) {
    // the folded text has the SAME length as the original (the foldAccents contract), so the
    // ranges found here paint the original text directly -- searching "coracao" highlights
    // "coração" entirely, cedilla and tilde included
    String haystack = foldAccents(text.toLowerCase())

    List<int[]> found = new ArrayList<int[]>()
    for (String term : terms) {
        if (term.isEmpty()) continue
        String needle = term.toLowerCase()
        int at = haystack.indexOf(needle)
        while (at >= 0) {
            found.add([at, at + needle.length()] as int[])
            at = haystack.indexOf(needle, at + 1)
        }
    }
    if (found.isEmpty()) return found

    if (terms.length > 1) found.sort { int[] a, int[] b -> Integer.compare(a[0], b[0]) }

    List<int[]> merged = new ArrayList<int[]>()
    int[] current = found.get(0)
    for (int i = 1; i < found.size(); i++) {
        int[] next = found.get(i)
        if (next[0] <= current[1]) {
            if (next[1] > current[1]) current[1] = next[1]
        } else {
            merged.add(current)
            current = next
        }
    }
    merged.add(current)
    return merged
}

JPanel transparentPanel(LayoutManager layout) {
    JPanel panel = new JPanel(layout)
    panel.setOpaque(false)
    return panel
}

Font itemFont() {
    if (cachedItemFont == null) cachedItemFont = new Font(panelTextFontName, Font.PLAIN, panelTextFontSize)
    return cachedItemFont
}

// ⚠️ NEVER go back to letting the JList measure the cells: with variable height it calls the
// renderer on all 500 cells to compute the layout, and each call builds an HTML view
// (~19 ms with many highlight <span>s) -> ~10 s PER SEARCH, measured on the CMSP map with
// "cpi c". With fixedCellHeight AND fixedCellWidth (you need BOTH) the JList measures nothing.
//
// A single height for all: derived from a 2-line prototype cell. A root result
// (1 line, rare) sits in a 2-line cell, centered -- the price of skipping measurement.
int fixedCellHeightPx() {
    if (cachedCellHeight == 0) {
        JLabel probe = new JLabel('<html>Ag<br><span style="font-size:' + breadcrumbFontSize + 'px;"><i>Ag</i></span></html>')
        probe.setFont(itemFont())
        probe.setBorder(BorderFactory.createMatteBorder(2, 8, 2, 8, Color.BLACK))
        cachedCellHeight = probe.getPreferredSize().height
    }
    return cachedCellHeight
}

// The width (which feeds the horizontal bar) is PREDICTED over the plain text, off the
// EDT. It measures everything in bold: slightly overestimating only stretches the scroll range a bit;
// underestimating would clip the end of the widest line.
//
// ⚠️ Measuring ALL lines does not scale: text with emoji (surrogate pair) takes
// FontMetrics.stringWidth off the fast path and into the full layout -- and this map has
// emoji everywhere (~1 s per search over the ~1000 lines, measured; getStringBounds, likewise).
// So: it measures only the TOP_K longest in CHARACTERS (counting is free) -- the widest in
// pixels is among them, with a huge statistical margin among 32 candidates.
int estimatedCellWidth(Collection<String> htmls) {
    final int TOP_K = 32
    JLabel probe = new JLabel()
    FontMetrics line1Metrics = probe.getFontMetrics(itemFont().deriveFont(Font.BOLD))
    FontMetrics crumbMetrics = probe.getFontMetrics(itemFont().deriveFont(Font.ITALIC, (float) breadcrumbFontSize))

    List<Object[]> lines = []
    htmls.each { String html ->
        String[] parts = html.replace('<html>', '').replace('</html>', '').split('<br>')
        lines.add([measurableTextOf(parts[0]), line1Metrics] as Object[])
        if (parts.length > 1) lines.add([measurableTextOf(parts[1]), crumbMetrics] as Object[])
    }
    lines.sort { a, b -> ((String) b[0]).length() - ((String) a[0]).length() }

    int max = 0
    lines.take(TOP_K).each { Object[] pair ->
        max = Math.max(max, ((FontMetrics) pair[1]).stringWidth((String) pair[0]))
    }
    // 8+8 from the matte border + rounding slack
    return max + 24
}

// strips the tags and undoes the escaping that resultItemHtml applied (the &amp; last)
String measurableTextOf(String htmlFragment) {
    return htmlFragment.replaceAll('<[^>]+>', '')
            .replace('&lt;', '<').replace('&gt;', '>').replace('&quot;', '"').replace('&amp;', '&')
}

void addHoverListenerRecursively(Component component) {
    component.addMouseListener(hoverListener)
    if (component instanceof Container) {
        ((Container) component).components.each { addHoverListenerRecursively(it) }
    }
}

/*
 ↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑ Panel ↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑
*/


/*
 ↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓ Retract / expand ↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓
*/

int viewportHeight() {
    return boundScrollPane.getViewport().getHeight()
}

int retractedWidth() {
    return (int) (boundScrollPane.getViewport().getWidth() / retractedWidthFactor)
}

int expandedWidth() {
    return retractedWidth() * expandedWidthFactor
}

int wideWidth() {
    return (int) (boundScrollPane.getViewport().getWidth() * wideWidthPercent / 100)
}

// height = what the content asks for (bar + field + result lines + status), capped
// by the viewport. empty list -> just the header; 500 results -> the full height, with scroll.
//
// The list's height comes from the OVERRIDDEN getPreferredScrollableViewportSize on resultsList
// (the real sum of the cells, handling 1 and 2 lines). The JList default returned
// visibleRowCount × the FIRST cell's height and underestimated — see the override in createResultsArea.
int fittedHeight(int panelWidth) {
    int preferred = searchPanel.getPreferredSize().height

    // The horizontal scroll bar (when a result's text overflows) is painted INSIDE
    // the scroll pane and eats ~17px off the bottom -> it would clip the last cell and trigger a
    // spurious vertical one, even with room to spare in the viewport. Reserve its height in
    // anticipation (getPreferredSize does not require it to already be visible). Capped by the
    // viewport: if there is no room to grow, then the vertical one is legitimate. Verified.
    if (horizontalScrollBarNeeded(panelWidth)) {
        preferred += resultsScrollPane.getHorizontalScrollBar().getPreferredSize().height
    }
    return Math.min(preferred, viewportHeight())
}

// Predicted from the width, not read from the layout: hsb.isVisible() only updates AFTER the layout
// settles (asynchronous), so reserving by it would give one frame of a spurious vertical bar. Here the
// computation is synchronous: does the widest content fit in the list's usable area?
boolean horizontalScrollBarNeeded(int panelWidth) {
    if (resultsScrollPane == null || results.size() == 0) return false

    int contentWidth = resultsList.getPreferredSize().width
    // if the lines already overflow the viewport height, the vertical bar will appear and steal width
    boolean verticalLikely = searchPanel.getPreferredSize().height > viewportHeight()
    int verticalWidth = verticalLikely ? resultsScrollPane.getVerticalScrollBar().getPreferredSize().width : 0
    int availableWidth = panelWidth - 2 * panelBorderThickness - verticalWidth

    return contentWidth > availableWidth
}

// the single point that sizes the panel: width and height always come from the same rule,
// and every trigger (hover, focus, search, resize) calls this.
void fitPanelBounds() {
    if (searchPanel == null) return

    boolean stayExpanded = mouseOverPanel || searchField.hasFocus()
    // wideMode wins: pins the width regardless of hover and focus
    int width = wideMode ? wideWidth() : (stayExpanded ? expandedWidth() : retractedWidth())
    animatePanelToWidth(width)
}

// width transition in short steps with ease-out, in place of the single-frame jump. The
// height follows each step (fittedHeight depends on the width). A new target mid-
// animation restarts from the current width -- no queue, no teleport.
void animatePanelToWidth(int targetWidth) {
    if (resizeAnimationTimer != null) {
        resizeAnimationTimer.stop()
        resizeAnimationTimer = null
    }

    int startWidth = searchPanel.getWidth()
    // width already at the target (e.g. results arrived): only the height may have changed -- no animation.
    // Heavy result lists also jump straight to the target: see resizeAnimationMaxResults.
    if (resizeAnimationSteps <= 1 || startWidth == targetWidth || results.size() > resizeAnimationMaxResults) {
        applyPanelBounds(targetWidth, true)
        return
    }

    int[] step = [0]
    resizeAnimationTimer = new Timer(resizeAnimationStepMs, { ActionEvent e ->
        step[0]++
        if (step[0] >= resizeAnimationSteps) {
            ((Timer) e.getSource()).stop()
            resizeAnimationTimer = null
            applyPanelBounds(targetWidth, true)
        } else {
            float t = step[0] / (float) resizeAnimationSteps
            float eased = 1f - (1f - t) * (1f - t)
            // intermediate frames do NOT redo the lines: the cost of refreshLines scales
            // with the number of results and made the animation slow on a giant map. It is safe
            // to skip: the lines' startX is read at PAINT time (it follows the panel on its own) and
            // the nodes do not move during the animation -- only the final frame recomputes.
            applyPanelBounds(startWidth + (int) ((targetWidth - startWidth) * eased), false)
        }
    } as ActionListener)
    resizeAnimationTimer.start()
}

void applyPanelBounds(int width, boolean refreshLinesAfter) {
    if (searchPanel == null) return   // late animation tick after the close

    int height = fittedHeight(width)
    // pinned to the viewport's TOP-LEFT, in the host's coordinates (on the MapViewPane the
    // scroll pane's own border means that corner is not 0,0)
    Rectangle viewportBounds = viewportBoundsInHost()
    int x = viewportBounds.x as int
    int y = viewportBounds.y as int
    if (searchPanel.getX() == x && searchPanel.getY() == y
            && searchPanel.getWidth() == width && searchPanel.getHeight() == height) return

    searchPanel.setBounds(x, y, width, height)
    // the overlay starts where the panel ends, so it follows every width change -- including the
    // intermediate animation frames, which do NOT recompute the lines (below)
    if (linesOverlay != null) linesOverlay.setBounds(overlayBoundsInHost())

    overlayHost.revalidate()
    overlayHost.repaint()

    if (!refreshLinesAfter) return
    // the map may shift -> the nodes change place.
    // recompute only after the layout settles.
    scheduleLinesRefresh()
}

/*
 ↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑ Retract / expand ↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑
*/


/*
 ↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓ Search ↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓
*/

void clearSearch() {
    searchField.setText("")
    // AFTER the setText, mandatorily: the setText fires the DocumentListener, which
    // restart()s the timer -- a stop before it would be undone on the next line. (If the timer
    // escaped, the phantom runSearch would be harmless: "" == lastSearchText and it returns.)
    liveSearchTimer.stop()

    searchText = ""
    lastSearchText = ""
    currentTerms = new String[0]
    // ESC ends the typing session: the next search re-reads where the user is (which, after the
    // folding restore, is the result they were left on)
    nearestReferenceNode = null
    searchGeneration++   // invalidates any search still in flight
    results.clear()
    itemHtmlCache = [:]
    cellLabelCache = [:]
    statusLabel.setText(" ")
    showNoMatchTint(false)
    removeMapFilter()   // drop the filter and restore the folding to the pre-search state

    fitPanelBounds()
    refreshLines()
    searchField.requestFocusInWindow()
}

// soft red mixed into the field's own background while the search has no match -- the
// browser find-bar pattern; blending adapts to whatever background the L&F gave the field
void showNoMatchTint(boolean noMatch) {
    if (searchFieldDefaultBackground == null) return
    Color target = noMatch ? blendColors(searchFieldDefaultBackground, Color.RED, 0.22f)
                           : searchFieldDefaultBackground
    if (!target.equals(searchField.getBackground())) searchField.setBackground(target)
}

void runSearch() {
    if (searchPanel == null) return

    searchText = searchField.getText().trim()
    if (searchText == lastSearchText) return
    lastSearchText = searchText

    final int generation = ++searchGeneration
    results.clear()

    if (searchText.isEmpty()) {
        currentTerms = new String[0]
        nearestReferenceNode = null   // typing session over: the next character starts a new one
        itemHtmlCache = [:]
        cellLabelCache = [:]
        statusLabel.setText(" ")
        showNoMatchTint(false)
        removeMapFilter()   // emptied the field by typing (not the ⌫): drop the filter, restore folding
        refreshLines()
        return
    }

    final NodeModel searchRoot = boundMapView.getMapSelection().getSelectionRoot()
    // first character of this typing session: freeze WHERE THE USER IS as the reference for the
    // auto-selection. It has to happen here, before the first search selects a result -- from the
    // second character on the map selection is already ours, not the user's.
    if (nearestReferenceNode == null) nearestReferenceNode = boundMapView.getMapSelection().getSelected()
    // terms folded the same way searchableTextOf folds the text: "coração" and "coracao" become
    // the same search, in both directions
    final String[] terms = searchText.toLowerCase().split("\\s+").collect { foldAccents(it) } as String[]
    currentTerms = terms
    statusLabel.setText("Searching...")

    new SwingWorker<Void, Void>() {
        List<NodeModel> found = new ArrayList<NodeModel>()
        Map<NodeModel, String> htmlByNode = new HashMap<NodeModel, String>()
        int cellWidthPx

        @Override
        protected Void doInBackground() throws Exception {
            // in a jump in, ancestors ABOVE the view root also count toward the search
            Set<String> satisfiedAboveRoot = terms.findAll { anyAncestorContains(searchRoot, it) } as Set
            collectMatches(generation, searchRoot, terms, satisfiedAboveRoot, found)

            // the renderer's expensive work moves off the EDT to here, once per result
            Map<NodeModel, String> breadcrumbs = new HashMap<NodeModel, String>()
            for (NodeModel node : found) {
                if (generation != searchGeneration) break   // superseded search: done() will discard everything
                htmlByNode.put(node, resultItemHtml(node, terms, breadcrumbs))
            }
            cellWidthPx = estimatedCellWidth(htmlByNode.values())
            return null
        }

        @Override
        protected void done() {
            if (generation != searchGeneration) return   // a newer search has already taken over
            itemHtmlCache = htmlByNode
            // new terms = new highlight <span>s = the cached labels hold stale text; drop them
            // together with the HTML they were built from
            cellLabelCache = [:]
            // BEFORE the addAll, so the layout it triggers is born cheap (see
            // fixedCellHeightPx: without the fixed sizes, the JList measures all 500 cells)
            resultsList.setFixedCellHeight(fixedCellHeightPx())
            resultsList.setFixedCellWidth(Math.max(24, cellWidthPx))
            // addAll = a single intervalAdded; addElement in a loop fired one per result
            results.addAll(found)
            fitPanelBounds()
            // the old lines point to results that are gone; the new ones are computed ONCE, at the end
            // (refreshLines), because the filter below still moves every node
            lineData.clear()
            highlightRects.clear()

            statusLabel.setText(found.size() >= maxNumberOfResults
                    ? "Max number of results (" + maxNumberOfResults + ") reached."
                    : found.size() + " results. Finished.")
            showNoMatchTint(found.isEmpty())

            // filter the MAP to this result set and reveal the folded branches that hold a result,
            // and un-minimize the results so they are readable. The filter reshapes the map (siblings
            // collapse), so the lines are recomputed AFTER the layout settles.
            //
            // applyFilter ends in selectVisibleNodes(), which reselects a visible node when the
            // selected one gets hidden and STEALS focus to the map. We do NOT handle that here: the
            // field's focusLost pulls the focus back (the "focus glued to the field while there is
            // text" rule), which covers this and every other focus theft in one place.
            //
            // Un-minimize FIRST: a result inside a folded branch has no view yet, so expanding its text
            // costs nothing there, and the view is then built once, already with the full text. The
            // other way round every one of those nodes was built and then rebuilt.
            if (unminimizeResults) unminimizeResultsTracking(found)
            applyMapFilter(found)
            // auto-select a result as you search: navigates the map to it, so every search lands you
            // on a result right away (arrows move from there). This also overrides the arbitrary node
            // selectVisibleNodes reselected while filtering.
            if (!found.isEmpty()) selectResultAt(indexOfResultToAutoSelect(found))
            scheduleLinesRefresh()
        }
    }.execute()
}

// The recursion carries down the terms already satisfied by the ancestors: each text
// goes through toLowerCase ONCE per search and no one walks up the tree per node — O(N×terms),
// against the O(N×depth×terms) of the version that called anyAncestorContains per node.
// Semantics identical to matchesTransversally (the oracle, below): an ancestor contains the
// term ⇔ the term entered the set at some level above.
@CompileStatic
void collectMatches(int generation, NodeModel node, String[] terms, Set<String> satisfiedAbove, List<NodeModel> found) {
    if (found.size() >= maxNumberOfResults) return
    if (generation != searchGeneration) return   // superseded search: aborts the scan

    String nodeText = searchableTextOf(node)
    boolean anyDirect = false
    boolean allSatisfied = true
    Set<String> satisfiedHere = satisfiedAbove
    for (String term : terms) {
        if (nodeText.contains(term)) {
            anyDirect = true
            if (!satisfiedHere.contains(term)) {
                // copied only when it grows: the parent's set is shared with the siblings
                if (satisfiedHere.is(satisfiedAbove)) satisfiedHere = new HashSet<String>(satisfiedAbove)
                satisfiedHere.add(term)
            }
        } else if (!satisfiedAbove.contains(term)) {
            allSatisfied = false
        }
    }
    if (anyDirect && allSatisfied) found.add(node)

    for (NodeModel child : node.getChildren()) {
        if (found.size() >= maxNumberOfResults) return
        collectMatches(generation, child, terms, satisfiedHere, found)
    }
}

// the SAME text the chain assembly consults: if they diverge, a node can match in the
// search and appear without the ancestors that made it match.
//
// htmlToPlain because a rich-text node stores MARKUP in getText() ("<html>...<b>..."):
// searching the raw text made "font"/"b" match formatting -- and the highlight (which always
// saw the plain text) did not find the term that had made the node match. Now search,
// chain and highlight read the SAME plain text. Cheap on the hot path: with strictHTMLOnly
// htmlToPlain returns the text intact if it does not start with <html>
// (HtmlUtils.java:144-146) -- only a rich node pays the regexes -- and there is a thread-local cache
// of the last input (:118-120), which serves the repetitions in the ancestor chains.
//
// foldAccents on top: "coracao" finds "coração" (the terms are folded the same way in runSearch).
@CompileStatic
String searchableTextOf(NodeModel node) {
    return foldAccents(HtmlUtils.htmlToPlain(node.getText() ?: "").toLowerCase())
}

// ── accent folding ─────────────────────────────────────────────────────────
// The folding is PER CHARACTER, and that is a CONTRACT: the output always has the SAME length as the
// input, so the ranges mergedMatchRanges finds in the folded text paint the ORIGINAL
// text without a position map. That is why you must NOT swap it for Normalizer.normalize over the
// whole string: NFD changes the length (ç becomes c + combining cedilla) and misaligns the highlight.
//
// Accepted limitation: source text that ALREADY arrives decomposed (combining mark as a
// separate character -- rare in a .mm typed on Windows, which produces NFC) is not folded: the mark stays in
// place, preserving the length.
@CompileStatic
String foldAccents(String text) {
    StringBuilder out = null   // only allocates if there is something to fold; pure ASCII passes intact
    for (int i = 0; i < text.length(); i++) {
        char ch = text.charAt(i)
        char folded = ch < ((char) 128) ? ch : foldChar(ch)
        if (out == null && folded != ch) {
            out = new StringBuilder(text.length())
            out.append(text, 0, i)
        }
        if (out != null) out.append(folded)
    }
    return out == null ? text : out.toString()
}

// cache because Normalizer.normalize per call costs ~µs and the same ~30 accented characters of
// Portuguese repeat by the thousands in a scan. ConcurrentHashMap: overlapping searches (delay 0)
// run in concurrent workers, and the renderer on the EDT also lands here via the fallback.
@CompileStatic
char foldChar(char ch) {
    Character cached = accentFoldCache.get(ch)
    if (cached != null) return cached.charValue()

    String decomposed = java.text.Normalizer.normalize(String.valueOf(ch), java.text.Normalizer.Form.NFD)
    char base = ch
    for (int j = 0; j < decomposed.length(); j++) {
        if (Character.getType(decomposed.charAt(j)) != Character.NON_SPACING_MARK) {
            base = decomposed.charAt(j)
            break
        }
    }
    accentFoldCache.put(ch, base)
    return base
}

// No longer called by the search (collectMatches is the equivalent optimized version), but
// it stays as a per-node ORACLE: it is against it that the cross-cutting search's assertions test,
// and any change of semantics has to keep the two in agreement.
boolean matchesTransversally(NodeModel node, String[] terms) {
    String nodeText = searchableTextOf(node)

    List<String> foundDirectly = terms.findAll { nodeText.contains(it) }
    if (foundDirectly.isEmpty()) return false

    return terms.every { term -> foundDirectly.contains(term) || anyAncestorContains(node, term) }
}

boolean anyAncestorContains(NodeModel node, String term) {
    NodeModel ancestor = node.getParentNode()
    while (ancestor != null) {
        if (searchableTextOf(ancestor).contains(term)) return true
        ancestor = ancestor.getParentNode()
    }
    return false
}

/*
 ↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑ Search ↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑
*/


/*
 ↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓ Live map filter ↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓
*/

// Filters the MAP to the current result set (result nodes + ancestor path) and opens the folded
// branches needed to reveal them. Runs from the search's done() on the EDT. An empty result set
// REMOVES the filter instead of blanking the map down to the root -- losing no results should not
// erase the map you are searching.
void applyMapFilter(List<NodeModel> resultNodes) {
    if (!liveMapFilter || boundMapView == null) return
    if (resultNodes.isEmpty()) {
        removeMapFilter()
        return
    }

    MapModel map = boundMapView.getMap()
    Set<NodeModel> resultSet = new HashSet<NodeModel>(resultNodes)

    // a plain ICondition (Filter takes the interface, not the heavy ASelectableCondition): membership
    // in the result set. showAncestors then reveals the path down to each match on its own. This keeps
    // the MAP showing exactly what the LIST shows -- the transversal results -- instead of FP's
    // per-node AND, which would diverge from the panel as soon as there are two terms.
    ICondition condition = membershipIn(resultSet)

    // from scratch (baseFilter=null), whole map (appliesToVisibleElementsOnly=false), does not hide the matches
    Filter filter = new Filter(condition, false, showFilterAncestors, showFilterDescendants, false, null)
    FilterController.getCurrentFilterController().applyFilter(map, true, filter)

    unfoldAncestorsTracking(resultNodes, filter)
    mapFilterActive = true
}

// a real class, statically compiled: Freeplane asks this once per node of the map on every search
@CompileStatic
ICondition membershipIn(Set<NodeModel> nodes) {
    return new ICondition() {
        @Override
        boolean checkNode(NodeModel node) { return nodes.contains(node) }
    }
}

// Opens every folded ancestor of a match, REMEMBERING each one we open (nodesUnfoldedByFilter) so it
// can be re-folded later. A node opened on an earlier keystroke is no longer folded, so it is neither
// reopened nor re-added -- the set holds each opened node exactly once, and keeps holding it until the
// restore. ⚠️ VERIFIED via LiveFilterPanel: applyFilter alone does NOT open folded branches -- a match
// inside a closed branch keeps NodeView==null (invisible) even though it matches.
void unfoldAncestorsTracking(Collection<NodeModel> matches, Filter filter) {
    def mapController = Controller.getCurrentModeController().getMapController()
    Set<NodeModel> visited = new HashSet<NodeModel>()
    for (NodeModel match : matches) {
        NodeModel ancestor = match.getParentNode()
        while (ancestor != null) {
            if (visited.add(ancestor) && ancestor.isFolded()) {
                nodesUnfoldedByFilter.add(ancestor)
                mapController.setFolded(ancestor, false, filter)
            }
            ancestor = ancestor.getParentNode()
        }
    }
}

// Un-minimizes (un-shortens) the RESULT nodes so they are readable, remembering each one WE expand
// (nodesUnminimizedByFilter) to re-minimize on clear/close. Only nodes actually minimized are touched
// and tracked -- a result the user had already expanded is left alone. State = the ShortenedTextModel
// extension (same as autoMinimizerListener). nodeChanged fires the SHORTENER property (NOT NODE_TEXT),
// so the auto-minimizer listener does not react and immediately re-minimize them.
void unminimizeResultsTracking(Collection<NodeModel> resultNodes) {
    def mapController = Controller.getCurrentModeController().getMapController()
    for (NodeModel node : resultNodes) {
        if (ShortenedTextModel.getShortenedTextModel(node) != null) {
            nodesUnminimizedByFilter.add(node)
            node.removeExtension(ShortenedTextModel.class)
            mapController.nodeChanged(node, ShortenedTextModel.SHORTENER, Boolean.TRUE, Boolean.FALSE)
        }
    }
}

// Removes the map filter AND restores the folding to the pre-search state: first drop the filter
// (whole map visible again), then re-fold exactly the branches we opened. Idempotent -- a no-op when
// no filter is active and nothing was opened, so it is safe to call from every teardown path.
//
// ⚠️ NOT applyNoFiltering(map): VERIFIED at runtime that it is a NO-OP here. applyNoFiltering clears
// the filter through the toolbar combo (setSelectedItem(NO_FILTERING)), but our condition is a raw
// ICondition that never enters that combo (it only holds ASelectableConditions), so the combo was
// already on NO_FILTERING and no change event fired -- our filter stayed applied. Applying a
// NO_FILTERING-condition Filter with force clears it synchronously instead. (LiveFilterPanel gets away
// with applyNoFiltering because its NodeContainsCondition IS an ASelectableCondition, so it enters the
// combo and the setSelectedItem back to NO_FILTERING actually changes something.)
void removeMapFilter() { removeMapFilter(false) }

// protectSelection=true (used by closePanel): keep the SELECTED node's FOLDING path open (so you stay
// on the result you landed on, visible), while everything else is restored. The MINIMIZED state is
// always fully restored, landed node included (the user's choice -- only folding is protected).
// protectSelection=false (⌫ / emptied field): full restore, nothing protected.
void removeMapFilter(boolean protectSelection) {
    if (!mapFilterActive && nodesUnfoldedByFilter.isEmpty() && nodesUnminimizedByFilter.isEmpty()) return

    if (boundMapView != null) {
        if (mapFilterActive) {
            MapModel map = boundMapView.getMap()
            Filter noFilter = new Filter(FilterController.NO_FILTERING, false, showFilterAncestors, showFilterDescendants, false, null)
            FilterController.getCurrentFilterController().applyFilter(map, true, noFilter)
        }
        NodeModel keep = protectSelection ? currentSelectedNode() : null
        restoreFolding(keep)    // keeps the landed node's path open
        restoreMinimize()       // re-minimizes EVERYTHING, landed node included
    }
    mapFilterActive = false
}

// Re-folds every branch we opened, in one pass, EXCEPT the path to keepOpenNode (so the node you
// landed on stays visible). fold() ignores the filter argument (MapController.fold takes no filter),
// so the folding is restored the same regardless of the current filter. Dead nodes are skipped.
void restoreFolding(NodeModel keepOpenNode) {
    if (nodesUnfoldedByFilter.isEmpty()) return
    def mapController = Controller.getCurrentModeController().getMapController()
    def selection = boundMapView.getMapSelection()
    Filter current = selection != null ? selection.getFilter() : null
    Set<NodeModel> keepOpen = ancestorsAndSelf(keepOpenNode)
    for (NodeModel node : nodesUnfoldedByFilter) {
        if (keepOpen.contains(node)) continue   // leave the landed-on node's path open
        if (isNodeInMap(node)) mapController.setFolded(node, true, current)
    }
    nodesUnfoldedByFilter.clear()
}

// Re-minimizes every result we un-minimized -- ALL of them, including the node you landed on (the
// user wants the minimized state fully restored, unlike the folding, which keeps the landed node's
// path open). Fires nodeChanged with the SHORTENER property (NOT NODE_TEXT), so autoMinimizerListener
// does not react. Skips nodes already minimized (e.g. re-minimized by hand) and dead nodes.
void restoreMinimize() {
    if (nodesUnminimizedByFilter.isEmpty()) return
    def mapController = Controller.getCurrentModeController().getMapController()
    for (NodeModel node : nodesUnminimizedByFilter) {
        if (isNodeInMap(node) && ShortenedTextModel.getShortenedTextModel(node) == null) {
            ShortenedTextModel.createShortenedTextModel(node)
            mapController.nodeChanged(node, ShortenedTextModel.SHORTENER, Boolean.FALSE, Boolean.TRUE)
        }
    }
    nodesUnminimizedByFilter.clear()
}

// the node currently selected on the map, or null if none / it died mid-search
NodeModel currentSelectedNode() {
    def selection = boundMapView.getMapSelection()
    NodeModel node = selection != null ? selection.getSelected() : null
    return (node != null && isNodeInMap(node)) ? node : null
}

// the node and all its ancestors up to the root (empty when node is null)
Set<NodeModel> ancestorsAndSelf(NodeModel node) {
    Set<NodeModel> set = new HashSet<NodeModel>()
    for (NodeModel n = node; n != null; n = n.getParentNode()) set.add(n)
    return set
}

/*
 ↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑ Live map filter ↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑
*/


/*
 ↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓ Connection lines ↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓↓
*/

void createLinesOverlay() {
    solidLineStroke = new BasicStroke(lineThickness)
    dashedLineStroke = new BasicStroke(lineThickness, BasicStroke.CAP_BUTT, BasicStroke.JOIN_BEVEL,
            1f, [1f, 4f] as float[], 0f)
    emphasizedSolidStroke = new BasicStroke(emphasizedLineThickness)
    emphasizedDashedStroke = new BasicStroke(emphasizedLineThickness, BasicStroke.CAP_BUTT, BasicStroke.JOIN_BEVEL,
            1f, [1f, 4f] as float[], 0f)

    linesOverlay = new JPanel() {
        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g)

            Graphics2D g2d = (Graphics2D) g.create()
            try {
                g2d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                // lineData and highlightRects are computed in the HOST's coordinates, and the overlay
                // no longer starts at the host's origin (see overlayBoundsInHost) -- so shift once here
                // instead of converting every point twice.
                g2d.translate(-getX(), -getY())

                // term highlights on the map nodes first, UNDER the connection lines: a translucent
                // marker over the matched text (view-only, computed in refreshLines).
                if (!highlightRects.isEmpty()) {
                    Color base = Color.decode(highlightColorHex)
                    g2d.setColor(new Color(base.getRed(), base.getGreen(), base.getBlue(), mapHighlightAlpha))
                    highlightRects.each { Rectangle r -> g2d.fillRect(r.@x, r.@y, r.@width, r.@height) }
                }

                // the overlay stays alive even with the lines off: it is also what paints the term
                // highlights above.
                if (connectionLines) {
                    // read on every paint: the panel changes width on hover
                    int startX = searchPanel.getX() + searchPanel.getWidth()

                    int activeIndex = activeLineIndex()
                    boolean hasActive = activeIndex >= 0

                    // the non-active ones first (faded if there is an active one), the active one on top
                    lineData.each { data ->
                        if (hasActive && (data.index as int) == activeIndex) return
                        paintConnectionLine(g2d, data, startX, hasActive, false)
                    }
                    if (hasActive) {
                        Map activeData = lineData.find { (it.index as int) == activeIndex }
                        if (activeData != null) paintConnectionLine(g2d, activeData, startX, false, true)
                    }
                }
            } finally {
                g2d.dispose()
            }
        }
    }
    linesOverlay.setName(OVERLAY_NAME)
    linesOverlay.setOpaque(false)
    linesOverlay.setBounds(overlayBoundsInHost())

    overlayHost.add(linesOverlay)
    overlayHost.setComponentZOrder(linesOverlay, 0)
    // the panel goes back to the front: the overlay was added after it
    overlayHost.setComponentZOrder(searchPanel, 0)
}

// dimmed = fades the color (low alpha, when there is an active line and this is not it).
// emphasized = thickens the stroke (the active line). Never both at the same time.
void paintConnectionLine(Graphics2D g2d, Map data, int startX, boolean dimmed, boolean emphasized) {
    Point end = data.end as Point
    boolean dashed = data.dashed as boolean
    g2d.setStroke(dashed
            ? (emphasized ? emphasizedDashedStroke : dashedLineStroke)
            : (emphasized ? emphasizedSolidStroke : solidLineStroke))

    Color base = data.color as Color
    g2d.setColor(dimmed ? new Color(base.getRed(), base.getGreen(), base.getBlue(), dimmedLineAlpha) : base)

    g2d.drawLine(startX, data.startY as int, end.x as int, end.y as int)
}

// Recompute after the layout settles. A search asks for it from several places; one is enough.
void scheduleLinesRefresh() {
    if (linesRefreshPending) return
    linesRefreshPending = true
    SwingUtilities.invokeLater {
        linesRefreshPending = false
        refreshLines()
    }
}

void refreshLines() {
    if (searchPanel == null || linesOverlay == null) return

    lineData.clear()

    // ALL cells, visible or not — the user's decision: a line for each result
    if (connectionLines) {
        NodeModel viewRoot = boundMapView.getMapSelection().getSelectionRoot()
        for (int index = 0; index < results.size(); index++) {
            addLineData(index, viewRoot)
        }
    }

    computeTermHighlights()

    linesOverlay.setBounds(overlayBoundsInHost())
    linesOverlay.repaint()
}

// Computes the marker rectangles for the matched terms ON the map nodes (view-only, into the
// overlay's coordinates). Plain nodes go through FontMetrics (addPlainTermHighlights), HTML
// ones through their text View (addHtmlTermHighlights). The coordinate recipe
// is the inverse of ZoomableLabel.getLink: textR is in the node's zoomed pixels, the base FontMetrics
// is unzoomed, so x = textR.x + fm.stringWidth(prefix) * zoom (verified: "CMSP" 85px * 0.683 = 58 = textR.width).
void computeTermHighlights() {
    highlightRects.clear()
    if (!mapTermHighlight || currentTerms.length == 0) return

    // ONLY the results currently on screen. Measuring a node's text (getTextR, plus one modelToView
    // per term on HTML nodes) is what is left of the pan cost, and a node outside the viewport would
    // have its rectangles clipped away anyway -- it is work whose result is never seen. The rest of
    // the map scrolls into view with the next event, which recomputes.
    Rectangle visibleMapArea = boundMapView.getVisibleRect()

    for (int index = 0; index < results.size(); index++) {
        NodeModel node = results.getElementAt(index)
        NodeView nodeView = boundMapView.getNodeView(node)
        if (nodeView == null) continue   // hidden inside a folded ancestor -> nothing on screen to mark
        def mainView = nodeView.getMainView()
        if (mainView == null) continue
        if (!isNodeContentOnScreen(nodeView, visibleMapArea)) continue

        Rectangle textR
        try { textR = ((ZoomableLabelUI) mainView.getUI()).getTextR(mainView) } catch (Exception ignored) { continue }
        if (textR == null || textR.@width <= 0 || textR.@height <= 0) continue

        View htmlView = (View) mainView.getClientProperty("html")
        if (htmlView != null) {
            if (mapHighlightHtml) addHtmlTermHighlights(mainView, htmlView, textR)   // HTML == multi-line
        } else {
            addPlainTermHighlights(node, mainView, textR)      // plain, always single line
        }
    }
}

// Is this node's box inside the visible part of the map? getNodeContentLocation is the same call
// addLineData already uses, and it answers in the MapView's own coordinates -- the space
// getVisibleRect speaks. ⚠️ Do NOT use nodeView.getBounds(): a NodeView contains its whole subtree,
// so an ancestor's box covers half the map and the test would pass for everything.
boolean isNodeContentOnScreen(NodeView nodeView, Rectangle visibleMapArea) {
    def content = nodeView.getContent()
    if (content == null) return false
    Point location = boundMapView.getNodeContentLocation(nodeView)
    if (location == null) return false
    return visibleMapArea.intersects(
            new Rectangle(location.@x, location.@y, content.getWidth(), content.getHeight()))
}

// HTML node (also every multi-line/wrapped node -- FP wraps only via HTML): the Swing text View maps
// document offsets to per-line pixel rects via modelToView, in the SAME mv-local space as textR (verified:
// modelToView bounds share textR's origin/scale, so NO extra *zoom). Match in the DOCUMENT's own text,
// whose offsets modelToView expects (it differs from the node's plain text).
void addHtmlTermHighlights(mainView, View view, Rectangle textR) {
    String docText
    try { docText = view.getDocument().getText(0, view.getDocument().getLength()) } catch (Exception ignored) { return }
    float zoom
    try { zoom = mainView.getZoom() } catch (Exception ignored) { zoom = boundMapView.getZoom() }
    List<int[]> ranges = mergedMatchRanges(docText, currentTerms)
    for (int[] range : ranges) {
        try {
            def shape = view.modelToView(range[0], Position.Bias.Forward, range[1], Position.Bias.Backward, textR)
            if (shape == null) continue
            Rectangle r = shape.getBounds()
            if (r.@width <= 0 || r.@height <= 0) continue
            // ScaledHTML.modelToView returns UNSCALED coordinates -> multiply by the node zoom to get
            // mv-local pixels. VERIFIED by rendering candidate boxes: the *zoom box lands exactly on the
            // term (multi-line included); the raw box drifts by a growing amount per wrapped line.
            int x = (int) (r.@x * zoom), y = (int) (r.@y * zoom)
            int w = (int) (r.@width * zoom), h = (int) (r.@height * zoom)
            Point p = new Point(x, y)
            UITools.convertPointToAncestor(mainView, p, overlayHost)
            highlightRects.add(new Rectangle(p.@x, p.@y, w, h))
        } catch (Exception ignored) {}
    }
}

// Plain node: always ONE line (BasicLabelUI does not wrap; long text is truncated). FontMetrics on the base
// font, x scaled by zoom (textR is in zoomed pixels): x = textR.x + fm.stringWidth(prefix) * zoom. Terms
// past the truncation point are clamped out (not visible, so not marked).
void addPlainTermHighlights(NodeModel node, mainView, Rectangle textR) {
    int trx = textR.@x, trTop = textR.@y, trw = textR.@width, trh = textR.@height
    FontMetrics fm = mainView.getFontMetrics(mainView.getFont())
    float zoom
    try { zoom = mainView.getZoom() } catch (Exception ignored) { zoom = boundMapView.getZoom() }
    if (trh > fm.getHeight() * zoom * 1.6f) return   // unexpected multi-line -> skip, never misplace

    String plain = HtmlUtils.htmlToPlain(node.getText() ?: "")
    List<int[]> ranges = mergedMatchRanges(plain, currentTerms)
    int textRight = trx + trw
    ranges.each { int[] range ->
        int x0 = trx + (int) (fm.stringWidth(plain.substring(0, range[0])) * zoom)
        int x1 = trx + (int) (fm.stringWidth(plain.substring(0, range[1])) * zoom)
        if (x0 >= textRight) return          // term is past the visible (truncated) text
        if (x1 > textRight) x1 = textRight    // clamp into the visible part
        if (x1 <= x0) return
        Point p = new Point(x0, trTop)
        UITools.convertPointToAncestor(mainView, p, overlayHost)
        highlightRects.add(new Rectangle(p.@x, p.@y, x1 - x0, trh))
    }
}

void addLineData(int index, NodeModel viewRoot) {
    Rectangle cellBounds = resultsList.getCellBounds(index, index)
    if (cellBounds == null) return

    NodeModel node = results.getElementAt(index)
    if (!isInside(node, viewRoot)) return   // outside the current jump-in

    boolean insideFoldedAncestor = false
    NodeView nodeView = boundMapView.getNodeView(node)
    if (nodeView == null) {
        // no view = hidden inside a folded ancestor; the line goes up to it
        nodeView = nearestAncestorWithView(node)
        if (nodeView == null) return
        insideFoldedAncestor = true
    }

    // both ends converted into the OVERLAY's own space (it is a child of overlayHost now),
    // so the line is drawn where the eye expects regardless of which container hosts us
    Point start = new Point(cellBounds.getLocation())
    UITools.convertPointToAncestor(resultsList, start, overlayHost)

    Point end = boundMapView.getNodeContentLocation(nodeView)
    UITools.convertPointToAncestor(boundMapView, end, overlayHost)

    lineData.add([
            index  : index,   // the result's index, so the emphasis matches the active line
            startY : start.y + (int) (cellBounds.height / 2),
            // getContent() is the same component that getNodeContentLocation measured
            end    : new Point(end.x as int, (end.y + (int) (nodeView.getContent().getHeight() / 2)) as int),
            color  : colorForIndex(index),
            dashed : insideFoldedAncestor
    ] as Map<String, Object>)
}

@CompileStatic
boolean isInside(NodeModel node, NodeModel root) {
    for (NodeModel n = node; n != null; n = n.getParentNode()) if (n.is(root)) return true
    return false
}

NodeView nearestAncestorWithView(NodeModel node) {
    NodeModel ancestor = node.getParentNode()
    while (ancestor != null) {
        NodeView ancestorView = boundMapView.getNodeView(ancestor)
        if (ancestorView != null) return ancestorView
        ancestor = ancestor.getParentNode()
    }
    return null
}

Color colorForIndex(int index) {
    List<Color> palette = isColorDark(boundMapView.getBackground()) ? COLORS_FOR_DARK_BG : COLORS_FOR_LIGHT_BG
    return palette[index % palette.size()]
}

boolean isColorDark(Color color) {
    if (color == null) return false
    double luminance = 0.2126 * color.getRed() + 0.7152 * color.getGreen() + 0.0722 * color.getBlue()
    return luminance < 128.0
}

/*
 ↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑ Connection lines ↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑↑
*/
