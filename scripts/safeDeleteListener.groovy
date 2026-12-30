// Copyright (C) 2026  euu2021 (Github)
// SPDX-License-Identifier: GPL-2.0-or-later
// Version: 1.2

/***
 * Asks for confirmation when a deletion is probably a mistake: when more than 20 nodes go at
 * once, or when any of the nodes being deleted carries a protected tag. "Cancel" keeps the
 * nodes. Both the threshold and the list of protected tags are set in the code below.
 *
 * It only does something if it is running, so it has to be started automatically: register
 * it in whatever runs your scripts at startup.
 *
 * How "Cancel" works: Freeplane tells listeners that a node is about to be deleted, but gives
 * them no way to refuse. So the question is asked right after the deletion, and "Cancel" undoes
 * it. That is why the nodes are already gone from the map while the dialog is open.
 *
 * CHANGELOG
 * ---------
 *   1.2 (2026-12-30)
 *       The warning can now be cancelled, which brings the nodes back.
 *       There is a single dialog per deletion, instead of one per selected branch plus one
 *       per protected node, and the threshold now applies to the total of the deletion.
 *       Running the script again replaces the listener instead of adding a second one.
 *   1.1 (2026-07-26)
 *       The "//init" marker line was removed. Which scripts start automatically is now
 *       declared by the tool that starts them, not by a marker inside the file. If you
 *       were relying on initScriptsTool finding that marker, add this script to your
 *       autostart list instead.
 *   1.0 (2026-07-26)
 *       First versioned release. Earlier history is in the repository log.
 */

import org.freeplane.core.ui.components.UITools
import org.freeplane.core.undo.IUndoHandler
import org.freeplane.features.map.IMapChangeListener
import org.freeplane.features.map.MapModel
import org.freeplane.features.map.NodeDeletionEvent
import org.freeplane.features.map.NodeModel
import org.freeplane.features.mode.Controller
import org.freeplane.plugin.script.proxy.ProxyFactory

import javax.swing.JOptionPane
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.UIManager

int maxNodesWithoutWarning = 20 //Put here the maximum number of nodes that can be deleted without a warning.
List<String> protectedTags = ["repetitivo", "protected", "niver"] //Put here the tags that you want to protect. If you put just the subcategory (eg, "bbb", when the complete tag is "aaa::bbb"), it will be protected.

/** Everything deleted from one map by one user action. */
class DeletionBatch {
    MapModel map
    String origin                                    // 'edit', 'undo' or 'redo'
    Set<NodeModel> branches = new LinkedHashSet<>()  // the nodes that were deleted directly
    Set<NodeModel> allNodes = new LinkedHashSet<>()  // the same, plus their descendants
    List<String> branchTexts = []
    List<String> protectedTexts = []

    boolean isStillDeleted() { branches.any { it.parentNode == null } }
}

class SafeDeleteMapListener implements IMapChangeListener {
    static final int MAX_LISTED = 5
    static final int MAX_TEXT_LENGTH = 60

    int maxNodesWithoutWarning
    List<String> protectedTags
    private Map<MapModel, DeletionBatch> pending = new IdentityHashMap<>()

    @Override
    void onPreNodeDelete(NodeDeletionEvent event) {
        MapModel map = event.node.map
        String origin = originOfDeletion(map)
        if (origin == 'rollback') return

        DeletionBatch batch = pending.get(map)
        if (batch == null) {
            batch = new DeletionBatch(map: map, origin: origin)
            pending.put(map, batch)
            // Runs when the whole deletion is over, however many nodes were selected.
            SwingUtilities.invokeLater { review(map) }
        }
        collect(event.node, batch)
    }

    /** Ctrl+Z on a paste, or redoing a deletion, deletes nodes too: cancelling needs the opposite step. */
    private String originOfDeletion(MapModel map) {
        if (!map.getExtension(IUndoHandler)?.isUndoActionRunning()) return 'edit'
        def frame = new Throwable().stackTrace.find {
            it.className.endsWith('.UndoHandler') && it.methodName in ['undo', 'redo', 'rollback']
        }
        return frame?.methodName ?: 'rollback'
    }

    private void collect(NodeModel branch, DeletionBatch batch) {
        if (!batch.branches.add(branch)) return
        batch.branchTexts << describe(branch)
        Deque<NodeModel> toVisit = new ArrayDeque<>([branch])
        while (!toVisit.isEmpty()) {
            NodeModel node = toVisit.pop()
            if (batch.allNodes.add(node) && ProxyFactory.createNode(node, null).tags.containsAnyCategory(protectedTags))
                batch.protectedTexts << describe(node)
            node.children.each { toVisit.push(it) }
        }
    }

    private String describe(NodeModel node) {
        String text = (ProxyFactory.createNode(node, null).plainText ?: '').replaceAll(/\s+/, ' ').trim()
        if (text.isEmpty()) return '(no text)'
        return text.length() > MAX_TEXT_LENGTH ? text.substring(0, MAX_TEXT_LENGTH) + '...' : text
    }

    private void review(MapModel map) {
        IUndoHandler undoHandler = map.getExtension(IUndoHandler)
        if (undoHandler != null && undoHandler.transactionLevel > 0) {
            // A script is still being committed as one undo step; wait until it is.
            Timer retry = new Timer(50, { review(map) })
            retry.repeats = false
            retry.start()
            return
        }
        DeletionBatch batch = pending.remove(map)
        // Nodes that are back in the map were moved, not deleted.
        if (batch == null || !batch.isStillDeleted()) return
        if (batch.allNodes.size() <= maxNodesWithoutWarning && batch.protectedTexts.isEmpty()) return

        if (!confirmed(batch)) restore(batch, undoHandler)
    }

    private boolean confirmed(DeletionBatch batch) {
        int count = batch.allNodes.size()
        String message = (count == 1 ? 'Delete 1 node?' : "Delete ${count} nodes?") +
                '\n\n' + listed(batch.branchTexts)
        if (!batch.protectedTexts.isEmpty())
            message += '\n\nWith a protected tag:\n' + listed(batch.protectedTexts)
        Object[] options = ['Delete', 'Cancel']
        int answer = JOptionPane.showOptionDialog(UITools.getCurrentFrame(), message, 'Safe delete',
                JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options[1])
        return answer == 0   // Esc and the close button count as Cancel
    }

    private String listed(List<String> texts) {
        String list = texts.take(MAX_LISTED).collect { '  - ' + it }.join('\n')
        return texts.size() > MAX_LISTED ? list + "\n  ... and ${texts.size() - MAX_LISTED} more" : list
    }

    private void restore(DeletionBatch batch, IUndoHandler undoHandler) {
        if (batch.origin == 'undo') {
            undoHandler?.redo()
        } else {
            while (batch.isStillDeleted() && undoHandler?.canUndo()) undoHandler.undo()
            // Otherwise Ctrl+Y would repeat the deletion that was just cancelled.
            if (batch.origin == 'edit') undoHandler?.resetRedo()
        }
        if (batch.isStillDeleted())
            JOptionPane.showMessageDialog(UITools.getCurrentFrame(),
                    'The deletion could not be cancelled.', 'Safe delete', JOptionPane.ERROR_MESSAGE)
    }
}

def mapController = Controller.currentModeController.mapController
def previous = UIManager.get('safeDeleteListener.instance')
if (previous != null) mapController.removeMapChangeListener(previous as IMapChangeListener)

def listener = new SafeDeleteMapListener(maxNodesWithoutWarning: maxNodesWithoutWarning, protectedTags: protectedTags)
mapController.addMapChangeListener(listener)
UIManager.put('safeDeleteListener.instance', listener)
