// Copyright (C) 2026  euu2021 (Github)
// SPDX-License-Identifier: GPL-2.0-or-later
// Discussion thread: https://github.com/freeplane/freeplane/discussions/3138
// Version: 1.1

/*
 NodeJumpHints: go to any node with one or two keys.

 Run the script once to switch it on, and again to switch it off. It stays on for all maps until Freeplane
 is closed; to have it always on, run it at startup.

 LETTERS ON THE NODES
   Left + Right together   put a letter on every node on the screen
                           (Ctrl + E does the same, if nothing else uses that shortcut)
   letter(s)               go to that node
   Shift, then letters     add the nodes to the selection; Enter or Esc when done
   Ctrl, then letter       move the selected nodes there, as the last children
   Ctrl twice, then letter bring that node here, as the last child of the selected one
   , or . then letter      move to an exact place: a comma is above that node, and a second comma makes it
                           the first child; a full stop is below that node, and a second one makes it the
                           last child again. After Ctrl twice, the place is the one the node is brought to
   Alt, then letter        draw a connector from the selected node to it
   digit                   open that bookmark of the bookmarks toolbar; Shift, Ctrl and Alt work here too
   arrow keys              scroll half a screen; the letters are dealt again
   Backspace               go back to where the last jump started, then to the one before it, and so on;
                           after the first letter of a pair, just forget that letter
   Tab                     go to and fro between the two ends of the last jump
   Space                   search the whole map instead
   Esc                     leave

 Shift, Ctrl and Alt can be tapped before the letter, or held with it (to bring a node here, hold
 Ctrl + Shift). The bar at the bottom lights up the action in force; another tap takes it back.
 With a place chosen, each label shows it: a triangle up (above) or down (below), or a hook (first child).
 Where children stand side by side, above and below are left and right, and the triangles say so.

 PERMISSIONS
 In Preferences, Plugins, Scripting, all four must be selected: file/read, file/write, network, and execute
 other applications. Freeplane gives scripts the access to the keyboard and mouse that this one needs only
 when all four are on; the script itself uses no network and starts no program.

 THE SEARCH
 It is for nodes that are not on the screen, folded ones included. Type parts of words, in any order; accents
 do not matter. A word may also be in a node above: "august 13" finds the node 13 under August. Nodes hidden
 by a filter are not found, and only the text of the node is searched, not its details, note or attributes.
   nothing typed yet       the places used last, latest first (forgotten when Freeplane is closed)
   Up, Down, Enter         choose and go; Shift, Ctrl and Alt mean the same as with the letters
   Tab                     from typing to choosing: now a letter takes its row, P and N turn the page,
                           and the comma and the full stop choose the place (while typing: with Ctrl held)
   Page Up, Page Down      turn the page at any time

 Moving nodes leaves the view where it is and selects a neighbour of theirs. Every action is one undo step.

 IF LEFT + RIGHT GIVES TROUBLE
 CHORD_MS, below, is how far apart the two arrows may be pressed, in milliseconds. To see your own timing,
 create an empty file called nodeJumpHints.log in the Freeplane user directory before switching the script on:
 the gaps between opposite arrows are then written there, one number per line and nothing else.

 CHANGELOG
 ---------
   1.1 (2027-01-01)
       Nodes can be moved, or brought, to an exact place: above or below a node, or as its first child. Press
       the comma or the full stop before the letter.
   1.0 (2026-12-31)
       First public version.
*/

import groovy.transform.CompileStatic
import java.awt.*
import java.awt.event.*
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.beans.PropertyChangeListener
import java.lang.reflect.ReflectPermission
import java.util.List
import java.text.Normalizer
import javax.swing.*
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import org.freeplane.core.resources.ResourceController
import org.freeplane.core.ui.components.UITools
import org.freeplane.core.util.HtmlUtils
import org.freeplane.features.link.LinkController
import org.freeplane.features.map.FreeNode
import org.freeplane.features.map.NodeModel
import org.freeplane.features.map.mindmapmode.InsertionRelation
import org.freeplane.features.map.mindmapmode.MMapController
import org.freeplane.features.mode.Controller
import org.freeplane.features.styles.LogicalStyleController
import org.freeplane.features.styles.LogicalStyleModel
import org.freeplane.features.styles.MapStyleModel
import org.freeplane.view.swing.map.MainView
import org.freeplane.view.swing.map.MapView
import org.freeplane.view.swing.map.MapViewScrollPane
import org.freeplane.view.swing.map.NodeView

class JumpHints implements KeyEventDispatcher {
    static final String KEY = 'node-jump-hints'
    static final String LETTERS = 'FJDKSLAGHRUEIWOTYVNCMBPXQZ'
    static final String DIGITS = '1234567890'
    static final float LABEL_SIZE = 9.6f
    static final int CHORD_MS = 70

    File log
    MapView mapView
    JComponent overlay
    Container host
    LinkedHashMap<String, NodeView> hints = [:]
    String typed = ''
    ModifierKeys keys = new ModifierKeys()
    boolean picked = false
    JumpSearch search
    String message
    private MarkLayer markLayer
    private final Map<String, JumpMemory> memories = [:]

    private int firstArrow = 0
    private long firstArrowAt
    private Map before
    private final Set<Integer> swallowed = [] as Set
    private boolean swallowTyped = false
    private final PropertyChangeListener focusListener = { evt ->
        if (evt.newValue != null && !(evt.newValue instanceof MainView)) close()
    } as PropertyChangeListener
    private final AWTEventListener mouseListener = { evt ->
        if (evt.getID() == MouseEvent.MOUSE_PRESSED) close()
    } as AWTEventListener

    void install() { focusManager().addKeyEventDispatcher(this) }

    void uninstall() {
        close()
        search?.close()
        focusManager().removeKeyEventDispatcher(this)
    }

    static KeyboardFocusManager focusManager() { KeyboardFocusManager.getCurrentKeyboardFocusManager() }

    boolean isOpen() { overlay != null }

    // The rest of a key that closed the search would reach the map: a letter edits the node, a held Enter adds one.
    void swallow(int code) {
        swallowed.add(code)
        swallowTyped = true
    }

    int getModifiers() { keys.action }

    // ---- keys

