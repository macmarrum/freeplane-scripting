// SPDX-FileCopyrightText: 2026 macmarrum (at) outlook (dot) ie
// SPDX-License-Identifier: GPL-3.0-or-later
// Inspired by: aaa1386 (MarkTextLiveBridge https://github.com/freeplane/freeplane/discussions/3047)
package io.github.macmarrum.freeplane

import groovy.text.Template
import org.freeplane.api.MindMap
import org.freeplane.api.Node
import org.freeplane.api.NodeChangeListener
import org.freeplane.api.NodeChanged
import org.freeplane.core.extension.IExtension
import org.freeplane.features.map.INodeSelectionListener
import org.freeplane.features.map.MapController
import org.freeplane.features.map.NodeModel
import org.freeplane.features.mode.Controller

import javax.swing.SwingUtilities
import java.nio.file.FileSystems
import java.nio.file.StandardWatchEventKinds
import java.nio.file.WatchService


/**
 * A per-mind-map-singleton worker that creates a temporary file and can use it to synchronize nodePart text
 * with an external application, using a Java file-watch service and Freeplane NodeChangeListener and NodeSelectionListener.
 * {@code SyncEditWorker} can execute its specified command with each {@code executeCommand()}.
 * Create it using {@code SyncEditWorker.of(...)}.
 */
class SyncEditWorker implements IExtension {
    private static MindMap mindMap
    private static List<String> commandArgs
    private static boolean singleTempFile
    private static MapController mapController
    private boolean isSyncActive
    private INodeSelectionListener nodeSelectionListener
    private NodeChangeListener nodeChangeListener
    private WatchService watchService
    private Thread thread
    public Node node
    public NodePart nodePart
    public File tempFile
    public String lastSyncedText
    public String textHeader
    public Process process

    enum NodePart {
        CORE('&CORE'), DETAILS('&DETAILS'), NOTE('NOT&E')

        final String label

        NodePart(String label) {
            this.label = label
        }

        String getLabel() {
            label
        }
    }

    private SyncEditWorker() {
    }

    /**
     * @param mindMap
     * @param commandArgs {@code null} by default – What to run with {@link #executeCommand(boolean)}.
     *        {@code '<tempFile>'} (list element) will be substituted with the actual {@code tempFile}.
     *        If missing, {@code tempFile} will be appended to {@code commandArgs}.
     * @param singleTempFile {@code true} by default – Whether to use a single {@code tempFile} per mind map,
     *        or create a new one with each {@link #withData(Node, NodePart, String, Template)}.
     * @return {@code SyncEditWorker}
     */
    static SyncEditWorker of(MindMap mindMap, List<String> commandArgs = null, boolean singleTempFile = true) {
        this.mindMap = mindMap
        this.commandArgs = commandArgs
        this.singleTempFile = singleTempFile
        mapController = Controller.currentModeController.mapController
        NodeModel rootModel = mindMap.root.delegate
        def rootExtensions = rootModel.sharedExtensions.values()
        def syncEditService = rootExtensions.find { it instanceof SyncEditWorker } as SyncEditWorker
        if (syncEditService == null) {
            syncEditService = new SyncEditWorker()
            rootModel.addExtension(syncEditService)
        }
        return syncEditService
    }

    /**
     * @param node
     * @param nodePart
     * @param text {@code null} by default – If {@code null}, plain text will be read from {@code nodePart}. Use {@link #getNodePartText(Node, NodePart, boolean)} with {@code plain: false} to get raw (HTML) text and pass it as {@code text}.
     * @param headerTemplate It's used to generate a text header that is prepended to the nodePart-related text in the temporary file
     *        and removed when the text is read back from the temporary file. The template has access to node, nodePart, and tempFile.
     *        Set {@code headerTemplate} to {@code null} to disable the header. Example for Markdown:
     *        {@code new SimpleTemplateEngine().createTemplate(':: ${nodePart.name()}  [${node.id}](${node.mindMap.file.toURI()}#${node.id}) ::\n---\n')}.
     * @return {@code SyncEditWorker}
     */
    SyncEditWorker withData(Node node, NodePart nodePart, String text = null, Template headerTemplate = null) {
        this.node = node
        this.nodePart = nodePart
        textHeader = headerTemplate ? headerTemplate.make([node: node, nodePart: nodePart, tempFile: tempFile]).toString() : null
        if (text == null) {
            text = getNodePartText(node, nodePart)
        }
        if (!singleTempFile || tempFile == null) {
            createTempFile()
        }
        setTempFileTextWithHeader(text)
        lastSyncedText = text
        return this
    }

    static String getNodePartText(Node node, NodePart nodePart, boolean plain = true) {
        return switch (nodePart) {
            case NodePart.CORE -> (plain ? node.plainText : node.text) ?: ''
            case NodePart.DETAILS -> (plain ? node.details?.plain : node.detailsText) ?: ''
            case NodePart.NOTE -> (plain ? node.note?.plain : node.noteText) ?: ''
        }
    }

