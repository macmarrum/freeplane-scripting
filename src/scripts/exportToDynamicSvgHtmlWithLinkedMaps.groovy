// SPDX-FileCopyrightText: 2026 macmarrum (at) outlook (dot) ie
// SPDX-License-Identifier: GPL-3.0-or-later
// @ExecutionModes({ON_SINGLE_NODE="/menu_bar/Mac1/Export"})
/*
 * Exports the current mind map and recursively exports maps linked through
 * node.link as Dynamic SVG (HTML) files to a selected directory.
 * All files are placed in that directory, keeping links relative and
 * same-directory. Temporary copies are used to rewrite links.
 *
 * Export basenames can end with a 10-character hash of the canonical mind-map
 * path. This keeps names stable when duplicate basenames are encountered.
 */

import org.freeplane.api.Controller
import org.freeplane.api.MindMap
import org.freeplane.api.Node
import org.freeplane.core.ui.components.UITools
import org.freeplane.features.map.NodeModel

import javax.swing.JFileChooser
import javax.swing.JOptionPane
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest

/// Set to `true` to ensure stable filenames, e.g. for web publishing
final ALWAYS_ADD_HASH_TO_EXPORT_BASENAME = false

c = c as Controller
node = node as Node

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

static def isMindMap(File file) {
    return file != null && file.name.toLowerCase().endsWith('.mm') && file.exists()
}

static String composeExportStem(File mindMapFile, boolean addHash) {
    def stem = mindMapFile.name.replaceAll(/(?i)\.mm$/, '')
    return addHash ? "${stem}-${calcMindMapPathHash(mindMapFile, 10)}" : stem
}

static String askForExportBasenameStrategy(String duplicateFileNames) {
    def choices = ['Duplicate filenames only', 'All filenames', 'Abort export'] as Object[]
    def selected = JOptionPane.showOptionDialog(
            UITools.currentFrame,
            "Mind maps with duplicate filenames were found:\n\n${duplicateFileNames}\n\nHow should export basenames be handled?",
            'Export To Dynamic SVG (HTML)',
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.QUESTION_MESSAGE,
            null,
            choices,
            choices[0])
    switch (selected) {
        case 0: return 'DUPLICATES_ONLY'
        case 1: return 'ALL'
        default: return 'ABORT'
    }
}