    @Override
    boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode()
        if (search != null && !search.owns(e.getComponent())) {
            if (e.getID() == KeyEvent.KEY_RELEASED) swallowed.remove(code)
            return search.typedTooEarly(e)
        }
        switch (e.getID()) {
            case KeyEvent.KEY_TYPED:
                return isOpen() || swallowTyped
            case KeyEvent.KEY_RELEASED:
                if (code == firstArrow) firstArrow = 0
                if (isOpen()) {
                    if (keys.released(e)) showAction()
                    if (picked && !ModifierKeys.adds(modifiers)) close()
                    swallowed.remove(code)
                    return true
                }
                return swallowed.remove(code)
            case KeyEvent.KEY_PRESSED:
                boolean mine = isOpen() ? pressedWhileOpen(e, code) : swallowed.contains(code) || opens(e, code)
                if (mine) swallowed.add(code)
                swallowTyped = mine
                return mine
        }
        return false
    }

    private boolean opens(KeyEvent e, int code) {
        if (!(focusManager().getFocusOwner() instanceof MainView)) return false
        int held = e.getModifiersEx() & ModifierKeys.ALL
        if (code == KeyEvent.VK_E && held == InputEvent.CTRL_DOWN_MASK
                && !ResourceController.getResourceController().getAcceleratorManager().canProcessKeyEvent(e)) {
            open()
            keys.openingKeyHeld = true
            return true
        }
        if (held != 0) return false
        if (code != KeyEvent.VK_LEFT && code != KeyEvent.VK_RIGHT) return false
        if (firstArrow == code) return false
        if (firstArrow != 0) {
            long gap = e.getWhen() - firstArrowAt
            log?.append(gap + '\n')
            if (gap <= CHORD_MS && before != null) {
                swallowed.add(firstArrow)
                firstArrow = 0
                restore()
                open()
                return true
            }
        }
        firstArrow = code
        firstArrowAt = e.getWhen()
        remember()
        return false
    }

    private boolean pressedWhileOpen(KeyEvent e, int code) {
        if (keys.pressed(e, swallowed.contains(code))) showAction()
        switch (code) {
            case KeyEvent.VK_ESCAPE:
            case KeyEvent.VK_ENTER: close(); return true
            case KeyEvent.VK_SPACE: if (!swallowed.contains(code)) openSearch(); return true
            case KeyEvent.VK_BACK_SPACE:
                if (typed) { typed = ''; repaintLabels() }
                else if (!swallowed.contains(code)) goBack()
                return true
            case KeyEvent.VK_TAB: if (!swallowed.contains(code)) toAndFro(); return true
            case KeyEvent.VK_LEFT:
            case KeyEvent.VK_RIGHT: if (!swallowed.contains(code)) scroll(code == KeyEvent.VK_LEFT ? -1 : 1, 0); return true
            case KeyEvent.VK_UP: scroll(0, -1); return true
            case KeyEvent.VK_DOWN: scroll(0, 1); return true
            case KeyEvent.VK_COMMA:
            case KeyEvent.VK_PERIOD:
                if (!swallowed.contains(code) && keys.placed(code)) {
                    // the nodes picked with Shift are now the ones to move
                    picked = false
                    showAction()
                }
                return true
        }
        if (code >= KeyEvent.VK_NUMPAD0 && code <= KeyEvent.VK_NUMPAD9) code += KeyEvent.VK_0 - KeyEvent.VK_NUMPAD0
        boolean digit = code >= KeyEvent.VK_0 && code <= KeyEvent.VK_9
        if (swallowed.contains(e.getKeyCode()) || !digit && (code < KeyEvent.VK_A || code > KeyEvent.VK_Z)) return true
        String next = typed + (char) code
        def labels = digit ? marks() : hints
        def target = labels[next]
        if (target != null) {
            if (digit) pick(target.getBookmark().getNode(), target.getBookmark())
            else pick(target.getNode(), null)
        }
        else if (labels.keySet().any { it.startsWith(next) }) { typed = next; repaintLabels() }
        return true
    }

    private void showAction() { message = null; repaintLabels() }

    private void repaintLabels() {
        overlay.repaint()
        markLayer?.repaint()
    }

    private void refuse(String why) {
        typed = ''
        message = why
        repaintLabels()
    }

    // ---- the first arrow has already moved the selection when the second one arrives

    private void remember() {
        MapView view = currentView()
        def selection = view.getMapSelection()
        NodeModel selected = selection.getSelected()
        before = [view: view, nodes: new ArrayList<NodeModel>(selection.getOrderedSelection()), folded: selected.isFolded(), selected: selected,
                  position: view.getParent().getViewPosition()]
    }

    private void restore() {
        MapView view = before.view
        NodeModel selected = before.selected
        if (view == currentView()) {
            def selection = view.getMapSelection()
            // with several nodes selected, the arrow may only drop the others
            boolean moved = !(selection.getSelected().is(selected)) || new ArrayList<NodeModel>(selection.getOrderedSelection()) != before.nodes
            if (before.folded && !selected.isFolded()) mapController().setFolded(selected, true, view.getFilter())
            if (moved) selection.replaceSelection(before.nodes as NodeModel[])
            view.getParent().getParent().validate()
            // the first arrow may still have a scroll waiting for the next layout
            view.@mapScroller.@scrolledNode = null
            def port = view.getParent()
            port.setViewPosition(before.position)
            // a smooth scroll started by the first arrow would carry on: give it this place as its goal
            if (port.@targetViewPosition != null) port.@targetViewPosition = before.position
        }
        before = null
    }

    // ---- overlay

    static MapView currentView() { (MapView) Controller.getCurrentController().getMapViewManager().getMapViewComponent() }
    static MMapController mapController() { (MMapController) Controller.getCurrentModeController().getMapController() }

    void open() {
        mapView = currentView()
        def scrollPane = SwingUtilities.getAncestorOfClass(MapViewScrollPane, mapView)
        if (scrollPane == null) return
        host = scrollPane.getParent()
        typed = ''; picked = false; keys = new ModifierKeys(); message = null
        deal()
        overlay = new HintLayer(this)
        overlay.setBounds(SwingUtilities.convertRectangle(scrollPane, mapView.getParent().getBounds(), host))
        host.add(overlay)
        host.setComponentZOrder(overlay, 0)
        overlay.repaint()
        openMarks()
        focusManager().addPropertyChangeListener('focusOwner', focusListener)
        Toolkit.getDefaultToolkit().addAWTEventListener(mouseListener, AWTEvent.MOUSE_EVENT_MASK)
    }

    private void openSearch() {
        MapView view = mapView
        int action = modifiers
        Place place = keys.place
        close()
        search = new JumpSearch(this, view, action, place)
        search.open()
    }

    void close() {
        if (overlay == null) return
        focusManager().removePropertyChangeListener('focusOwner', focusListener)
        Toolkit.getDefaultToolkit().removeAWTEventListener(mouseListener)
        Rectangle area = overlay.getBounds()
        host.remove(overlay)
        host.repaint(area)
        closeMarks()
        overlay = null; hints = [:]; mapView = null; host = null
    }

    // ---- bookmarks: a digit on each button of the bookmarks toolbar

    private Container bookmarksToolbar() {
        Container pane = mapView
        while (pane != null && pane.getClass().getSimpleName() != 'BookmarkToolbarPane') pane = pane.getParent()
        pane?.getComponents()?.find { it.getClass().getSimpleName() == 'BookmarkToolbar' && it.isShowing() } as Container
    }

    // Asked for each time: the toolbar makes new buttons after every selection.
    LinkedHashMap<String, Component> marks() {
        def buttons = bookmarksToolbar()?.getComponents()?.findAll { it.getClass().getSimpleName() == 'BookmarkButton' && it.isVisible() } ?: []
        int k = DIGITS.length(), prefixes = 0
        while (prefixes < k && (k - prefixes) + prefixes * k < buttons.size()) prefixes++
        int singles = k - prefixes
        LinkedHashMap<String, Component> marks = [:]
        buttons.take(singles + prefixes * k).eachWithIndex { button, i ->
            int rest = i - singles
            marks[rest < 0 ? DIGITS[i] : DIGITS[singles + rest.intdiv(k)] + DIGITS[rest % k]] = button
        }
        return marks
    }

    private void openMarks() {
        Container toolbar = bookmarksToolbar()
        JLayeredPane pane = SwingUtilities.getRootPane(mapView)?.getLayeredPane()
        if (toolbar == null || pane == null) return
        markLayer = new MarkLayer(this)
        markLayer.setBounds(SwingUtilities.convertRectangle(toolbar.getParent(), toolbar.getBounds(), pane))
        pane.add(markLayer, JLayeredPane.PALETTE_LAYER)
        markLayer.repaint()
    }

    private void closeMarks() {
        if (markLayer == null) return
        Container pane = markLayer.getParent()
        Rectangle area = markLayer.getBounds()
        pane.remove(markLayer)
        pane.repaint((int) area.@x, (int) area.@y, (int) area.@width, (int) area.@height)
        markLayer = null
    }

    // ---- where the jumps went

    JumpMemory memory(MapView view) {
        def map = view.getMap()
        String key = map.getURL()?.toString() ?: 'unsaved ' + System.identityHashCode(map)
        memories.computeIfAbsent(key) { new JumpMemory() }
    }

    private static List<String> place(MapView view) {
        [view.getMapSelection().getSelected().createID(), view.getRoot().getNode().createID()]
    }

    private static boolean reachable(MapView view, List<String> place) {
        view.getMap().getNodeForID(place[0])?.isVisible(view.getFilter())
    }

    private void goBack() {
        JumpMemory memory = memory(mapView)
        List<String> here = place(mapView), there = null
        while (there == null && !memory.trail.isEmpty()) {
            there = memory.trail.removeLast()
            if (there == here || !reachable(mapView, there)) there = null
        }
        if (there == null) refuse('No earlier place in this map')
        else goToPlace(memory, here, there)
    }

    private void toAndFro() {
        JumpMemory memory = memory(mapView)
        List<String> here = place(mapView)
        def there = memory.ends.find { it != here && reachable(mapView, it) }
        if (there == null) refuse('No jump in this map yet')
        else goToPlace(memory, here, there)
    }

    private void goToPlace(JumpMemory memory, List<String> here, List<String> there) {
        MapView view = mapView
        close()
        memory.ends = [here, there]
        NodeModel node = view.getMap().getNodeForID(there[0])
        NodeModel root = view.getMap().getNodeForID(there[1])
        if (root != null && !view.getRoot().getNode().is(root) && (node.is(root) || node.isDescendantOf(root)))
            Controller.getCurrentController().getMapViewManager().setViewRoot(root)
        goTo(node)
    }

    void perform(MapView view, NodeModel target, int action, Place where, def bookmark) {
        List<String> here = place(view)
        if (action == 0 && bookmark != null) bookmark.open()
        else act(view, target, action, where)
        if (ModifierKeys.adds(action) || ModifierKeys.brings(action)) return
        JumpMemory memory = memory(view)
        memory.used(target.createID())
        if (action == 0) memory.jumped(here, place(view))
    }

    private void scroll(int dx, int dy) {
        JViewport port = mapView.getParent()
        Point p = port.getViewPosition()
        Dimension size = port.getExtentSize()
        int x = clamp((int) (p.getX() + dx * size.getWidth() / 2), (int) (mapView.getWidth() - size.getWidth()))
        int y = clamp((int) (p.getY() + dy * size.getHeight() / 2), (int) (mapView.getHeight() - size.getHeight()))
        port.setViewPosition(new Point(x, y))
        typed = ''
        deal()
        repaintLabels()
    }

    private static int clamp(int value, int max) { Math.max(0, Math.min(value, Math.max(0, max))) }

    // Branches get the single letters, then everything else in reading order.
    private void deal() {
        Rectangle visible = mapView.getVisibleRect()
        def found = new OnScreen(mapView, visible).nodes.findAll { !it.isSelected() }
        int n = found.size(), k = LETTERS.length(), prefixes = 0
        while (prefixes < k && (k - prefixes) + prefixes * k < n) prefixes++
        int singles = k - prefixes
        def ranked = n <= singles ? found : found.toSorted { it.getChildrenViews().isEmpty() ? 1 : 0 }
        def short_ = ranked.take(singles) as Set
        def ordered = found.toSorted { a, b -> bounds(a).y <=> bounds(b).y ?: bounds(a).x <=> bounds(b).x }
        hints = [:]
        ordered.findAll { it in short_ }.eachWithIndex { v, i -> hints[LETTERS[i]] = v }
        ordered.findAll { !(it in short_) }.eachWithIndex { v, i ->
            if (i < prefixes * k) hints[LETTERS[singles + i.intdiv(k)] + LETTERS[i % k]] = v
        }
    }

    Rectangle bounds(NodeView view) {
        MainView main = view.getMainView()
        SwingUtilities.convertRectangle(main.getParent(), main.getBounds(), mapView)
    }

    // ---- what a letter does

    private void pick(NodeModel target, def bookmark) {
        int action = modifiers
        if (ModifierKeys.adds(action)) {
            act(mapView, target, action, Place.LAST)
            picked = true
            typed = ''
            hints = hints.findAll { !it.value.getNode().is(target) } as LinkedHashMap
            repaintLabels()
            return
        }
        Place where = keys.place
        String why = refusal(mapView, target, action, where)
        if (why != null) {
            refuse(why)
            return
        }
        MapView view = mapView
        close()
        perform(view, target, action, where, bookmark)
    }

    static List<NodeModel> nodesToMove(MapView view) { new ArrayList<NodeModel>(view.getMapSelection().getSortedSelection(true)) }

    static String refusal(MapView view, NodeModel target, int action, Place where) {
        boolean brings = ModifierKeys.brings(action)
        if (!brings && !ModifierKeys.moves(action)) return null
        NodeModel goal = brings ? view.getMapSelection().getSelected() : target
        List<NodeModel> moved = brings ? [target] : nodesToMove(view)
        if (moved.any { it.isRoot() || goal.is(it) || goal.isDescendantOf(it) }) return 'A node cannot be moved into itself'
        return where.sibling && goal.is(view.getRoot().getNode()) ? 'Nothing can be above or below the root' : null
    }

    private static void move(List<NodeModel> moved, NodeModel goal, Place where) {
        if (where == Place.LAST) {
            mapController().moveNodes(moved, goal, InsertionRelation.AS_CHILD)
            return
        }
        // a free node has its own position, so it would not go to this one; Freeplane does the same for the last child
        moved.findAll { it.getExtension(FreeNode) != null }.each {
            Controller.getCurrentModeController().getExtension(FreeNode).undoableDeactivateHook(it)
            if (MapStyleModel.FLOATING_STYLE == LogicalStyleModel.getStyle(it)) LogicalStyleController.getController().setStyle(it, null)
        }
        if (where == Place.FIRST) {
            mapController().moveNodes(moved, goal, 0)
            return
        }
        mapController().moveNodes(moved, goal, where == Place.ABOVE ? InsertionRelation.AS_SIBLING_BEFORE : InsertionRelation.AS_SIBLING_AFTER)
        mapController().setSide(moved, goal.getSide())
    }

    // Files the selected nodes away: the view stays, and what was next to them is selected.
    static void moveAndStay(MapView view, NodeModel target, Place where) {
        def selection = view.getMapSelection()
        List<NodeModel> moved = nodesToMove(view)
        NodeModel next = neighbour(view, moved)
        move(moved, target, where)
        selection.selectAsTheOnlyOneSelected(next)
        selection.scrollNodeToVisible(next)
        say("Moved ${where.sibling ? where.text : where == Place.FIRST ? 'to first child of' : 'to'}: ", target)
    }

    static void bring(MapView view, NodeModel wanted, Place where) {
        def selection = view.getMapSelection()
        NodeModel here = selection.getSelected()
        move([wanted], here, where)
        selection.selectAsTheOnlyOneSelected(here)
        selection.scrollNodeToVisible(here)
        say("Brought here${where == Place.LAST ? '' : ', ' + where.text}: ", wanted)
    }

    private static void say(String what, NodeModel node) {
        String name = HtmlUtils.htmlToPlain(node.getText() ?: '').replaceAll('\\s+', ' ').trim()
        Controller.getCurrentController().getViewController().out(what + name.take(80))
    }

    private static NodeModel neighbour(MapView view, List<NodeModel> moved) {
        NodeModel last = moved[-1]
        NodeModel parent = last.getParentNode()
        List<NodeModel> siblings = parent.getChildren()
        int at = parent.getIndex(last)
        def usable = { NodeModel n -> !moved.any { it.is(n) } && view.getNodeView(n)?.isContentVisible() }
        def found = (at + 1 < siblings.size() ? siblings.subList(at + 1, siblings.size()).find(usable) : null) ?:
                siblings.subList(0, at).reverse().find(usable)
        for (NodeModel n = parent; found == null && n != null; n = n.getParentNode()) if (usable(n)) found = n
        return found ?: view.getRoot().getNode()
    }

    static void act(MapView view, NodeModel target, int action, Place where) {
        def selection = view.getMapSelection()
        if (ModifierKeys.adds(action)) selection.toggleSelected(target)
        else if (ModifierKeys.brings(action)) bring(view, target, where)
        else if (ModifierKeys.moves(action)) moveAndStay(view, target, where)
        else if (action & InputEvent.ALT_DOWN_MASK) LinkController.getController().addConnector(selection.getSelected(), target)
        else goTo(target)
    }

    private static void goTo(NodeModel node) {
        currentView().getMapSelection().selectAsTheOnlyOneSelected(node)
        mapController().scrollNodeTreeAfterSelect(node)
    }
}

