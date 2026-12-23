// SPDX-FileCopyrightText: 2026 macmarrum (at) outlook (dot) ie
// SPDX-License-Identifier: GPL-3.0-or-later
// @ExecutionModes({ON_SINGLE_NODE="/menu_bar/Mac1/Export"})
/*
 * Exports the current mind map and recursively exports maps linked through
 * node.link as Dynamic SVG (HTML) files to a selected directory.
 * All files are placed in that directory, keeping links relative and
 * same-directory. Temporary copies are used to rewrite links.
 * Maps whose basename has already been exported can be overwritten when confirmed,
 * otherwise they are skipped. It's a precaution for maps
 * with the same filename in different directories.
 */

import org.freeplane.api.Controller
import org.freeplane.api.MindMap
import org.freeplane.api.Node
import org.freeplane.core.ui.components.UITools
import org.freeplane.features.map.NodeModel

import javax.swing.JFileChooser
import javax.swing.JOptionPane
import java.nio.file.Files

c = c as Controller
node = node as Node

final exportDirectory = askForDirectory(node.mindMap.file.parentFile)
if (!exportDirectory) return

final initiallyOpenMindmaps = c.openMindMaps

final EXPORT_TYPE_DESCR = 'Dynamic SVG (HTML) (.html)'
final OVERWRITE = true
final FORCE = true
final ALLOW_INTERACTIONS = true

final TITLE = 'Export To Dynamic SVG (HTML)'
def showConfirmDialog = { String message, int messageType = JOptionPane.ERROR_MESSAGE, int optionType = JOptionPane.CLOSED_OPTION ->
    NodeModel nodeModel = node.delegate
    UITools.showConfirmDialog(nodeModel, message, TITLE, optionType, messageType)
}

def closeIfNotInitiallyOpen = { MindMap mindMap ->
    if (!initiallyOpenMindmaps.contains(mindMap)) {
        mindMap.close(FORCE, ALLOW_INTERACTIONS)
    }
}

def processedMindMapFiles = []
def exportRecursively
exportRecursively = { MindMap mindMap ->
    final mindMapFile = mindMap.file
    if (mindMapFile !in processedMindMapFiles) {
        def mindMapFileStem = mindMapFile.name.replaceAll(/\.mm$/, '')
        def htmlFile = new File("${exportDirectory}/${mindMapFileStem}.html")
        if (htmlFile.exists()) {
            def choice = showConfirmDialog("""
                File `${htmlFile}` already exists.
                Overwrite it?
                'No' means skipping `${mindMapFile}`
                and its linked mind maps, if any.""".stripIndent(true), JOptionPane.QUESTION_MESSAGE, JOptionPane.OK_OPTION)
            if (choice != JOptionPane.OK_OPTION) {
                return
            }
        }
        def tempMindMap = null
        def tempMindMapFile = null
        try {
            if (mindMap.root.find { isMindMap(it.link.file) }) {
                if (!mindMap.isSaved()) {
                    def choice = showConfirmDialog("Mind map `${mindMap.name}` must be saved before exporting.\nSave it now?", JOptionPane.QUESTION_MESSAGE)
                    if (choice == JOptionPane.OK_OPTION) {
                        mindMap.save(ALLOW_INTERACTIONS)
                    }
                }
                if (!mindMap.isSaved()) {
                    return
                } else {
                    tempMindMapFile = new File(mindMapFile.parent, "${mindMapFileStem}-${UUID.randomUUID()}.mm")
                    Files.copy(mindMapFile.toPath(), tempMindMapFile.toPath())
                    // println ":: copied to ${tempMindMapFile.path}"
                    tempMindMap = c.mapLoader(tempMindMapFile).withView().mindMap
                    tempMindMap.root.findAll().each { Node n ->
                        def file = n.link.file
                        if (isMindMap(file)) {
                            def relativeUri = new URI(null, file.name, null)
                            n.link.uri = relativeUri
                            // println ">> relativeUri: ${n.link.file} → ${relativeUri}"
                        }
                    }
                }
            }
            c.export(tempMindMap ?: mindMap, htmlFile, EXPORT_TYPE_DESCR, OVERWRITE)
        } finally {
            processedMindMapFiles << mindMapFile
            if (tempMindMap) {
                tempMindMap.close(FORCE, ALLOW_INTERACTIONS)
            }
            if (tempMindMapFile) {
                tempMindMapFile.delete()
            }
        }
    }
    mindMap.root.findAll().each {
        def linkedFile = it.link.file
        if (linkedFile !in processedMindMapFiles && isMindMap(linkedFile)) {
            def linkedMindMap = c.mapLoader(linkedFile).withView().mindMap
            try {
                exportRecursively(linkedMindMap)
            } finally {
                closeIfNotInitiallyOpen(linkedMindMap)
            }
        }
    }
}

static def isMindMap(File file) {
    return file != null && file.name.endsWith('.mm') && file.exists()
}

static File askForDirectory(File suggestedFile = null) {
    final fileChooser = new JFileChooser()
    fileChooser.fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
    fileChooser.multiSelectionEnabled = false
    if (suggestedFile)
        fileChooser.selectedFile = suggestedFile
    final returnVal = fileChooser.showOpenDialog(null)
    if (returnVal != JFileChooser.APPROVE_OPTION) {
        return
    }
    return fileChooser.getSelectedFile()
}

exportRecursively(node.mindMap)