static String calcMindMapPathHash(File mindMapFile, int hashLength) {
    def canonicalPath = mindMapFile.canonicalFile.absolutePath
    def digest = MessageDigest.getInstance('SHA-256')
            .digest(canonicalPath.getBytes(StandardCharsets.UTF_8))
    def hex = new StringBuilder(hashLength)
    for (int i = 0; i < digest.length && hex.length() < hashLength; i++) {
        hex.append(String.format('%02x', digest[i] & 0xff))
    }
    return hex.toString()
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

static boolean hasMindMapLinks(MindMap mindMap) {
    for (n in mindMap.root.findAll()) {
        if (isMindMap(n.link.file)) {
            return true
        }
    }
    return false
}

def closeIfNotInitiallyOpen = { MindMap mindMap ->
    if (!initiallyOpenMindmaps.contains(mindMap)) {
        mindMap.close(FORCE, ALLOW_INTERACTIONS)
    }
}

def openMindMap = { File mindMapFile, boolean force = false ->
    def canonicalFile = mindMapFile.canonicalFile
    def alreadyOpen = false
    if (!force) {
        alreadyOpen = c.openMindMaps.find { MindMap mm ->
            mm.file != null && mm.file.canonicalFile == canonicalFile
        }
    }
    return alreadyOpen ?: c.mapLoader(canonicalFile).withView().mindMap
}

// Preflight the complete reachable graph before changing any files.
def discoveredMindMaps = new LinkedHashMap<String, MindMap>()
def discoverMindMaps
discoverMindMaps = { MindMap mindMap ->
    def mindMapFile = mindMap.file
    if (mindMapFile == null) return null

    def canonicalFile = mindMapFile.canonicalFile
    def key = canonicalFile.absolutePath
    if (discoveredMindMaps.containsKey(key)) return null

    discoveredMindMaps[key] = mindMap
    mindMap.root.findAll().each { Node linkedNode ->
        def linkedFile = linkedNode.link.file
        if (isMindMap(linkedFile)) {
            discoverMindMaps(openMindMap(linkedFile))
        }
    }
    return mindMap
}

discoverMindMaps(node.mindMap)

// One Save-all decision covers every unsaved map in the graph.
def unsavedMindMapsWithLinks = discoveredMindMaps.values().findAll { !it.isSaved() && hasMindMapLinks(it) }
if (unsavedMindMapsWithLinks) {
    def names = unsavedMindMapsWithLinks.collect { it.file?.name ?: it.name }.join('\n        ')
    def choice = showConfirmDialog("""
        The following mind maps have unsaved changes:

        ${names}

        Save all and continue?""".stripIndent(true), JOptionPane.QUESTION_MESSAGE, JOptionPane.YES_NO_OPTION)
    if (choice != JOptionPane.YES_OPTION) {
        discoveredMindMaps.values().each { closeIfNotInitiallyOpen(it) }
        return
    }

    unsavedMindMapsWithLinks.each { MindMap mindMap ->
        mindMap.save(false)
    }
    def stillUnsaved = unsavedMindMapsWithLinks.findAll { !it.isSaved() }
    if (stillUnsaved) {
        def stillUnsavedNames = stillUnsaved.collect { it.file?.name ?: it.name }.join('\n        ')
        showConfirmDialog("""
            These mind maps could not be saved:

            ${stillUnsavedNames}

            Export cancelled.""".stripIndent(true), JOptionPane.ERROR_MESSAGE)
        discoveredMindMaps.values().each { closeIfNotInitiallyOpen(it) }
        return
    }
}

// Detect duplicate basenames among discovered mind maps
def basenameToFiles = [:].withDefault { [] }
discoveredMindMaps.values().each { MindMap mindMap ->
    def file = mindMap.file
    if (file) {
        def stem = file.name.replaceAll(/(?i)\.mm$/, '').toLowerCase()
        basenameToFiles[stem] << file
    }
}
def duplicateBasenameEntries = basenameToFiles.findAll { it.value.size() > 1 }

def exportBasenameStrategy
if (ALWAYS_ADD_HASH_TO_EXPORT_BASENAME) {
    exportBasenameStrategy = 'ALL'
} else if (duplicateBasenameEntries) {
    def duplicateFileNames = duplicateBasenameEntries.collect { k, v ->
        v.collect { it.name }.join(', ')
    }.join('\n')
    def strategy = askForExportBasenameStrategy(duplicateFileNames)
    if (strategy == 'ABORT') {
        discoveredMindMaps.values().each { closeIfNotInitiallyOpen(it) }
        return
    }
    exportBasenameStrategy = strategy
} else {
    exportBasenameStrategy = 'DUPLICATES_ONLY'
}

// Select a directory and ask once whether all existing exports may be overwritten.
def exportDirectory = null
while (true) {
    exportDirectory = askForDirectory(exportDirectory ?: node.mindMap.file.parentFile)
    if (!exportDirectory) {
        discoveredMindMaps.values().each { closeIfNotInitiallyOpen(it) }
        return
    }

    def existingHtmlFiles = discoveredMindMaps.values().collect { MindMap mindMap ->
        def file = mindMap.file
        def stem = file.name.replaceAll(/(?i)\.mm$/, '')
        def addHash = (exportBasenameStrategy == 'ALL') ||
                (exportBasenameStrategy == 'DUPLICATES_ONLY' && basenameToFiles[stem.toLowerCase()].size() > 1)
        new File(exportDirectory, "${composeExportStem(file, addHash)}.html")
    }.findAll { it.exists() }.unique()

    if (!existingHtmlFiles) break

    def displayedFiles = existingHtmlFiles.take(20).collect { it.name }.join('\n        ')
    def more = existingHtmlFiles.size() > 20 ? "\n  ... and ${existingHtmlFiles.size() - 20} more" : ''
    def choice = showConfirmDialog("""
        Existing exported HTML files would be overwritten:

        ${displayedFiles}${more}

        Yes = overwrite all
        No = choose another directory
        Cancel = cancel export""".stripIndent(true), JOptionPane.QUESTION_MESSAGE, JOptionPane.YES_NO_CANCEL_OPTION)

    if (choice == JOptionPane.YES_OPTION) break
    if (choice == JOptionPane.CANCEL_OPTION || choice == JOptionPane.CLOSED_OPTION) {
        discoveredMindMaps.values().each { closeIfNotInitiallyOpen(it) }
        return
    }
}

def exportedMindMapFiles = []
def exportRecursively
exportRecursively = { MindMap mindMap ->
    def mindMapFile = mindMap.file
    def mindMapFileCanonAbs = mindMapFile.canonicalFile.absolutePath
    if (mindMapFileCanonAbs in exportedMindMapFiles) return

    def stem = mindMapFile.name.replaceAll(/(?i)\.mm$/, '')
    def addHash = (exportBasenameStrategy == 'ALL') ||
            (exportBasenameStrategy == 'DUPLICATES_ONLY' && basenameToFiles[stem.toLowerCase()].size() > 1)
    def mindMapFileStem = composeExportStem(mindMapFile, addHash)
    def htmlFile = new File(exportDirectory, "${mindMapFileStem}.html")

    def tempMindMap = null
    def tempMindMapFile = null
    try {
        if (hasMindMapLinks(mindMap)) {
            tempMindMapFile = new File(mindMapFile.parent, "${mindMapFileStem}-${UUID.randomUUID()}.mm")
            Files.copy(mindMapFile.toPath(), tempMindMapFile.toPath())
            tempMindMap = c.mapLoader(tempMindMapFile).withView().mindMap

            tempMindMap.root.findAll().each { Node linkedNode ->
                def linkedFile = linkedNode.link.file
                if (isMindMap(linkedFile)) {
                    def linkedStem = linkedFile.name.replaceAll(/(?i)\.mm$/, '')
                    def linkedAddHash = (exportBasenameStrategy == 'ALL') ||
                            (exportBasenameStrategy == 'DUPLICATES_ONLY' && basenameToFiles[linkedStem.toLowerCase()].size() > 1)
                    def linkedExportStem = composeExportStem(linkedFile, linkedAddHash)
                    linkedNode.link.uri = new URI(null, "${linkedExportStem}.mm", null)
                }
            }
        }

        c.export(tempMindMap ?: mindMap, htmlFile, EXPORT_TYPE_DESCR, OVERWRITE)
    } finally {
        if (tempMindMap) {
            tempMindMap.close(FORCE, ALLOW_INTERACTIONS)
        }
        if (tempMindMapFile) {
            tempMindMapFile.delete()
        }
        exportedMindMapFiles << mindMapFileCanonAbs
    }

    mindMap.root.findAll().each { Node linkedNode ->
        def linkedFile = linkedNode.link.file
        if (isMindMap(linkedFile)) {
            def linkedMindMap = openMindMap(linkedFile, FORCE)
            exportRecursively(linkedMindMap)
        }
    }
}

try {
    exportRecursively(node.mindMap)
} finally {
    discoveredMindMaps.values().each { closeIfNotInitiallyOpen(it) }
}