// The jumps made in one map. A place is the id of a node and that of the root it was seen under.
class JumpMemory {
    static final int KEPT = 30
    final LinkedList<List<String>> trail = new LinkedList<>()
    List<List<String>> ends = []
    final LinkedList<String> recent = new LinkedList<>()

    void jumped(List<String> from, List<String> to) {
        if (from == to) return
        trail.add(from)
        if (trail.size() > KEPT) trail.removeFirst()
        ends = [from, to]
    }

    void used(String id) {
        recent.remove(id)
        recent.addFirst(id)
        if (recent.size() > KEPT) recent.removeLast()
    }
}

// Where a moved node goes, seen from the other node.
@CompileStatic
enum Place {
    LAST('last child', false), FIRST('first child', false), ABOVE('above', true), BELOW('below', true)
    final String text
    final boolean sibling

    Place(String text, boolean sibling) { this.text = text; this.sibling = sibling }

    Place after(int code) {
        if (code == KeyEvent.VK_COMMA) return this == ABOVE ? FIRST : ABOVE
        return this == BELOW ? LAST : BELOW
    }
}

// Which action the letters have: the modifier that is held, or else the one that was tapped.
class ModifierKeys {
    static final int ALL = InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK | InputEvent.ALT_DOWN_MASK | InputEvent.META_DOWN_MASK
    static final int BRING = InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK
    int action = 0
    int latched = 0
    boolean openingKeyHeld = false
    Place place = Place.LAST
    private int held = 0
    private int tapped = 0

