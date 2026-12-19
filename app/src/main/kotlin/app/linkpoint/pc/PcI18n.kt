package app.linkpoint.pc

import app.linkpoint.base.systemLanguage
import app.linkpoint.core.i18n.LanguagePreference
import app.linkpoint.core.i18n.LanguageResolver
import app.linkpoint.core.i18n.StringsTable
import java.awt.Component
import java.awt.Dialog
import java.awt.Font
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.Window
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.AbstractButton
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JCheckBoxMenuItem
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JMenu
import javax.swing.JMenuItem
import javax.swing.JRadioButton
import javax.swing.JRadioButtonMenuItem
import javax.swing.JTabbedPane
import javax.swing.JToggleButton
import javax.swing.SwingUtilities
import javax.swing.border.TitledBorder

/**
 * Live Swing desktop localization runtime.
 *
 * Resolves shared core keys via [StringsTable] and desktop-specific Swing keys
 * via [PcStringsCatalog], supporting `{name}` and positional `{0}` placeholders.
 * All Swing widgets created with [locLabel], [locButton], [locCheckBox],
 * [addLocTab], [locToolTip], etc. register a [WeakReference] binding with
 * [PcLocale] so switching language in Settings updates every open window, tab,
 * panel, menu, border, and tooltip immediately without restart or memory leaks.
 */
object PcLocale {
    @Volatile
    var currentLanguage: String = "en"
        private set

    private data class WeakBinding(
        val ref: WeakReference<Any>,
        val apply: (Any, String) -> Unit,
    )

    private val bindings = CopyOnWriteArrayList<WeakBinding>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    /** Apply a language preference (`"default"`, `"en"`, `"fr"`, `"ja"`, or BCP-47 tag) live. */
    fun setLanguage(codeOrTag: String, systemLang: String = systemLanguage()): String {
        val resolved = LanguageResolver.resolve(codeOrTag, systemLang)
        currentLanguage = resolved
        val runUpdate = {
            refreshAllBindings(resolved)
            for (listener in listeners) {
                runCatching { listener() }
            }
            if (!GraphicsEnvironment.isHeadless()) {
                for (w in Window.getWindows()) {
                    if (w.isDisplayable) {
                        w.revalidate()
                        w.repaint()
                    }
                }
            }
        }
        if (GraphicsEnvironment.isHeadless() || SwingUtilities.isEventDispatchThread()) {
            runUpdate()
        } else {
            runCatching { SwingUtilities.invokeAndWait(runUpdate) }.onFailure { runUpdate() }
        }
        return resolved
    }

    /** Initialize from a persisted [LanguagePreference]. */
    fun applyPreference(pref: LanguagePreference, systemLang: String = systemLanguage()): String =
        setLanguage(pref.language, systemLang)

    /** Register a live locale-change listener (invoked whenever [setLanguage] runs). */
    fun addListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    /** Unregister a previously added locale-change listener. */
    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    /** Bind a Swing component or border to a locale-reactive updater via [WeakReference]. */
    fun <T : Any> bind(target: T, updater: (T, String) -> Unit): T {
        updater(target, currentLanguage)
        @Suppress("UNCHECKED_CAST")
        bindings.add(WeakBinding(WeakReference(target)) { obj, lang -> updater(obj as T, lang) })
        return target
    }

    /** Number of active live bindings (for diagnostics and selftest). */
    fun activeBindingCount(): Int {
        pruneDeadBindings()
        return bindings.size
    }

    private fun pruneDeadBindings() {
        bindings.removeIf { it.ref.get() == null }
    }

    private fun refreshAllBindings(lang: String) {
        val dead = ArrayList<WeakBinding>()
        for (b in bindings) {
            val target = b.ref.get()
            if (target == null) {
                dead.add(b)
            } else {
                runCatching {
                    b.apply(target, lang)
                    if (target is JComponent) {
                        ensureLocaleFontFallback(target, lang)
                        target.revalidate()
                        target.repaint()
                    }
                }
            }
        }
        if (dead.isNotEmpty()) bindings.removeAll(dead.toSet())
    }

