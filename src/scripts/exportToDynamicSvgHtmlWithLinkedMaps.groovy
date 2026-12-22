// SPDX-FileCopyrightText: 2026 macmarrum (at) outlook (dot) ie
// SPDX-License-Identifier: GPL-3.0-or-later
// @ExecutionModes({ON_SINGLE_NODE="/menu_bar/Mac1/Export"})
/*
 * Exports the current mind map as Dynamic SVG (HTML) to a selected exportDirectory.
 * Recursively exports each linked (via node.link) mind map to the exportDirectory,
 * flattening any directory structure of mind-map relations,
 * so that links are always relative and same-directory.
 * To rewrite links, uses tempDirectory for mind maps' copies.
 * Any mind map whose file name (basename) was already exported,
 * e.g. from a different directory, is skipped.
 */
import groovy.transform.SourceURI
import org.freeplane.api.Controller
import org.freeplane.api.MindMap
import org.freeplane.api.Node
import org.freeplane.core.ui.components.UITools
import org.freeplane.features.map.NodeModel

import javax.swing.JFileChooser
import javax.swing.JOptionPane
import java.nio.file.Files
import java.nio.file.Paths

@SourceURI
URI sourceUri
final me = new File(sourceUri)

c = c as Controller
node = node as Node

final exportDirectory = askForDirectory(node.mindMap.file.parentFile)
if (!exportDirectory) return

final tempDirectory = Files.createTempDirectory(me.name)

final initiallyOpenMindmaps = c.openMindMaps

final EXPORT_TYPE_DESCR = 'Dynamic SVG (HTML) (.html)'
final OVERWRITE = true
final FORCE = true
final ALLOW_INTERACTIONS = true

final TITLE = 'Export To Dynamic SVG (HTML)'
def showConfirmDialog = { String message, int messageType = JOptionPane.ERROR_MESSAGE ->
    NodeModel nodeModel = node.delegate
    UITools.showConfirmDialog(nodeModel, message, TITLE, JOptionPane.CLOSED_OPTION, messageType)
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
        def htmlFile = new File("${exportDirectory}/${mindMapFile.name.replaceAll(/\.mm$/, '')}.html")
        if (htmlFile.exists()) {
            showConfirmDialog("File `${htmlFile}` already exists.\nSkipping `${mindMapFile}`\nand its linked mind maps.", JOptionPane.WARNING_MESSAGE)
            closeIfNotInitiallyOpen(mindMap)
            return
        }
        def tempMindMap = null
        try {
            if (mindMap.root.find { isMindMap(it.link.file) }) {
                if (!mindMap.isSaved()) {
                    def choice = showConfirmDialog("Mind map `${mindMap.name}` must be saved before exporting.\nSave it now?", JOptionPane.QUESTION_MESSAGE)
                    if (choice == JOptionPane.OK_OPTION) {
                        mindMap.save(ALLOW_INTERACTIONS)
                    }
                }
                if (!mindMap.isSaved()) {
                    closeIfNotInitiallyOpen(mindMap)
                    return
                } else {
                    def tempMindMapFile = Files.copy(mindMapFile.toPath(), Paths.get(tempDirectory.toString(), mindMapFile.name)).toFile()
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

try {
    exportRecursively(node.mindMap)
} finally {
    tempDirectory.deleteDir()
}