    static boolean adds(int m) { (m & BRING) == InputEvent.SHIFT_DOWN_MASK }
    static boolean moves(int m) { (m & BRING) == InputEvent.CTRL_DOWN_MASK }
    static boolean brings(int m) { (m & BRING) == BRING }

    static int maskOf(int code) {
        switch (code) {
            case KeyEvent.VK_CONTROL: return InputEvent.CTRL_DOWN_MASK
            case KeyEvent.VK_SHIFT: return InputEvent.SHIFT_DOWN_MASK
            case KeyEvent.VK_ALT: return InputEvent.ALT_DOWN_MASK
        }
        return 0
    }

    // A tap is a modifier pressed on its own and released before any other key. Both return whether the action changed.
    boolean pressed(KeyEvent e, boolean repeated) {
        if (maskOf(e.getKeyCode()) == 0 || held != 0 && !repeated) tapped = 0
        else if (!repeated) tapped = e.getKeyCode()
        return update(e)
    }

    boolean released(KeyEvent e) {
        int code = e.getKeyCode()
        if (code == tapped) {
            int mask = maskOf(code)
            if (latched == mask) latched = moves(mask) ? BRING : 0
            else latched = brings(latched) && moves(mask) ? 0 : mask
            if (!moves(latched) && !brings(latched)) place = Place.LAST
            tapped = 0
        }
        return update(e)
    }

    // A comma or a full stop: chooses the place, and the move with it unless a node is to be brought.
    boolean placed(int code) {
        if (held != 0 && !moves(held) && !brings(held)) return false
        latched = brings(action) ? BRING : InputEvent.CTRL_DOWN_MASK
        place = place.after(code)
        if (held == 0) action = latched
        return true
    }

    boolean ctrlHeld() { (held & InputEvent.CTRL_DOWN_MASK) != 0 }

    private boolean update(KeyEvent e) {
        int now = e.getModifiersEx() & ALL
        // the Ctrl of Ctrl+E must not turn the first letter into a move
        if (openingKeyHeld) {
            if (now & InputEvent.CTRL_DOWN_MASK) return false
            openingKeyHeld = false
        }
        held = now
        int next = now != 0 ? now : latched
        boolean changed = next != action
        action = next
        return changed
    }

    static Color color(int m) {
        if (brings(m)) return new Color(0xe6, 0xb8, 0xff)
        if (m & InputEvent.CTRL_DOWN_MASK) return new Color(0xff, 0xa9, 0x5c)
        if (m & InputEvent.SHIFT_DOWN_MASK) return new Color(0x9f, 0xd8, 0xff)
        if (m & InputEvent.ALT_DOWN_MASK) return new Color(0xb9, 0xe8, 0xa0)
        return new Color(0xff, 0xe0, 0x66)
    }

    static String name(int m) {
        if (adds(m)) return 'add'
        if (brings(m)) return 'bring here'
        if (moves(m)) return 'move to'
        if (m & InputEvent.ALT_DOWN_MASK) return 'connect'
        return 'go to'
    }
}

// The texts of the map, folded once when the search opens, so that each key costs only a scan.
@CompileStatic
class JumpIndex {
    final List<NodeModel> nodes = new ArrayList<NodeModel>()
    final List<String> plain = new ArrayList<String>()
    final List<String> folded = new ArrayList<String>()
    private final List<Integer> parents = new ArrayList<Integer>()
    int found

    JumpIndex(NodeModel root, org.freeplane.features.filter.Filter filter) {
        ArrayDeque<Object[]> open = new ArrayDeque<Object[]>()
        open.push([root, -1] as Object[])
        while (!open.isEmpty()) {
            Object[] next = open.pop()
            NodeModel node = (NodeModel) next[0]
            String text = node.getText()
            text = text == null ? '' : HtmlUtils.htmlToPlain(text).replaceAll('\\s+', ' ').trim()
            int index = nodes.size()
            nodes.add(node)
            plain.add(text)
            folded.add(node.isVisible(filter) ? fold(text) : '')
            parents.add((Integer) next[1])
            List<NodeModel> children = node.getChildren()
            for (int i = children.size() - 1; i >= 0; i--) open.push([children.get(i), index] as Object[])
        }
    }

    static String fold(String text) {
        boolean ascii = true
        for (int i = 0; i < text.length() && ascii; i++) ascii = text.charAt(i) < 128
        String bare = ascii ? text : Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll('\\p{M}+', '')
        return bare.toLowerCase(Locale.ROOT)
    }

    // Where these nodes are in the lists, in the order asked for; those hidden by a filter are left out.
    List<Integer> positions(Map<NodeModel, Integer> order) {
        Integer[] at = new Integer[order.isEmpty() ? 0 : Collections.max(order.values()) + 1]
        for (int i = 0; i < nodes.size() && !order.isEmpty(); i++) {
            Integer wanted = order.get(nodes.get(i))
            if (wanted != null && !folded.get(i).isEmpty()) at[wanted] = i
        }
        List<Integer> found = new ArrayList<Integer>()
        for (Integer i : at) if (i != null) found.add(i)
        return found
    }

    // Best first: the quality of the match and the length of the text weigh together, so that a short
    // node with the rest of the words above it comes before a long text that happens to contain them all.
    List<Integer> search(String query, NodeModel viewRoot) {
        found = 0
        String whole = fold(query.trim()).replaceAll('\\s+', ' ')
        if (whole.isEmpty()) return new ArrayList<Integer>()
        String[] words = whole.split(' ')
        List<long[]> hits = new ArrayList<long[]>()
        for (int i = 0; i < nodes.size(); i++) {
            String text = folded.get(i)
            if (text.isEmpty()) continue
            int here = 0, starts = 0
            boolean everywhere = true
            for (String word : words) {
                int at = text.indexOf(word)
                if (at >= 0) {
                    here++
                    if (startsWord(text, word)) starts++
                }
                else if (everywhere) everywhere = false
            }
            if (here == 0 || !everywhere && !restIsAbove(i, words)) continue
            int rank = text == whole ? 0 : everywhere && text.startsWith(whole) ? 1 : starts == here ? (everywhere ? 2 : 3) : everywhere ? 4 : 5
            boolean outside = !nodes.get(i).is(viewRoot) && !nodes.get(i).isDescendantOf(viewRoot)
            hits.add([(outside ? 1000000L : 0L) + rank * 40L + Math.min(text.length(), 9999), (long) i] as long[])
        }
        found = hits.size()
        hits.sort { long[] a, long[] b -> a[0] <=> b[0] ?: a[1] <=> b[1] }
        List<Integer> best = new ArrayList<Integer>()
        for (long[] hit : hits) best.add((int) hit[1])
        return best
    }

    private static boolean startsWord(String text, String word) {
        for (int at = text.indexOf(word); at >= 0; at = text.indexOf(word, at + 1))
            if (at == 0 || !Character.isLetterOrDigit(text.charAt(at - 1))) return true
        return false
    }

