// SPDX-FileCopyrightText: 2026 macmarrum (at) outlook (dot) ie
// SPDX-License-Identifier: GPL-3.0-or-later
// @ExecutionModes({ON_SINGLE_NODE="/menu_bar/Mac1/Export"})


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
def me = new File(sourceUri)

c = c as Controller
node = node as Node

def exportDirectory = askForDirectory(node.mindMap.file.parentFile)
if (!exportDirectory) return

def tempDirectory = Files.createTempDirectory(me.name)

final INITIALLY_OPEN_MINDMAPS = c.openMindMaps

final EXPORT_TYPE_DESCR = 'Dynamic SVG (HTML) (.html)'
final OVERWRITE = true

def composeHtmlFile = { String mindMapFileName ->
    return new File("${exportDirectory}/${mindMapFileName.replaceAll(/\.mm$/, '')}.html")
}

final TITLE = 'Export To Dynamic SVG (HTML)'
def showConfirmDialog = { String message, int messageType = JOptionPane.ERROR_MESSAGE ->
    NodeModel nodeModel = node.delegate
    UITools.showConfirmDialog(nodeModel, message, TITLE, JOptionPane.CLOSED_OPTION, messageType)
}

def exportedMindMapFiles = []
def exportRecursively
exportRecursively = { MindMap mindMap ->
    final FORCE = true
    final ALLOW_INTERACTIONS = true
    final mindMapFile = mindMap.file
    if (mindMapFile !in exportedMindMapFiles) {
        def htmlFile = composeHtmlFile(mindMap.name)
        if (htmlFile.exists()) {
            showConfirmDialog("File `${htmlFile}` already exists.\nSkipping `${mindMapFile}`", JOptionPane.WARNING_MESSAGE)
            return
        }
        def tempMindMap = null
        try {
            if (mindMap.root.find { isMindMap(it.link.file) }) {
                if (!mindMap.isSaved()) {
                    def choice = showConfirmDialog("Mind map `${mindMap.name}` must be saved before exporting.\nSave it now?", JOptionPane.QUESTION_MESSAGE)
                    if (choice == JOptionPane.OK_OPTION) mindMap.save(ALLOW_INTERACTIONS)
                }
                if (!mindMap.isSaved()) {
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
            exportedMindMapFiles << mindMapFile
            if (tempMindMap) {
                tempMindMap.close(FORCE, ALLOW_INTERACTIONS)
            }
        }
    }
    mindMap.root.findAll().each {
        def file = it.link.file
        if (isMindMap(file) && file !in exportedMindMapFiles) {
            exportRecursively(c.mapLoader(file).withView().mindMap)
        }
    }
    if (!INITIALLY_OPEN_MINDMAPS.contains(mindMap)) {
        mindMap.close(FORCE, ALLOW_INTERACTIONS)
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