    void setNodePartText(String text) {
        switch (nodePart) {
            case NodePart.CORE -> node.text = text
            case NodePart.DETAILS -> node.details = text
            case NodePart.NOTE -> node.note = text
        }
    }

    private File createTempFile() {
        String prefix = singleTempFile ? "${mindMap.file.name}-" : "${nodePart.name()}-${node.id}-"
        tempFile = File.createTempFile(prefix, '.md')
        return tempFile
    }

    boolean deleteTempFile() {
        return tempFile.delete()
    }

    /**
     * @param onlyOnce {@code false} by default – Whether to execute {@code commandArgs} only once per mind map, or with each call.
     * @return {@code Process} instance
     */
    Process executeCommand(boolean onlyOnce = false) {
        if (!commandArgs) return null
        if (!onlyOnce || process == null) {
            def args = []
            def isTempFileFound = false
            for (arg in commandArgs) {
                if (arg == '<tempFile>') {
                    args << tempFile
                    isTempFileFound = true
                } else {
                    args << arg
                }
            }
            if (!isTempFileFound) {
                args << tempFile
            }
            process = args.execute()
        }
        return process
    }

    Integer waitForCommandToComplete() {
        if (process == null) return null
        return process.waitFor()
    }

    /**
     * Starts the synchronization for the given node and nodePart.
     * Creates and adds a nodeChangeListener which writes the nodePart text — if changed — to tempFile.
     * Creates and adds a nodeSelectionListener which stops the worker if the node is deselected.
     * Creates and starts a thread that runs a watchService which monitors tempFile for changes and writes text — if changed — to nodePart.
     */
    void startSync() {
        if (isSyncActive) stopSync()
        isSyncActive = true
        mindMap.addListener(createNodeChangeListener())
        watchService = FileSystems.default.newWatchService()
        tempFile.toPath().parent.register(watchService,
                StandardWatchEventKinds.ENTRY_CREATE,
                StandardWatchEventKinds.ENTRY_MODIFY,
                StandardWatchEventKinds.ENTRY_DELETE
        )
        thread = new Thread({
            try {
                while (true) {
                    def key = watchService.take()
                    key.pollEvents().each { event ->
                        if (event.context().toString() == tempFile.name) {
                            if (event.kind() != StandardWatchEventKinds.ENTRY_DELETE) {
                                String text = getTempFileTextWithHeaderStripped()
                                if (text != lastSyncedText) {
                                    SwingUtilities.invokeLater {
                                        setNodePartText(text)
                                    }
                                    lastSyncedText = text
                                }
                            }
                        }
                    }
                    key.reset()
                }
            } catch (InterruptedException ignore) {
                // Thread interrupted, exit gracefully
            } catch (Exception e) {
                e.printStackTrace()
            }
        })
        thread.start()
        mapController.addNodeSelectionListener(createNodeSelectionListener())
    }

    void stopSync() {
        if (!isSyncActive) return
        isSyncActive = false
        mindMap.removeListener(nodeChangeListener)
        mapController.removeNodeSelectionListener(nodeSelectionListener)
        thread.interrupt()
        watchService.close()
        try {
            tempFile.delete()
        } catch (FileNotFoundException ignore) {
        }
    }

    private setTempFileTextWithHeader(String text) {
        tempFile.setText(textHeader ? textHeader + text : text, 'UTF-8')
    }

    String getTempFileTextWithHeaderStripped() {
        String text = tempFile.getText('UTF-8')
        if (textHeader && text.startsWith(textHeader)) {
            def bare = text.substring(textHeader.length())
            if (bare.startsWith('\r')) bare = bare.substring(1)
            if (bare.startsWith('\n')) bare = bare.substring(1)
            return bare
        }
        return text
    }

    private NodeChangeListener createNodeChangeListener() {
        nodeChangeListener = new NodeChangeListener() {
            @Override
            void nodeChanged(NodeChanged event) {
                if (!isSyncActive) return
                if (event.node.id == node.id) {
                    def changedElem = event.changedElement.toString()
                    if (changedElem == 'TEXT') changedElem = 'CORE'
                    if (changedElem == nodePart.name()) {
                        String text = getNodePartText(node, nodePart)
                        if (text != lastSyncedText) {
                            setTempFileTextWithHeader(text)
                            lastSyncedText = text
                        }
                    }
                }
            }
        }
        return nodeChangeListener
    }

    private INodeSelectionListener createNodeSelectionListener() {
        nodeSelectionListener = new INodeSelectionListener() {
            @Override
            void onSelect(NodeModel selectedModel) {
            }

            @Override
            void onDeselect(NodeModel deselectedModel) {
                if (!isSyncActive) return
                if (deselectedModel.ID == node.id) {
                    stopSync()
                }
            }
        }
        return nodeSelectionListener
    }
}