    private boolean restIsAbove(int index, String[] words) {
        for (String word : words) {
            boolean seen = false
            for (int i = index; i >= 0 && !seen; i = parents.get(i)) seen = folded.get(i).contains(word)
            if (!seen) return false
        }
        return true
    }

    String path(int index) {
        List<String> names = new ArrayList<String>()
        for (int i = parents.get(index); i >= 0; i = parents.get(i)) {
            String name = plain.get(i)
            names.add(0, name.length() > 24 ? name.substring(0, 23) + '\u2026' : name)
        }
        // the nearest ancestors say the most
        return (names.size() > 4 ? '\u2026 > ' : '') + names.subList(Math.max(0, names.size() - 4), names.size()).join(' > ')
    }
}

class JumpSearch {
    static final int ROWS = 10
    // P and N turn the page, so no row has them
    static final String LETTERS = 'FJDKSLAGHR'
    private final JumpHints jump
    private final MapView view
    private final ModifierKeys keys = new ModifierKeys()
    private final Set<Integer> down = [] as Set
    JumpIndex index
    JDialog dialog
    JTextField field
    KeyBar bar
    DefaultListModel<Integer> model = new DefaultListModel<>()
    JList<Integer> list
    private String message
    private List<Integer> results = []
    private List<Integer> recent = []
    private int page = 0
    boolean choosing = false
    private JLabel previous
    private JLabel next

    JumpSearch(JumpHints jump, MapView view, int action, Place place) {
        this.jump = jump
        this.view = view
        keys.latched = action
        keys.action = action
        keys.place = place
    }

    void open() {
        index = new JumpIndex(view.getMap().getRootNode(), view.getFilter())
        Font font = new Font(Font.SANS_SERIF, Font.PLAIN, Math.round(12 * UITools.FONT_SCALE_FACTOR) as int)
        int gap = Math.round(font.getSize2D() * 0.4f)
        field = new JTextField()
        field.setFont(font.deriveFont((float) (font.getSize2D() * 1.3f)))
        field.setBorder(BorderFactory.createEmptyBorder(gap, 2 * gap, gap, 2 * gap))
        field.setFocusTraversalKeysEnabled(false)
        bar = new KeyBar(font.deriveFont((float) (font.getSize2D() * 0.9f)))
        list = new JList<Integer>(model)
        list.setFont(font)
        list.setFocusable(false)
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        list.setCellRenderer(new JumpRow(this, font, gap))
        list.setFixedCellHeight((int) (field.getFontMetrics(font).getHeight() * 1.6))
        Rectangle port = new Rectangle(view.getParent().getLocationOnScreen(), view.getParent().getSize())
        int width = Math.min(port.@width, Math.max((int) (port.@width * 0.5), 45 * font.getSize()))
        list.setFixedCellWidth(width - 2)
        previous = turner(font, gap, -1)
        next = turner(font, gap, 1)
        JPanel middle = new JPanel(new BorderLayout())
        middle.add(previous, BorderLayout.NORTH)
        middle.add(list, BorderLayout.CENTER)
        middle.add(next, BorderLayout.SOUTH)

        dialog = new JDialog(SwingUtilities.getWindowAncestor(view))
        dialog.setUndecorated(true)
        JPanel panel = new JPanel(new BorderLayout())
        panel.setBorder(BorderFactory.createLineBorder(Color.GRAY))
        panel.add(field, BorderLayout.NORTH)
        panel.add(middle, BorderLayout.CENTER)
        panel.add(bar, BorderLayout.SOUTH)
        dialog.setContentPane(panel)
        field.getDocument().addDocumentListener(new DocumentListener() {
            void insertUpdate(DocumentEvent e) { JumpSearch.this.refresh() }
            void removeUpdate(DocumentEvent e) { JumpSearch.this.refresh() }
            void changedUpdate(DocumentEvent e) {}
        })
        field.addKeyListener(new KeyAdapter() {
            void keyPressed(KeyEvent e) { JumpSearch.this.pressed(e) }
            void keyReleased(KeyEvent e) { JumpSearch.this.released(e) }
        })
        list.addMouseListener(new MouseAdapter() {
            void mousePressed(MouseEvent e) { JumpSearch.this.clicked(e) }
        })
        dialog.addWindowFocusListener(new WindowAdapter() {
            void windowLostFocus(WindowEvent e) { JumpSearch.this.close() }
        })
        recent = recentPlaces()
        refresh()
        if (roundCorners(dialog)) panel.setBorder(null)
        resize()
        dialog.setLocation((int) (port.@x + (port.@width - width) / 2), (int) (port.@y + port.@height * 0.12))
        dialog.setVisible(true)
        field.requestFocusInWindow()
    }

    // Windows 11 rounds the corners of a window that asks for it, and draws the border along them.
    // Anywhere else the corners stay square.
    private static boolean roundCorners(Window window) {
        if (!System.getProperty('os.name').startsWith('Windows')) return false
        try {
            ClassLoader loader = UITools.classLoader
            def type = { String name -> loader.loadClass('com.sun.jna.' + name) }
            def handle = type('Native').getWindowPointer(window)
            def setAttribute = type('Function').getFunction('dwmapi', 'DwmSetWindowAttribute')
            def set = { int attribute, int value ->
                def reference = type('ptr.IntByReference').getConstructor(int).newInstance(value)
                setAttribute.invokeInt([handle, attribute, reference, 4] as Object[]) == 0
            }
            int cornerPreference = 33, round = 2, borderColor = 34, gray = 0x808080
            return set(cornerPreference, round) && set(borderColor, gray)
        } catch (Throwable e) {
            return false
        }
    }

    void close() {
        if (dialog == null) return
        JDialog closing = dialog
        dialog = null
        jump.search = null
        closing.dispose()
    }

    boolean owns(Component component) {
        dialog != null && (component.is(dialog) || SwingUtilities.isDescendingFrom(component, dialog))
    }

    // Keys pressed before the window has the focus would reach the map, and a letter there edits the node.
    boolean typedTooEarly(KeyEvent e) {
        if (e.getID() == KeyEvent.KEY_PRESSED && e.getKeyCode() == KeyEvent.VK_ESCAPE) close()
        else if (e.getID() == KeyEvent.KEY_TYPED && e.getKeyChar() > 32 as char && e.getKeyChar() != 127 as char
                && !(e.getModifiersEx() & (InputEvent.CTRL_DOWN_MASK | InputEvent.ALT_DOWN_MASK)))
            field.replaceSelection(String.valueOf(e.getKeyChar()))
        return true
    }

    private JLabel turner(Font font, int gap, int by) {
        JLabel label = new JLabel()
        label.setFont(font)
        label.setOpaque(true)
        label.setBackground(list.getBackground())
        label.setForeground(Color.GRAY)
        label.setIconTextGap(2 * gap)
        label.setBorder(BorderFactory.createEmptyBorder(gap.intdiv(3), 2 * gap, gap.intdiv(3), 2 * gap))
        label.addMouseListener(new MouseAdapter() {
            void mousePressed(MouseEvent e) { JumpSearch.this.turn(by) }
        })
        return label
    }

    void refresh() {
        message = null
        results = index.search(field.getText(), view.getRoot().getNode())
        if (nothingTyped()) {
            results = recent
            index.found = recent.size()
        }
        page = 0
        showPage(0)
    }

    private boolean nothingTyped() { field.getText().trim().isEmpty() }

    private List<Integer> recentPlaces() {
        def ids = jump.memory(view).recent
        NodeModel selected = view.getMapSelection().getSelected()
        Map<NodeModel, Integer> order = new IdentityHashMap<>()
        ids.eachWithIndex { id, i ->
            NodeModel node = view.getMap().getNodeForID(id)
            if (node != null && !node.is(selected)) order[node] = i
        }
        index.positions(order)
    }

    private int pages() { Math.max(1, (results.size() + ROWS - 1).intdiv(ROWS)) }

    private void turn(int by) {
        if (pages() < 2) return
        page = Math.floorMod(page + by, pages())
        showPage(0)
    }

