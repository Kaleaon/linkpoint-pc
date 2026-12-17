package app.linkpoint.pc

import app.linkpoint.base.Uuid
import app.linkpoint.core.inventory.NotecardParser
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.Http
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Window
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.SwingUtilities
import javax.swing.WindowConstants
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Notecard asset reading (`ViewerAsset` cap + [NotecardParser.extractBodyText])
 * and two-step `UpdateNotecardAgentInventory` saving
 * ([NotecardParser.encodeLindenNotecard]), plus the Swing editor dialog over
 * [PcNotecardEditorState].
 */
object PcNotecardService {
    const val CAP_VIEWER_ASSET = "ViewerAsset"
    const val CAP_UPDATE_NOTECARD = "UpdateNotecardAgentInventory"

    /** Build the `ViewerAsset` URL for a notecard asset UUID. */
    fun buildViewerAssetNotecardUrl(viewerAssetUrl: String, assetId: Uuid): String {
        val sep = if ('?' in viewerAssetUrl) '&' else '?'
        return "$viewerAssetUrl${sep}notecard_id=$assetId"
    }

    /** Fetch and decode a notecard body via the region's `ViewerAsset` capability. */
    suspend fun fetchNotecardText(
        http: Http,
        viewerAssetUrl: String,
        assetId: Uuid,
    ): String {
        val url = buildViewerAssetNotecardUrl(viewerAssetUrl, assetId)
        val resp = http.get(url, emptyMap(), 30_000)
        if (!resp.ok) {
            throw IllegalStateException("ViewerAsset returned HTTP ${resp.status} while reading notecard.")
        }
        return NotecardParser.extractBodyText(resp.body)
    }

    /**
     * Resolve `UpdateNotecardAgentInventory` from the session's current caps map,
     * lazily requesting it from [seedCapability] when not already present.
     */
    suspend fun resolveUpdateNotecardCap(
        http: Http,
        capabilities: Map<String, String>,
        seedCapability: String?,
    ): String? {
        capabilities[CAP_UPDATE_NOTECARD]?.takeIf { it.isNotBlank() }?.let { return it }
        val seed = seedCapability?.takeIf { it.isNotBlank() } ?: return null
        return runCatching {
            Caps.fetch(http, seed, listOf(CAP_UPDATE_NOTECARD))[CAP_UPDATE_NOTECARD]
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /**
     * Two-step `UpdateNotecardAgentInventory` capability upload:
     * 1. POST LLSD XML `{ "item_id": itemId }` to [updateCapUrl] -> receive `"uploader"` URL.
     * 2. POST [NotecardParser.encodeLindenNotecard] bytes to `"uploader"` -> verify `"state" == "complete"`.
     * Returns the new asset [Uuid] when reported by the simulator.
     */
    suspend fun saveNotecardText(
        http: Http,
        updateCapUrl: String,
        itemId: Uuid,
        bodyText: String,
    ): Uuid? {
        val step1Body = Llsd.toXml(mapOf("item_id" to itemId)).encodeToByteArray()
        val step1 = http.post(
            updateCapUrl,
            step1Body,
            "application/llsd+xml",
            mapOf("Accept" to "application/llsd+xml"),
            30_000,
        )
        if (!step1.ok) {
            throw IllegalStateException("UpdateNotecardAgentInventory step 1 failed (HTTP ${step1.status}).")
        }
        val step1Map = Llsd.parseXml(step1.body).asLlsdMap()
            ?: throw IllegalStateException("UpdateNotecardAgentInventory returned invalid LLSD.")
        val uploader = (step1Map["uploader"] as? String)?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException(
                step1Map["error"]?.toString()
                    ?: step1Map["message"]?.toString()
                    ?: "Simulator did not return an uploader URL.",
            )

        val encoded = NotecardParser.encodeLindenNotecard(bodyText)
        val step2 = http.post(
            uploader,
            encoded,
            "application/octet-stream",
            mapOf("Accept" to "application/llsd+xml"),
            30_000,
        )
        if (!step2.ok) {
            throw IllegalStateException("Notecard upload step 2 failed (HTTP ${step2.status}).")
        }
        val step2Map = runCatching { Llsd.parseXml(step2.body).asLlsdMap() }.getOrNull()
        if (step2Map != null) {
            val state = step2Map["state"]?.toString()
            if (state != null && !state.equals("complete", ignoreCase = true)) {
                val reason = step2Map["message"]?.toString()
                    ?: step2Map["error"]?.toString()
                    ?: "Upload state was \"$state\"."
                throw IllegalStateException(reason)
            }
            return step2Map["new_asset"] as? Uuid
                ?: (step2Map["new_asset"] as? String)?.let { runCatching { Uuid.parse(it) }.getOrNull() }
        }
        return null
    }
}

/**
 * Swing Notecard Reader & Editor dialog over [PcNotecardEditorState].
 *
 * Network reads and two-step saves run on [scope] coroutines and marshal all
 * Swing component mutations back onto the EDT via [SwingUtilities.invokeLater].
 */
class PcNotecardEditorDialog(
    owner: Window?,
    mode: PcNotecardEditMode,
    private val scope: CoroutineScope,
    private val loadText: (suspend () -> String)? = null,
    private val onSave: suspend (title: String, body: String) -> Unit,
) : JDialog(
    owner,
    when (mode) {
        is PcNotecardEditMode.Create -> "New Notecard"
        is PcNotecardEditMode.Edit -> "Notecard: ${mode.item.name}"
    },
    ModalityType.APPLICATION_MODAL,
) {
    val editorState = PcNotecardEditorState(mode)

    private val titleField = JTextField(editorState.title, 32).apply {
        isEditable = editorState.isCreate
    }
    private val bodyArea = JTextArea(editorState.body, 18, 56).apply {
        lineWrap = true
        wrapStyleWord = true
        font = Font(Font.MONOSPACED, Font.PLAIN, 13)
    }
    private val metaLabel = JLabel(" ")
    private val statusLabel = JLabel(" ")
    private val saveButton = JButton(PcStrings.desktop("Save"))
    private val closeButton = JButton(PcStrings.desktop("Close"))

    init {
        defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
        layout = BorderLayout(8, 8)
        preferredSize = Dimension(600, 460)

        val topRow = JPanel(BorderLayout(6, 0)).apply {
            add(JLabel(PcStrings.desktop("Title:")), BorderLayout.WEST)
            add(titleField, BorderLayout.CENTER)
        }
        add(topRow, BorderLayout.NORTH)
        add(JScrollPane(bodyArea), BorderLayout.CENTER)

        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 4)).apply {
            add(saveButton)
            add(closeButton)
        }
        val south = JPanel(BorderLayout(4, 2)).apply {
            add(metaLabel, BorderLayout.NORTH)
            add(statusLabel, BorderLayout.CENTER)
            add(buttons, BorderLayout.SOUTH)
        }
        add(south, BorderLayout.SOUTH)

        val docListener = object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = syncFromFields()
            override fun removeUpdate(e: DocumentEvent) = syncFromFields()
            override fun changedUpdate(e: DocumentEvent) = syncFromFields()
        }
        titleField.document.addDocumentListener(docListener)
        bodyArea.document.addDocumentListener(docListener)

