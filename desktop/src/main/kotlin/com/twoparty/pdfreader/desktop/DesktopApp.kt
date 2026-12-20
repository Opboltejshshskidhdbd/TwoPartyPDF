package com.twoparty.pdfreader.desktop

import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.rendering.PDFRenderer
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.event.KeyEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JFileChooser
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.KeyStroke
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter
import kotlin.math.min

private val background = Color(17, 22, 33)
private val surface = Color(25, 32, 46)
private val mutedText = Color(164, 176, 196)
private val accent = Color(91, 157, 255)

fun main() {
    SwingUtilities.invokeLater {
        ReaderWindow().isVisible = true
    }
}

private class ReaderWindow : JFrame("TwoPartyPDF") {
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "two-party-pdf-renderer").apply { isDaemon = true }
    }
    private val pageLabel = JLabel("Open a PDF to start reading", SwingConstants.CENTER)
    private val imageLabel = JLabel("", SwingConstants.CENTER)
    private val readerScroll = JScrollPane(imageLabel)
    private val previousButton = createButton("Previous")
    private val nextButton = createButton("Next")
    private val openButton = createButton("Open PDF", primary = true)
    private val openSyncedButton = createButton("Synced PDFs")
    private val syncButton = createButton("Sync with Drive")
    private val syncStatus = JLabel("Sign in to sync with Android")
    private val driveSync = DesktopDriveSync()
    private val syncWorker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "two-party-drive-sync").apply { isDaemon = true }
    }
    private val syncScheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "two-party-sync-monitor").apply { isDaemon = true }
    }
    private val syncInProgress = AtomicBoolean(false)
    private val syncAgain = AtomicBoolean(false)
    private val syncMonitorStarted = AtomicBoolean(false)

    private var document: PDDocument? = null
    private var pageIndex = 0
    private var currentSyncId: String? = null

    init {
        defaultCloseOperation = DO_NOTHING_ON_CLOSE
        minimumSize = Dimension(820, 600)
        size = Dimension(1180, 820)
        contentPane.background = background
        layout = BorderLayout()

        add(createHeader(), BorderLayout.NORTH)
        add(createReader(), BorderLayout.CENTER)
        add(createFooter(), BorderLayout.SOUTH)
        installKeyboardShortcuts()

        previousButton.addActionListener { showPage(pageIndex - 1) }
        nextButton.addActionListener { showPage(pageIndex + 1) }
        openButton.addActionListener { choosePdf() }
        openSyncedButton.addActionListener { chooseSyncedPdf() }
        syncButton.addActionListener { syncNow(allowInteractiveSignIn = true) }
        updateNavigation()
        startSyncMonitor()

        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(event: WindowEvent) {
                saveProgress()
                val currentDocument = document
                worker.submit {
                    currentDocument?.close()
                }
                worker.shutdown()
                syncWorker.shutdown()
                syncScheduler.shutdownNow()
                dispose()
            }
        })
        setLocationRelativeTo(null)
    }

    private fun createHeader(): JPanel {
        val header = JPanel(BorderLayout(16, 0))
        header.background = surface
        header.border = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 0, 1, 0, Color(42, 52, 70)),
            BorderFactory.createEmptyBorder(18, 24, 18, 24)
        )

        val identity = JPanel(BorderLayout(12, 0))
        identity.isOpaque = false
        val mark = JLabel("TP", SwingConstants.CENTER)
        mark.foreground = Color.WHITE
        mark.background = accent
        mark.isOpaque = true
        mark.font = mark.font.deriveFont(Font.BOLD, 15f)
        mark.preferredSize = Dimension(42, 42)
        identity.add(mark, BorderLayout.WEST)

        val titles = JPanel(BorderLayout())
        titles.isOpaque = false
        val title = JLabel("TwoPartyPDF")
        title.foreground = Color(245, 248, 255)
        title.font = title.font.deriveFont(Font.BOLD, 19f)
        val subtitle = JLabel("A quiet space for focused reading")
        subtitle.foreground = mutedText
        subtitle.font = subtitle.font.deriveFont(12f)
        titles.add(title, BorderLayout.NORTH)
        titles.add(subtitle, BorderLayout.SOUTH)
        identity.add(titles, BorderLayout.CENTER)

        header.add(identity, BorderLayout.CENTER)
        val actions = JPanel()
        actions.background = surface
        actions.add(openSyncedButton)
        actions.add(syncButton)
        actions.add(openButton)
        header.add(actions, BorderLayout.EAST)
        return header
    }

    private fun createReader(): JScrollPane {
        imageLabel.isOpaque = true
        imageLabel.background = background
        imageLabel.foreground = mutedText
        imageLabel.font = imageLabel.font.deriveFont(16f)
        imageLabel.text = "Choose a PDF from your PC"

        readerScroll.border = BorderFactory.createEmptyBorder()
        readerScroll.viewport.background = background
        readerScroll.horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED
        readerScroll.verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
        return readerScroll
    }

    private fun createFooter(): JPanel {
        val footer = JPanel(BorderLayout())
        footer.background = surface
        footer.border = BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 0, 0, Color(42, 52, 70)),
            BorderFactory.createEmptyBorder(12, 24, 12, 24)
        )

        val fileLabel = JLabel("No document open")
        fileLabel.foreground = mutedText
        fileLabel.font = fileLabel.font.deriveFont(12f)
        footer.add(fileLabel, BorderLayout.WEST)

        val controls = JPanel()
        controls.background = surface
        controls.add(previousButton)
        pageLabel.foreground = Color(236, 241, 250)
        pageLabel.font = pageLabel.font.deriveFont(Font.BOLD, 13f)
        pageLabel.preferredSize = Dimension(150, 36)
        controls.add(pageLabel)
        controls.add(nextButton)
        footer.add(controls, BorderLayout.CENTER)
        syncStatus.foreground = mutedText
        syncStatus.font = syncStatus.font.deriveFont(11f)
        footer.add(syncStatus, BorderLayout.EAST)

        openFileLabel = fileLabel
        return footer
    }

    private lateinit var openFileLabel: JLabel

    private fun choosePdf() {
        val chooser = JFileChooser()
        chooser.dialogTitle = "Open a PDF"
        chooser.fileFilter = FileNameExtensionFilter("PDF documents (*.pdf)", "pdf")
        chooser.isAcceptAllFileFilterUsed = false
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            try {
                val (syncId, managedPath) = driveSync.addPdf(chooser.selectedFile.toPath())
                loadPdf(managedPath.toFile(), syncId)
                scheduleSync()
            } catch (error: Exception) {
                JOptionPane.showMessageDialog(
                    this,
                    error.message ?: "Could not add this PDF to your library.",
                    "Could not open PDF",
                    JOptionPane.ERROR_MESSAGE
                )
            }
        }
    }

    private fun chooseSyncedPdf() {
        val data = try {
            driveSync.load()
        } catch (error: Exception) {
            showSyncStatus("Could not read the local library")
            return
        }
        val available = data.manifest.items.filter { data.localPaths[it.syncId]?.let { path ->
            java.nio.file.Files.isRegularFile(path)
        } == true }
        if (available.isEmpty()) {
            JOptionPane.showMessageDialog(
                this,
                "Sync with Drive to bring your phone's PDFs to this PC.",
                "No synced PDFs yet",
                JOptionPane.INFORMATION_MESSAGE
            )
            return
        }
        val labels = available.mapIndexed { index, item -> "${item.name}  [${index + 1}]" }.toTypedArray()
        val selectedLabel = JOptionPane.showInputDialog(
            this,
            "Choose a PDF from your synced library",
            "Synced PDFs",
            JOptionPane.PLAIN_MESSAGE,
            null,
            labels,
            labels.first()
        ) as? String ?: return
        val selected = available.getOrNull(labels.indexOf(selectedLabel)) ?: return
        val path = data.localPaths[selected.syncId] ?: return
        loadPdf(path.toFile(), selected.syncId)
    }

    private fun loadPdf(file: File, syncId: String) {
        openButton.isEnabled = false
        pageLabel.text = "Opening PDF..."
        worker.submit {
            val opened = try {
                Loader.loadPDF(file)
            } catch (error: Exception) {
                SwingUtilities.invokeLater {
                    openButton.isEnabled = true
                    pageLabel.text = "Could not open this PDF"
                    imageLabel.text = error.message ?: "The file may be damaged or password-protected."
                    imageLabel.icon = null
                }
                return@submit
            }
            SwingUtilities.invokeLater {
                val oldDocument = document
                document = opened
                currentSyncId = syncId
                pageIndex = (driveSync.lastPage(syncId) - 1).coerceIn(0, opened.numberOfPages - 1)
                openFileLabel.text = file.name
                imageLabel.text = "Rendering page..."
                imageLabel.icon = null
                openButton.isEnabled = true
                oldDocument?.close()
                updateNavigation()
                saveProgress()
                renderCurrentPage(opened, pageIndex)
            }
        }
    }

    private fun showPage(index: Int) {
        val currentDocument = document ?: return
        if (index !in 0 until currentDocument.numberOfPages) return
        pageIndex = index
        imageLabel.text = "Rendering page..."
        imageLabel.icon = null
        updateNavigation()
        saveProgress()
        renderCurrentPage(currentDocument, index)
    }

    private fun renderCurrentPage(source: PDDocument, index: Int) {
        val viewportWidth = readerScroll.viewport.extentSize.width.coerceAtLeast(600)
        val viewportHeight = readerScroll.viewport.extentSize.height.coerceAtLeast(400)
        worker.submit {
            val rendered = try {
                val pageSize = source.getPage(index).mediaBox
                val widthDpi = (viewportWidth - 64) * 72f / pageSize.width
                val heightDpi = (viewportHeight - 48) * 72f / pageSize.height
                val dpi = min(widthDpi, heightDpi).coerceIn(36f, 160f)
                PDFRenderer(source).renderImageWithDPI(index, dpi)
            } catch (error: Exception) {
                SwingUtilities.invokeLater {
                    if (document === source && pageIndex == index) {
                        imageLabel.text = error.message ?: "Could not render this page."
                        imageLabel.icon = null
                    }
                }
                return@submit
            }
            SwingUtilities.invokeLater {
                if (document === source && pageIndex == index) {
                    imageLabel.text = null
                    imageLabel.icon = javax.swing.ImageIcon(rendered)
                    pageLabel.text = "Page ${index + 1} of ${source.numberOfPages}"
                }
            }
        }
    }

    private fun updateNavigation() {
        val pageCount = document?.numberOfPages ?: 0
        previousButton.isEnabled = pageIndex > 0
        nextButton.isEnabled = pageCount > 0 && pageIndex < pageCount - 1
        if (pageCount > 0) {
            pageLabel.text = "Page ${pageIndex + 1} of $pageCount"
        }
    }

    private fun saveProgress() {
        val syncId = currentSyncId ?: return
        driveSync.saveProgress(syncId, pageIndex + 1)
        scheduleSync()
    }

    private fun startSyncMonitor() {
        if (!driveSync.isConfigured()) {
            showSyncStatus("Drive OAuth client is not configured")
            return
        }
        if (driveSync.isSignedIn()) {
            syncNow()
            startPeriodicSync()
        } else {
            showSyncStatus("Sign in to sync with Android")
        }
    }

    private fun scheduleSync() {
        if (!driveSync.isSignedIn() || !driveSync.isConfigured()) return
        syncScheduler.schedule({ syncNow() }, 2, TimeUnit.SECONDS)
    }

    private fun startPeriodicSync() {
        if (!syncMonitorStarted.compareAndSet(false, true)) return
        syncScheduler.scheduleWithFixedDelay({ syncNow() }, 20, 20, TimeUnit.SECONDS)
    }

    private fun syncNow(allowInteractiveSignIn: Boolean = false) {
        if (!driveSync.isConfigured()) {
            showSyncStatus("Drive OAuth client is not configured")
            return
        }
        if (!allowInteractiveSignIn && !driveSync.isSignedIn()) {
            showSyncStatus("Sign in to sync with Android")
            return
        }
        if (!syncInProgress.compareAndSet(false, true)) {
            syncAgain.set(true)
            return
        }
        showSyncStatus("Syncing with Google Drive…")
        syncWorker.submit {
            try {
                val synced = driveSync.sync(allowInteractiveSignIn)
                val count = synced.manifest.items.count { !it.isFolder }
                startPeriodicSync()
                SwingUtilities.invokeLater {
                    showSyncStatus("Synced $count PDFs")
                }
            } catch (error: Exception) {
                val reason = error.message?.takeIf { it.isNotBlank() } ?: "Connection unavailable"
                SwingUtilities.invokeLater {
                    showSyncStatus("Offline or sync failed — retrying")
                    syncStatus.toolTipText = reason
                }
            } finally {
                syncInProgress.set(false)
                if (syncAgain.getAndSet(false)) {
                    scheduleSync()
                }
            }
        }
    }

    private fun showSyncStatus(message: String) {
        SwingUtilities.invokeLater { syncStatus.text = message }
    }

    private fun installKeyboardShortcuts() {
        rootPane.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
            .put(KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, 0), "previous")
        rootPane.actionMap.put("previous", object : javax.swing.AbstractAction() {
            override fun actionPerformed(event: java.awt.event.ActionEvent) = showPage(pageIndex - 1)
        })
        rootPane.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
            .put(KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, 0), "next")
        rootPane.actionMap.put("next", object : javax.swing.AbstractAction() {
            override fun actionPerformed(event: java.awt.event.ActionEvent) = showPage(pageIndex + 1)
        })
        rootPane.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
            .put(KeyStroke.getKeyStroke(KeyEvent.VK_O, KeyEvent.CTRL_DOWN_MASK), "open")
        rootPane.actionMap.put("open", object : javax.swing.AbstractAction() {
            override fun actionPerformed(event: java.awt.event.ActionEvent) = choosePdf()
        })
    }

    private fun createButton(text: String, primary: Boolean = false): JButton {
        val button = JButton(text)
        button.isFocusPainted = false
        button.isBorderPainted = false
        button.background = if (primary) accent else Color(39, 49, 67)
        button.foreground = Color.WHITE
        button.font = button.font.deriveFont(Font.BOLD, 12f)
        button.border = BorderFactory.createEmptyBorder(10, 16, 10, 16)
        button.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        return button
    }
}