    private void showPage(int row) {
        model.clear()
        results.subList(page * ROWS, Math.min(results.size(), (page + 1) * ROWS)).each { model.addElement(it) }
        if (!model.isEmpty()) list.setSelectedIndex(Math.min(row, model.size() - 1))
        showAction()
        resize()
    }

    private void choosing(boolean on) {
        choosing = on
        field.setEditable(!on)
        field.getCaret().setVisible(!on)
        showAction()
        list.repaint()
    }

    private void resize() {
        list.setVisibleRowCount(model.size())
        list.setVisible(!model.isEmpty())
        [previous, next]*.setVisible(pages() > 1)
        dialog.pack()
        Insets border = dialog.getContentPane().getInsets()
        int width = list.getFixedCellWidth() + border.@left + border.@right
        dialog.setSize(width, dialog.getPreferredSize().@height)
    }

    private void showAction() {
        String count = nothingTyped() && recent.isEmpty() ? '' : index.found == 0 ? 'nothing found' :
                index.found > ROWS ? "${page * ROWS + 1}\u2013${page * ROWS + model.size()} of ${index.found}" : "${index.found} found"
        if (nothingTyped() && !recent.isEmpty()) count = count.replace(' found', '') + ' recent'
        Color fill = ModifierKeys.color(keys.action)
        bar.segments = message ? [[text: message, fill: fill]] :
                KeyBar.actions(keys, choosing || keys.ctrlHeld()) + [[keys: ['Tab'], text: choosing ? 'type' : 'letters', rule: true], [keys: ['Esc'], text: 'close'], [text: count.toString()]]
        bar.repaint()
        previous.setIcon(new LetterIcon('P', letterFont(), letterColor()))
        previous.setText('\u25b2 previous page')
        next.setIcon(new LetterIcon('N', letterFont(), letterColor()))
        next.setText('\u25bc next page')
        list.repaint()
    }

    Font letterFont() { bar.getFont().deriveFont(Font.BOLD) }

    // grey while the letters go to the text
    Color letterColor() { choosing ? ModifierKeys.color(keys.action) : new Color(0xdd, 0xdd, 0xdd) }

    private void pressed(KeyEvent e) {
        int code = e.getKeyCode()
        boolean fresh = down.add(code)
        if (keys.pressed(e, !fresh)) { message = null; showAction() }
        switch (code) {
            case KeyEvent.VK_ESCAPE: e.consume(); close(); jump.swallow(code); break
            case KeyEvent.VK_TAB: e.consume(); choosing(!choosing); break
            case KeyEvent.VK_PAGE_UP: e.consume(); turn(-1); break
            case KeyEvent.VK_PAGE_DOWN: e.consume(); turn(1); break
            case KeyEvent.VK_UP: e.consume(); step(-1); break
            case KeyEvent.VK_DOWN: e.consume(); step(1); break
            case KeyEvent.VK_ENTER: e.consume(); choose(code); break
            case KeyEvent.VK_COMMA:
            case KeyEvent.VK_PERIOD:
                if (!choosing && !keys.ctrlHeld()) break
                e.consume()
                if (fresh && keys.placed(code)) { message = null; showAction() }
                break
            default: if (choosing && code >= KeyEvent.VK_A && code <= KeyEvent.VK_Z) { e.consume(); letter(code) }
        }
    }

    private void released(KeyEvent e) {
        down.remove(e.getKeyCode())
        if (keys.released(e)) { message = null; showAction() }
    }

    private void letter(int code) {
        if (code == KeyEvent.VK_P) turn(-1)
        else if (code == KeyEvent.VK_N) turn(1)
        else {
            int row = LETTERS.indexOf(code)
            if (row < 0 || row >= model.size()) return
            list.setSelectedIndex(row)
            choose(code)
        }
    }

    private void step(int by) {
        if (model.isEmpty()) return
        int row = list.getSelectedIndex() + by
        if (row >= 0 && row < model.size()) list.setSelectedIndex(row)
        else {
            page = Math.floorMod(page + by, pages())
            showPage(by < 0 ? ROWS - 1 : 0)
        }
    }

    private void clicked(MouseEvent e) {
        int row = list.locationToIndex(e.getPoint())
        if (row >= 0) { list.setSelectedIndex(row); choose(0) }
    }

    private void choose(int code) {
        Integer chosen = list.getSelectedValue()
        if (chosen == null) return
        NodeModel target = index.nodes[chosen]
        int action = keys.action
        Place where = keys.place
        message = JumpHints.refusal(view, target, action, where)
        if (message != null) { showAction(); return }
        if (ModifierKeys.adds(action)) {
            JumpHints.act(view, target, action, Place.LAST)
            message = "${view.getMapSelection().size()} nodes selected     Esc: done".toString()
            dialog?.toFront()
            field.requestFocus()
            if (!choosing) field.selectAll()
            showAction()
            return
        }
        close()
        if (code != 0) jump.swallow(code)
        jump.perform(view, target, action, where, null)
    }
}

class LetterIcon implements Icon {
    private final String letter
    private final Font font
    private final Color fill
    private final int size

    LetterIcon(String letter, Font font, Color fill) {
        this.letter = letter
        this.font = font
        this.fill = fill
        size = Math.round(font.getSize2D() * 1.5f)
    }

    int getIconWidth() { size }
    int getIconHeight() { size }

    void paintIcon(Component c, Graphics graphics, int x, int y) {
        Graphics2D g = (Graphics2D) graphics.create()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setColor(fill)
        g.fillRoundRect(x, y, size - 1, size - 1, size.intdiv(3), size.intdiv(3))
        g.setColor(Color.BLACK)
        g.setFont(font)
        FontMetrics fm = c.getFontMetrics(font)
        g.drawString(letter, x + (size - fm.stringWidth(letter)).intdiv(2), y + (size - fm.getHeight()).intdiv(2) + fm.getAscent())
        g.dispose()
    }
}

class JumpRow extends JPanel implements ListCellRenderer<Integer> {
    private final JumpSearch search
    private final JLabel text = new JLabel()
    private final JLabel path = new JLabel()
    private final JLabel letter = new JLabel()

    JumpRow(JumpSearch search, Font font, int gap) {
        super(new BorderLayout(2 * gap, 0))
        this.search = search
        text.setFont(font)
        path.setFont(font.deriveFont((float) (font.getSize2D() * 0.85f)))
        setBorder(BorderFactory.createEmptyBorder(gap.intdiv(2), 2 * gap, gap.intdiv(2), 2 * gap))
        add(text, BorderLayout.CENTER)
        add(path, BorderLayout.EAST)
        add(letter, BorderLayout.WEST)
    }

    @Override
    Component getListCellRendererComponent(JList<? extends Integer> list, Integer value, int row, boolean selected, boolean focus) {
        setBackground(selected ? new Color(0xff, 0xf6, 0xcc) : list.getBackground())
        text.setForeground(selected ? Color.BLACK : list.getForeground())
        path.setForeground(selected ? new Color(0x55, 0x55, 0x55) : Color.GRAY)
        text.setText(marked(search.index.plain[value], search.field.getText()))
        path.setText(shortened(search.index.path(value), (int) (list.getFixedCellWidth() * 0.45)))
        letter.setIcon(row < 0 ? null : new LetterIcon(JumpSearch.LETTERS[row], search.letterFont(), search.letterColor()))
        return this
    }

    // Cut at the start: the nearest ancestors say the most.
    private String shortened(String names, int room) {
        FontMetrics fm = path.getFontMetrics(path.getFont())
        if (fm.stringWidth(names) <= room) return names
        int from = 1
        while (from < names.length() && fm.stringWidth('\u2026' + names.substring(from)) > room) from++
        return '\u2026' + names.substring(from)
    }