    /**
     * Ensure Swing components have CJK-capable logical font fallback when
     * rendering Japanese text (SansSerif / Dialog map to system CJK fallback
     * fonts on Windows and Linux JREs).
     */
    fun ensureLocaleFontFallback(component: JComponent, lang: String) {
        if (lang != "ja") return
        val f = component.font ?: return
        if (!f.canDisplay('日')) {
            component.font = Font(Font.SANS_SERIF, f.style, f.size)
        }
    }
}

/**
 * Look up a localized string by key.
 * Checks [PcStringsCatalog] first, then falls back to the core [StringsTable].
 * Substitutes `{name}` named placeholders from [vars].
 */
fun pcStr(
    key: String,
    lang: String = PcLocale.currentLanguage,
    vars: Map<String, Any?> = emptyMap(),
): String {
    val raw = PcStringsCatalog.lookup(key, lang)
        ?: return StringsTable.text(key, lang, vars.mapValues { it.value?.toString() ?: "" })
    if (vars.isEmpty()) return raw
    var out = raw
    for ((k, v) in vars) {
        out = out.replace("{$k}", v?.toString() ?: "")
    }
    return out
}

/**
 * Look up a localized string with positional `{0}`, `{1}`, ... arguments.
 */
fun pcFmt(
    key: String,
    vararg args: Any?,
    lang: String = PcLocale.currentLanguage,
): String {
    val raw = PcStringsCatalog.lookup(key, lang)
        ?: StringsTable.text(key, lang)
    if (args.isEmpty()) return raw
    var out = raw
    for (i in args.indices) {
        out = out.replace("{$i}", args[i]?.toString() ?: "")
    }
    return out
}

/** Create a [JLabel] bound to [key] that updates live on locale changes. */
fun locLabel(key: String, vararg args: Any?): JLabel =
    PcLocale.bind(JLabel()) { lbl, lang ->
        lbl.text = if (args.isEmpty()) pcStr(key, lang) else pcFmt(key, *args, lang = lang)
    }

/** Create a [JButton] bound to [key] that updates live on locale changes. */
fun locButton(key: String, vararg args: Any?): JButton =
    PcLocale.bind(JButton()) { btn, lang ->
        btn.text = if (args.isEmpty()) pcStr(key, lang) else pcFmt(key, *args, lang = lang)
    }

/** Create a [JCheckBox] bound to [key] that updates live on locale changes. */
fun locCheckBox(key: String, selected: Boolean = false): JCheckBox =
    PcLocale.bind(JCheckBox("", selected)) { cb, lang -> cb.text = pcStr(key, lang) }

/** Create a [JRadioButton] bound to [key] that updates live on locale changes. */
fun locRadioButton(key: String, selected: Boolean = false): JRadioButton =
    PcLocale.bind(JRadioButton("", selected)) { rb, lang -> rb.text = pcStr(key, lang) }

/** Create a [JToggleButton] bound to [key] that updates live on locale changes. */
fun locToggleButton(key: String, selected: Boolean = false): JToggleButton =
    PcLocale.bind(JToggleButton("", selected)) { tb, lang -> tb.text = pcStr(key, lang) }

/** Create a [JMenu] bound to [key] that updates live on locale changes. */
fun locMenu(key: String): JMenu =
    PcLocale.bind(JMenu()) { m, lang -> m.text = pcStr(key, lang) }

/** Create a [JMenuItem] bound to [key] that updates live on locale changes. */
fun locMenuItem(key: String): JMenuItem =
    PcLocale.bind(JMenuItem()) { mi, lang -> mi.text = pcStr(key, lang) }

/** Create a [JCheckBoxMenuItem] bound to [key] that updates live on locale changes. */
fun locCheckBoxMenuItem(key: String, selected: Boolean = false): JCheckBoxMenuItem =
    PcLocale.bind(JCheckBoxMenuItem("", selected)) { mi, lang -> mi.text = pcStr(key, lang) }

/** Create a [JRadioButtonMenuItem] bound to [key] that updates live on locale changes. */
fun locRadioButtonMenuItem(key: String, selected: Boolean = false): JRadioButtonMenuItem =
    PcLocale.bind(JRadioButtonMenuItem("", selected)) { mi, lang -> mi.text = pcStr(key, lang) }

/** Create a [TitledBorder] bound to [key] that updates live on locale changes. */
fun locTitledBorder(key: String): TitledBorder =
    PcLocale.bind(BorderFactory.createTitledBorder("")) { b, lang -> b.title = pcStr(key, lang) }

