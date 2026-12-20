// SPDX-FileCopyrightText: 2026 macmarrum (at) outlook (dot) ie
// SPDX-License-Identifier: GPL-3.0-or-later
// @ExecutionModes({ON_SINGLE_NODE="/menu_bar/Mac1/Edit"})


import groovy.text.SimpleTemplateEngine
import io.github.macmarrum.freeplane.SyncEditWorker
import org.freeplane.api.Controller
import org.freeplane.api.Node
import org.freeplane.core.ui.components.UITools
import org.freeplane.features.map.NodeModel

import javax.swing.*
import java.awt.*
import java.awt.event.ActionEvent
import java.awt.event.ActionListener
import java.awt.event.KeyEvent
import java.util.List

import static io.github.macmarrum.freeplane.SyncEditWorker.NodePart

////// Configuration start //////

// Set it to a full path if need be, e.g. 'C:\\Program Files\\MarkText\\marktext.exe'
final MARKTEXT_COMMAND = 'marktext'

// When set to true, Freeplane will wait for MarkText to exit.
// When false, a SyncEditWorker will be executed to synchronize the changes made in MarkText with the node part in Freeplane, and vice versa.
final WAIT_FOR_MARKTEXT_TO_EXIT = false

final USE_SINGLE_TEMP_FILE_PER_MIND_MAP = false

// If USE_SINGLE_TEMP_FILE_PER_MIND_MAP, MarkText can be launched only once if need be
final EXECUTE_MARKTEXT_ONLY_ONCE_PER_MIND_MAP = false

// When more than one Markdown-typed node part is found, the selection buttons will be displayed in this order.
// Remove or comment the ones to be ignored.
final NODE_PARTS_TO_BE_SEARCHED_FOR_MARKDOWN = [
        NodePart.CORE,
        NodePart.DETAILS,
        NodePart.NOTE,
]

// When true, the buttons for node parts with empty content will be displayed after the buttons for node parts with non-empty content.
// When false, the order of NODE_PARTS_TO_BE_SEARCHED_FOR_MARKDOWN will be preserved.
final BUTTONS_FOR_EMPTY_PARTS_LAST = true

// When false, the button mnemonic letter is underlined only when Alt is pressed.
final BUTTON_MNEMONIC_ALWAYS_VISIBLE = true

// The template used to generate a Markdown header that is prepended to the node-part-related text in the temporary file
// and removed when the text is read back from the temporary file. The template has access to node, nodePart, and tempFile.
// Set to null to disable the Markdown header.
//final MARKDOWN_HEADER_TEMPLATE = new SimpleTemplateEngine().createTemplate(':: ${nodePart.name()}  [${node.id}](${node.mindMap.file.toURI()}#${node.id}) ::\n---\n')
final MARKDOWN_HEADER_TEMPLATE = null

////// Configuration end //////


node = node as Node
c = c as Controller

final TITLE = 'Edit Markdown in MarkText'
def showConfirmDialog = { String message, int messageType = JOptionPane.ERROR_MESSAGE ->
    NodeModel nodeModel = node.delegate
    UITools.showConfirmDialog(nodeModel, message, TITLE, JOptionPane.CLOSED_OPTION, messageType)
}

static String chooseFromButtons(String title, List<String> labels, Frame owner, boolean mnemonicAlwaysVisible) {
    JDialog dialog = new JDialog(owner, title, true)
    String[] result = [null]

    JPanel panel = new JPanel(new GridLayout(labels.size(), 1, 0, 6))
    panel.border = BorderFactory.createEmptyBorder(12, 12, 12, 12)

    labels.each { String raw ->
        int amp = raw.indexOf('&')
        boolean hasKey = amp >= 0 && amp + 1 < raw.length()

        String plain = hasKey ? raw.substring(0, amp) + raw.substring(amp + 1) : raw
        int keyPos = hasKey ? amp : 0
        char keyChar = hasKey ? raw.charAt(amp + 1) : raw.charAt(0)
        String html
        if (mnemonicAlwaysVisible) {
            String before = plain.substring(0, keyPos)
            String key = plain.substring(keyPos, keyPos + 1)
            String after = plain.substring(keyPos + 1)
            html = "<html>${before}<u>${key}</u>${after}</html>"
        } else {
            html = plain
        }

        JButton button = new JButton(html)
        button.mnemonic = KeyEvent.getExtendedKeyCodeForChar(Character.toUpperCase(keyChar) as int)
        button.displayedMnemonicIndex = keyPos
        button.addActionListener({
            result[0] = plain
            dialog.dispose()
        } as ActionListener)
        panel.add(button)
    }

    JRootPane root = dialog.rootPane
    root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), 'cancel')
    root.actionMap.put('cancel', new AbstractAction() {
        @Override
        void actionPerformed(ActionEvent e) {
            dialog.dispose()
        }
    })

    dialog.contentPane.add(panel)
    dialog.defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
    dialog.pack()
    dialog.minimumSize = new Dimension(600, dialog.height)
    dialog.locationRelativeTo = owner
    dialog.visible = true  // blocks until disposed

    return result[0]
}

Map<NodePart, String> orderedNodePartToMarkdown = [:]
NODE_PARTS_TO_BE_SEARCHED_FOR_MARKDOWN.each { nodePart ->
    switch (nodePart) {
        case NodePart.CORE -> if (node.format == 'markdownPatternFormat') orderedNodePartToMarkdown[nodePart] = node.text ?: ''
        case NodePart.DETAILS -> if (node.detailsContentType == 'markdown') orderedNodePartToMarkdown[nodePart] = node.details?.text ?: ''
        case NodePart.NOTE -> if (node.noteContentType == 'markdown') orderedNodePartToMarkdown[nodePart] = node.note?.text ?: ''
    }
}
String text = null
NodePart nodePart = null
if (orderedNodePartToMarkdown.size() == 1) {
    nodePart = orderedNodePartToMarkdown.find { it.value != null }.key
    text = orderedNodePartToMarkdown[nodePart]
} else if (orderedNodePartToMarkdown.size() > 1) {
    if (BUTTONS_FOR_EMPTY_PARTS_LAST) {
        orderedNodePartToMarkdown = orderedNodePartToMarkdown.findAll { it.value } + orderedNodePartToMarkdown.findAll { !it.value }
    }
    List<String> labels = orderedNodePartToMarkdown.collect { it.key.label }
    def choice = chooseFromButtons(TITLE, labels, UITools.currentFrame, BUTTON_MNEMONIC_ALWAYS_VISIBLE)
    if (choice) {
        nodePart = choice as NodePart
        text = orderedNodePartToMarkdown[nodePart]
    } else {
        return
    }
}
if (!nodePart) {
    showConfirmDialog("No Markdown content found in the node parts: ${NODE_PARTS_TO_BE_SEARCHED_FOR_MARKDOWN*.name()}")
    return
}
def commandArgs = [MARKTEXT_COMMAND, '<tempFile>']
def singleTempFile = USE_SINGLE_TEMP_FILE_PER_MIND_MAP
def onlyOnce = EXECUTE_MARKTEXT_ONLY_ONCE_PER_MIND_MAP
def worker = SyncEditWorker.of(node.mindMap, commandArgs, singleTempFile).withData(node, nodePart, text, MARKDOWN_HEADER_TEMPLATE)
worker.executeCommand(onlyOnce)
if (WAIT_FOR_MARKTEXT_TO_EXIT) {
    worker.waitForCommandToComplete()
    def newText = worker.getTempFileTextWithHeaderStripped()
    if (newText != text) {
        worker.setNodePartText(newText)
    }
    worker.deleteTempFile()
} else {
    worker.startSync()
}