    // The words in bold and underlined; a long text is shown from a little before the first of them.
    static String marked(String plain, String query) {
        String folded = JumpIndex.fold(plain)
        BitSet bits = new BitSet()
        int first = plain.length()
        if (folded.length() == plain.length()) JumpIndex.fold(query.trim()).split(/\s+/).findAll { it }.each { String word ->
            for (int at = folded.indexOf(word); at >= 0; at = folded.indexOf(word, at + word.length())) {
                bits.set(at, at + word.length())
                first = Math.min(first, at)
            }
        }
        int from = first < plain.length() && first > 60 ? first - 30 : 0
        int to = Math.min(plain.length(), from + 140)
        StringBuilder html = new StringBuilder('<html><nobr>')
        if (from > 0) html.append('\u2026')
        for (int i = from; i < to;) {
            boolean on = bits.get(i)
            int end = Math.min(to, on ? bits.nextClearBit(i) : (bits.nextSetBit(i) < 0 ? to : bits.nextSetBit(i)))
            String part = HtmlUtils.toXMLEscapedText(plain.substring(i, end))
            html.append(on ? '<b><u>' + part + '</u></b>' : part)
            i = end
        }
        if (to < plain.length()) html.append('\u2026')
        return html.append('</nobr></html>').toString()
    }
}

// The nodes on the screen. A NodeView holds its whole branch, so a branch off the screen is skipped.
@CompileStatic
class OnScreen {
    final List<NodeView> nodes = new ArrayList<NodeView>()
    private final MapView mapView
    private final Rectangle visible

    OnScreen(MapView mapView, Rectangle visible) {
        this.mapView = mapView
        this.visible = visible
        NodeView root = mapView.getRoot()
        walk(root, root.getX(), root.getY())
    }

    private void walk(NodeView view, int x, int y) {
        if (!visible.intersects(new Rectangle(x, y, view.getWidth(), view.getHeight()))) return
        if (view.isContentVisible()) {
            MainView main = view.getMainView()
            Rectangle r = SwingUtilities.convertRectangle(main.getParent(), main.getBounds(), mapView)
            double middle = r.getCenterY()
            if (r.intersects(visible) && middle >= visible.getMinY() && middle < visible.getMaxY()) nodes.add(view)
        }
        for (NodeView child : view.getChildrenViews()) walk(child, x + child.getX(), y + child.getY())
    }
}

class HintLayer extends JComponent {
    private final JumpHints jump
    HintLayer(JumpHints jump) { this.jump = jump; setOpaque(false) }

    @Override
    boolean contains(int x, int y) { false }

    @Override
    protected void paintComponent(Graphics graphics) {
        if (jump.mapView == null) return
        Graphics2D g = (Graphics2D) graphics.create()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        Font font = new Font(Font.SANS_SERIF, Font.BOLD, Math.round(JumpHints.LABEL_SIZE * UITools.FONT_SCALE_FACTOR) as int)
        int fullHeight = getFontMetrics(font).getHeight()
        int action = jump.modifiers
        Color fill = ModifierKeys.color(action)
        Place place = jump.keys.place
        boolean marked = place != Place.LAST && ModifierKeys.moves(action)
        if (place != Place.LAST && ModifierKeys.brings(action)) {
            NodeView selected = jump.mapView.getNodeView(jump.mapView.getMapSelection().getSelected())
            if (selected != null && !(place.sibling && selected.isRoot())) drawLabel(g, font, fullHeight, '', selected, place, fill)
        }
        jump.hints.each { String label, NodeView view ->
            if (!label.startsWith(jump.typed) || marked && place.sibling && view.isRoot()) return
            drawLabel(g, font, fullHeight, label.substring(jump.typed.length()), view, marked ? place : null, fill)
        }
        List<Map> line = jump.message ? [[text: jump.message, fill: fill]] : KeyBar.actions(jump.keys, true) +
                [[keys: ['Space'], text: 'search', rule: true], [keys: ['\u232b'], text: 'back'], [keys: ['Tab'], text: 'to and fro']]
        Font barFont = new Font(Font.SANS_SERIF, Font.PLAIN, Math.round(11 * UITools.FONT_SCALE_FACTOR) as int)
        barFont = KeyBar.fitting(this, barFont, line, getWidth() - 2 * barFont.getSize())
        int w = KeyBar.draw(null, this, barFont, line, 0, 0)
        int h = KeyBar.height(this, barFont), x = (getWidth() - w).intdiv(2), y = getHeight() - h - barFont.getSize()
        def box = new RoundRectangle2D.Float(x, y, w, h, barFont.getSize(), barFont.getSize())
        g.setColor(Color.WHITE)
        g.fill(box)
        Shape clip = g.getClip()
        g.clip(box)
        KeyBar.draw(g, this, barFont, line, x, y)
        g.setClip(clip)
        g.setColor(new Color(0x8d, 0x88, 0x77))
        g.draw(box)
        g.dispose()
    }

    // The letter stays where it is without a place; the sign of the place goes before it.
    private void drawLabel(Graphics2D g, Font font, int fullHeight, String text, NodeView view, Place place, Color fill) {
        Rectangle r = SwingUtilities.convertRectangle(jump.mapView, jump.bounds(view), this)
        // zoomed out, the label shrinks with the node, so that labels do not pile up
        float scale = Math.max(0.69f, Math.min(1f, (r.getHeight() / fullHeight) as float))
        Font labelFont = font.deriveFont((float) (font.getSize2D() * scale))
        FontMetrics fm = getFontMetrics(labelFont)
        int pad = Math.round(fm.getAscent() * 0.3f), h = fm.getAscent() + fm.getDescent()
        g.setFont(labelFont)
        int letters = text ? Math.max(fm.stringWidth(text) + 2 * pad, h) : 0
        int sign = place == null ? 0 : text ? h - pad : h
        int w = letters + sign
        int x = Math.max(0, Math.min((int) (r.getX() - (letters ?: h) * 0.6 - (text ? sign : 0)), getWidth() - w))
        int y = Math.max(0, Math.min((int) (r.getCenterY() - h / 2), getHeight() - h))
        g.setColor(fill)
        g.fillRoundRect(x, y, w, h, pad * 2, pad * 2)
        g.setColor(new Color(0x33, 0x2b, 0x00))
        g.drawRoundRect(x, y, w, h, pad * 2, pad * 2)
        if (place != null) {
            g.setColor(ModifierKeys.brings(jump.modifiers) ? new Color(0x75, 0x26, 0x9f) : new Color(0xa8, 0x43, 0x00))
            NodeView parent = place.sibling ? view.getParentView() : view
            drawSign(g, place, parent.usesHorizontalLayout(), !place.sibling && view.isTopOrLeft(), x + h / 2, y + h / 2, h * 0.3)
        }
        g.setColor(Color.BLACK)
        g.drawString(text, (int) (x + sign + (letters - fm.stringWidth(text)) / 2), y + fm.getAscent())
    }

    // A triangle towards the gap, or a hook towards the children; turned over where these stand side by side.
    private static void drawSign(Graphics2D graphics, Place place, boolean sideBySide, boolean backwards, double x, double y, double size) {
        Graphics2D g = (Graphics2D) graphics.create()
        g.translate(x, y)
        g.scale(size, size)
        if (sideBySide) g.transform(new java.awt.geom.AffineTransform(0, 1, 1, 0, 0, 0))
        if (backwards) g.scale(-1, 1)
        def shape = new Path2D.Double()
        if (place.sibling) {
            int up = place == Place.ABOVE ? -1 : 1
            shape.moveTo(-1, -0.75 * up); shape.lineTo(1, -0.75 * up); shape.lineTo(0, 0.9 * up)
        }
        else {
            g.setStroke(new BasicStroke(0.42f))
            def hook = new Path2D.Double()
            hook.moveTo(-0.8, 1); hook.lineTo(-0.8, -0.35); hook.lineTo(0.3, -0.35)
            g.draw(hook)
            shape.moveTo(0.1, -1.1); shape.lineTo(1.1, -0.35); shape.lineTo(0.1, 0.4)
        }
        shape.closePath()
        g.fill(shape)
        g.dispose()
    }
}

// The help: drawn keys with what they do; the action in force is lit up.
class KeyBar extends JComponent {
    List<Map> segments = []

    KeyBar(Font font) { setFont(font) }