        saveButton.addActionListener { triggerSave() }
        closeButton.addActionListener { dispose() }

        updateUi()
        pack()
        setLocationRelativeTo(owner)

        if (loadText != null && !editorState.isCreate) {
            beginLoad(loadText)
        }
    }

    private fun beginLoad(loader: suspend () -> String) {
        bodyArea.isEditable = false
        saveButton.isEnabled = false
        statusLabel.text = "Loading notecard…"
        scope.launch {
            try {
                val text = loader()
                SwingUtilities.invokeLater {
                    editorState.body = text
                    bodyArea.text = text
                    bodyArea.caretPosition = 0
                    bodyArea.isEditable = true
                    editorState.error = null
                    statusLabel.text = "Loaded."
                    updateUi()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.error("notecard load failed", e)
                SwingUtilities.invokeLater {
                    bodyArea.isEditable = true
                    editorState.error = e.message ?: e.javaClass.simpleName
                    statusLabel.text = "Could not load notecard: ${editorState.error}"
                    updateUi()
                }
            }
        }
    }

    private fun syncFromFields() {
        editorState.title = titleField.text
        editorState.body = bodyArea.text
        updateUi()
    }

    private fun updateUi() {
        val dirtyTag = if (editorState.isDirty) " · unsaved changes" else ""
        metaLabel.text = "${editorState.byteCount} bytes UTF-8$dirtyTag"
        saveButton.isEnabled = editorState.canSave && (editorState.isCreate || editorState.isDirty)
    }

    private fun triggerSave() {
        if (!editorState.canSave) return
        editorState.saving = true
        editorState.error = null
        statusLabel.text = "Saving notecard…"
        updateUi()
        val titleToSave = editorState.title.trim()
        val bodyToSave = editorState.body
        scope.launch {
            try {
                onSave(titleToSave, bodyToSave)
                SwingUtilities.invokeLater {
                    editorState.saving = false
                    statusLabel.text = "Saved."
                    updateUi()
                    dispose()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.error("notecard save failed", e)
                SwingUtilities.invokeLater {
                    editorState.saving = false
                    editorState.error = e.message ?: e.javaClass.simpleName
                    statusLabel.text = "Could not save notecard: ${editorState.error}"
                    updateUi()
                }
            }
        }
    }
}