/** Create a [JFrame] bound to [key] whose title updates live on locale changes. */
fun locFrame(key: String): JFrame =
    PcLocale.bind(JFrame()) { f, lang -> f.title = pcStr(key, lang) }

/** Create a [JDialog] bound to [key] whose title updates live on locale changes. */
fun locDialog(owner: Frame?, key: String, modal: Boolean = false): JDialog =
    PcLocale.bind(JDialog(owner, "", modal)) { d, lang -> d.title = pcStr(key, lang) }

fun locDialog(owner: Dialog?, key: String, modal: Boolean = false): JDialog =
    PcLocale.bind(JDialog(owner, "", modal)) { d, lang -> d.title = pcStr(key, lang) }

fun locDialog(owner: Window?, key: String, modalityType: Dialog.ModalityType): JDialog =
    PcLocale.bind(JDialog(owner, "", modalityType)) { d, lang -> d.title = pcStr(key, lang) }

/** Bind this component's tooltip to [key] so it updates live on locale changes. */
fun <T : JComponent> T.locToolTip(key: String): T =
    PcLocale.bind(this) { c, lang -> c.toolTipText = pcStr(key, lang) }

/** Bind this label's text to [key] so it updates live on locale changes. */
fun JLabel.bindLocText(key: String, vararg args: Any?): JLabel =
    PcLocale.bind(this) { lbl, lang ->
        lbl.text = if (args.isEmpty()) pcStr(key, lang) else pcFmt(key, *args, lang = lang)
    }

/** Bind this button's text to [key] so it updates live on locale changes. */
fun <T : AbstractButton> T.bindLocText(key: String, vararg args: Any?): T =
    PcLocale.bind(this) { btn, lang ->
        btn.text = if (args.isEmpty()) pcStr(key, lang) else pcFmt(key, *args, lang = lang)
    }

/** Bind this frame's title to [key] so it updates live on locale changes. */
fun JFrame.bindLocTitle(key: String): JFrame =
    PcLocale.bind(this) { f, lang -> f.title = pcStr(key, lang) }

/** Bind this dialog's title to [key] so it updates live on locale changes. */
fun JDialog.bindLocTitle(key: String): JDialog =
    PcLocale.bind(this) { d, lang -> d.title = pcStr(key, lang) }

private const val LOC_TAB_KEYS_PROP = "linkpoint.locTabKeys"

/**
 * Add a tab to [JTabbedPane] with a localized title bound to [key].
 * Updates the tab title automatically when [PcLocale.setLanguage] runs,
 * and records the key + English title so [indexOfLocTab] works in any language.
 */
fun JTabbedPane.addLocTab(key: String, component: Component) {
    val idx = tabCount
    addTab(pcStr(key), component)
    @Suppress("UNCHECKED_CAST")
    val map = (getClientProperty(LOC_TAB_KEYS_PROP) as? MutableMap<Component, String>)
        ?: LinkedHashMap<Component, String>().also { putClientProperty(LOC_TAB_KEYS_PROP, it) }
    map[component] = key
    PcLocale.bind(this) { pane, lang ->
        val currentIdx = pane.indexOfComponent(component)
        if (currentIdx >= 0) {
            pane.setTitleAt(currentIdx, pcStr(key, lang))
        }
    }
    if (idx >= 0 && component is JComponent) {
        PcLocale.ensureLocaleFontFallback(component, PcLocale.currentLanguage)
    }
}

/**
 * Locale-safe replacement for [JTabbedPane.indexOfTab]: matches by string key,
 * by English catalogue title, or by the currently displayed title.
 */
fun JTabbedPane.indexOfLocTab(keyOrTitle: String): Int {
    @Suppress("UNCHECKED_CAST")
    val map = getClientProperty(LOC_TAB_KEYS_PROP) as? Map<Component, String>
    if (map != null) {
        for ((comp, key) in map) {
            if (key == keyOrTitle || pcStr(key, "en") == keyOrTitle || pcStr(key) == keyOrTitle) {
                val idx = indexOfComponent(comp)
                if (idx >= 0) return idx
            }
        }
    }
    return indexOfTab(keyOrTitle)
}