    // what a letter does, here and in the search
    static List<Map> actions(ModifierKeys keys, boolean placeKeys) {
        int m = keys.action
        String now = ModifierKeys.name(m)
        String place = ModifierKeys.moves(m) || ModifierKeys.brings(m) ? ': ' + keys.place.text : ''
        [[text: 'go to'], [keys: ['Shift'], text: 'add'], [keys: ['Ctrl'], text: 'move to'], [keys: ['Ctrl', 'Ctrl'], text: 'bring here'],
         [keys: ['Alt'], text: 'connect']].collect { it.text == now ? it + [text: now + place, fill: ModifierKeys.color(m)] : it } +
                (!placeKeys ? [] : [[keys: [','], text: keys.place.after(KeyEvent.VK_COMMA).text, rule: true],
                                    [keys: ['.'], text: keys.place.after(KeyEvent.VK_PERIOD).text]])
    }

    static int height(Component c, Font font) { (c.getFontMetrics(font).getHeight() * 1.9) as int }

    // The font, or a smaller one if the line would be wider than the room.
    static Font fitting(Component c, Font font, List<Map> segments, int room) {
        int w = draw(null, c, font, segments, 0, 0)
        while (w > room && font.getSize2D() > 6) {
            // text does not shrink in exact proportion, so measure again
            font = font.deriveFont((float) (font.getSize2D() * Math.min(0.97, room / w)))
            w = draw(null, c, font, segments, 0, 0)
        }
        return font
    }

    // Returns the width; without a Graphics it only measures.
    static int draw(Graphics2D g, Component c, Font font, List<Map> segments, int left, int y) {
        Font bold = font.deriveFont(Font.BOLD), small = bold.deriveFont((float) (font.getSize2D() * 0.9f))
        FontMetrics keyMetrics = c.getFontMetrics(small)
        int gap = Math.round(font.getSize2D() * 0.45f), h = height(c, font), x = left
        int keyHeight = keyMetrics.getHeight() + gap.intdiv(2)
        segments.each { segment ->
            Font textFont = segment.fill ? bold : font
            FontMetrics fm = c.getFontMetrics(textFont)
            List<Integer> keyWidths = (segment.keys ?: []).collect { Math.max(keyMetrics.stringWidth(it) + 2 * gap, keyHeight) }
            int w = 4 * gap + fm.stringWidth(segment.text) + (keyWidths.sum() ?: 0) + keyWidths.size() * gap
            if (g != null) {
                if (segment.fill) {
                    g.setColor(segment.fill)
                    g.fillRect(x, y, w, h)
                }
                if (segment.rule) {
                    g.setColor(new Color(0xcf, 0xca, 0xbb))
                    g.fillRect(x, y, 1, h)
                }
                int at = x + 2 * gap, top = y + (h - keyHeight).intdiv(2)
                keyWidths.eachWithIndex { keyWidth, i ->
                    g.setColor(new Color(0x6d, 0x6a, 0x60))
                    g.fillRoundRect(at, top, keyWidth, keyHeight, gap, gap)
                    g.setColor(Color.WHITE)
                    g.fillRoundRect(at + 1, top + 1, keyWidth - 2, keyHeight - 3, gap, gap)
                    g.setColor(Color.BLACK)
                    g.setFont(small)
                    g.drawString(segment.keys[i], at + (keyWidth - keyMetrics.stringWidth(segment.keys[i])).intdiv(2),
                            top + (keyHeight - 1 - keyMetrics.getHeight()).intdiv(2) + keyMetrics.getAscent())
                    at += keyWidth + gap
                }
                g.setColor(Color.BLACK)
                g.setFont(textFont)
                g.drawString(segment.text, at, y + (h - fm.getHeight()).intdiv(2) + fm.getAscent())
            }
            x += w
        }
        return x - left
    }

    @Override
    Dimension getPreferredSize() { new Dimension(draw(null, this, getFont(), segments, 0, 0), height(this, getFont())) }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setColor(Color.WHITE)
        g.fillRect(0, 0, getWidth(), getHeight())
        Font used = KeyBar.fitting(this, getFont(), segments, getWidth())
        draw(g, this, used, segments, 0, (getHeight() - height(this, used)).intdiv(2))
        g.setColor(new Color(0xdd, 0xdd, 0xdd))
        g.fillRect(0, 0, getWidth(), 1)
        g.dispose()
    }
}

// The digits lie outside the map, so they need a layer of their own.
class MarkLayer extends JComponent {
    private final JumpHints jump
    MarkLayer(JumpHints jump) { this.jump = jump; setOpaque(false) }

    @Override
    boolean contains(int x, int y) { false }

    @Override
    protected void paintComponent(Graphics graphics) {
        if (jump.mapView == null) return
        Graphics2D g = (Graphics2D) graphics.create()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.round(JumpHints.LABEL_SIZE * UITools.FONT_SCALE_FACTOR) as int))
        FontMetrics fm = getFontMetrics(g.getFont())
        int pad = Math.round(fm.getAscent() * 0.3f), h = fm.getAscent() + fm.getDescent()
        int freeFrom = 0
        jump.marks().each { String label, Component button ->
            Rectangle r = SwingUtilities.convertRectangle(button.getParent(), button.getBounds(), this)
            int left = r.@x > freeFrom ? freeFrom : 0
            freeFrom = r.@x + r.@width
            if (!label.startsWith(jump.typed)) return
            String text = label.substring(jump.typed.length())
            int w = Math.max(fm.stringWidth(text) + 2 * pad, h)
            // in place of the icon; a wider label goes on into the gap before it, to leave the names readable
            Rectangle icon = new Rectangle(), name = new Rectangle()
            Insets insets = button.getInsets()
            Rectangle inside = new Rectangle(r.@x + insets.@left, r.@y + insets.@top,
                    r.@width - insets.@left - insets.@right, r.@height - insets.@top - insets.@bottom)
            SwingUtilities.layoutCompoundLabel(button, button.getFontMetrics(button.getFont()), button.getText(), button.getIcon(),
                    button.getVerticalAlignment(), button.getHorizontalAlignment(), button.getVerticalTextPosition(),
                    button.getHorizontalTextPosition(), inside, icon, name, button.getIconTextGap())
            if (!icon.isEmpty()) {
                g.setColor(button.getParent().getBackground())
                g.fill(icon)
            }
            int x = Math.max(left, Math.min((int) (icon.getCenterX() - w / 2), name.@x - w - pad.intdiv(2)))
            int y = (int) (r.getCenterY() - h / 2)
            g.setColor(ModifierKeys.color(jump.modifiers))
            g.fillRoundRect(x, y, w, h, pad * 2, pad * 2)
            g.setColor(new Color(0x33, 0x2b, 0x00))
            g.drawRoundRect(x, y, w - 1, h - 1, pad * 2, pad * 2)
            g.setColor(Color.BLACK)
            g.drawString(text, x + (w - fm.stringWidth(text)).intdiv(2), y + fm.getAscent())
        }
        g.dispose()
    }
}

// Undoing the first arrow and noticing clicks need more than Freeplane allows to scripts by default.
def allowed = {
    try {
        System.getSecurityManager()?.checkPermission(new AWTPermission('listenToAllAWTEvents'))
        System.getSecurityManager()?.checkPermission(new ReflectPermission('suppressAccessChecks'))
        return true
    } catch (SecurityException e) {
        return false
    }
}

def running = UIManager.get(JumpHints.KEY)
if (running != null) {
    running.uninstall()
    UIManager.put(JumpHints.KEY, null)
    Controller.currentController.viewController.out('Jump hints: off')
}
else if (!allowed()) {
    UITools.informationMessage("""NodeJumpHints needs more permissions than scripts have now.

In Preferences, Plugins, Scripting, select all four of these, then run the script again:

  Permit file/read operations
  Permit file/write operations
  Permit network operations
  Permit to execute other applications""")
}
else {
    def file = new File(c.userDirectory, 'nodeJumpHints.log')
    def hints = new JumpHints(log: file.exists() ? file : null)
    hints.install()
    UIManager.put(JumpHints.KEY, hints)
    Controller.currentController.viewController.out('Jump hints: on (Left + Right together, or Ctrl + E)')
}
