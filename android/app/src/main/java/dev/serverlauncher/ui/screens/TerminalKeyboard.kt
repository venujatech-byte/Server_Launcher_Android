package dev.serverlauncher.ui.screens

import android.content.Context
import android.os.Build
import android.text.InputType
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.view.View
import uniffi.server_launcher_core.TerminalKey

/** IME and hardware-key endpoint behind the terminal surface; it never draws or edits output. */
internal class TerminalKeyboard(context: Context) : View(context) {
    var ready: () -> Boolean = { false }
    var textIn: (String) -> Boolean = { false }
    var keyIn: (TerminalKey) -> Boolean = { false }
    var modifiedLetter: (Char) -> Boolean? = { null }
    var hardwareEdit: (Char, Boolean, Boolean) -> Boolean = { _,_,_ -> false }
    var hardwareEditPending: () -> Unit = {}
    var clearModifiers: () -> Unit = {}
    var entryResolved: () -> Unit = {}
    private var heldChordKey = KeyEvent.KEYCODE_UNKNOWN
    private val horizontalHold = TerminalHorizontalHold()
    private var connection: Editor? = null
    private var accent = 0
    private var interrupted = false

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        isSaveEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= 29) importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun activate(): Boolean {
        if (!canUseKeys() || !requestFocus()) return false
        context.getSystemService(InputMethodManager::class.java)
            ?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
        return true
    }

    private fun canUseKeys() = ready() && isAttachedToWindow && isShown && hasWindowFocus()
    private fun canType() = canUseKeys() && hasFocus()

    fun accessoryEnter(): Boolean {
        if (!canUseKeys() || interrupted) return false
        val editor = connection
        return when {
            editor == null -> keyIn(TerminalKey.ENTER)
            hasFocus() -> editor.submit()
            editor.draft.unresolved -> false
            else -> keyIn(TerminalKey.ENTER)
        }
    }

    /** Never queue shortcut punctuation ahead of the soft keyboard's unresolved text. */
    fun accessoryLiteral(value: String): Boolean =
        (value == "/" || value == "-") && canUseKeys() && canSwitchTab() && textIn(value)

    fun accessoryModifiedHorizontal(right: Boolean, ctrl: Boolean, alt: Boolean): Boolean {
        val key = terminalHorizontalShortcut(right, ctrl, alt, leftAltOnly = alt, shift = false, command = false)
            ?: return false
        return canUseKeys() && canSwitchTab() && keyIn(key)
    }

    /** Switching must not discard one half of a not-yet-submitted remote line. */
    fun canSwitchTab() = !interrupted && accent == 0 && connection?.draft?.unresolved != true

    private fun reportResolved() { if (canSwitchTab()) entryResolved() }

    private fun eraseComposition(draft: TerminalImeText?) =
        (draft?.eraseComposition() == true).also { if (it) reportResolved() }

    fun accessoryErase(): Boolean {
        if (!canUseKeys()) return false
        if (hasFocus() && eraseComposition(connection?.draft)) return true
        return keyIn(TerminalKey.ERASE)
    }

    private fun submit(draft: TerminalImeText?): Boolean =
        canType() && !interrupted && (draft == null || draft.finish()) && keyIn(TerminalKey.ENTER)

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(attributes: EditorInfo): InputConnection? {
        if (connection != null) clearModifiers()
        retireEditor()
        if (!canType()) return null
        attributes.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        attributes.imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        attributes.initialSelStart = 0
        attributes.initialSelEnd = 0
        return Editor().also { connection = it }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if (!hasWindowFocus) {
            horizontalHold.clear()
            clearModifiers()
            retireEditor()
        }
        super.onWindowFocusChanged(hasWindowFocus)
    }

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        if (!focused) {
            horizontalHold.clear()
            clearModifiers()
            retireEditor()
        }
        super.onFocusChanged(focused,direction,previouslyFocusedRect)
    }

    override fun onDetachedFromWindow() {
        horizontalHold.clear()
        clearModifiers()
        retireEditor()
        ready = { false }
        textIn = { false }
        keyIn = { false }
        modifiedLetter = { null }
        hardwareEdit = { _,_,_ -> false }
        hardwareEditPending = {}
        clearModifiers = {}
        entryResolved = {}
        super.onDetachedFromWindow()
    }

    private fun retireEditor() {
        val old = connection
        connection = null
        if (old?.draft?.unresolved == true) interrupted = true
        old?.draft?.clear()
        accent = 0
        heldChordKey = KeyEvent.KEYCODE_UNKNOWN
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent) =
        receiveKey(event,connection?.draft,direct = true) || super.onKeyDown(keyCode,event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent) =
        receiveKey(event,connection?.draft,direct = true) || super.onKeyUp(keyCode,event)

    private fun receiveKey(event: KeyEvent, draft: TerminalImeText?, direct: Boolean): Boolean {
        if (!canType()) return false
        val code = event.keyCode
        // Events injected by some keyboards provide only the left/right modifier bit.
        val meta = KeyEvent.normalizeMetaState(event.metaState)
        val ctrl = meta and KeyEvent.META_CTRL_ON != 0
        val command = meta and KeyEvent.META_META_ON != 0
        val shift = meta and KeyEvent.META_SHIFT_ON != 0
        val alt = meta and KeyEvent.META_ALT_ON != 0
        if (code == KeyEvent.KEYCODE_PASTE || code == KeyEvent.KEYCODE_INSERT && shift ||
            (ctrl || command) && code == KeyEvent.KEYCODE_V) {
            clearModifiers()
            return true
        }
        val physical = direct && event.isFromSource(InputDevice.SOURCE_KEYBOARD) &&
            event.deviceId != KeyCharacterMap.VIRTUAL_KEYBOARD && event.flags and KeyEvent.FLAG_SOFT_KEYBOARD == 0
        val right = when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> false
            KeyEvent.KEYCODE_DPAD_RIGHT -> true
            else -> null
        }
        if (right != null) {
            if (physical && event.action == KeyEvent.ACTION_UP) {
                horizontalHold.up(right)
                return true
            }
            if (physical && event.action == KeyEvent.ACTION_DOWN) {
                val repeated = event.repeatCount != 0
                val plain = horizontalHold.plainDown(right, repeated, ctrl || alt || command)
                if (!plain) {
                    if (!repeated) {
                        clearModifiers()
                        val leftAltOnly = meta and KeyEvent.META_ALT_LEFT_ON != 0 &&
                            meta and KeyEvent.META_ALT_RIGHT_ON == 0
                        val shortcut = terminalHorizontalShortcut(right, ctrl, alt, leftAltOnly, shift, command)
                        if (shortcut != null) {
                            if (canSwitchTab()) keyIn(shortcut) else hardwareEditPending()
                        }
                    }
                    return true
                }
            } else if (ctrl || alt || command) {
                // A synthetic IME chord or AltGr isn't a trusted physical shortcut,
                // and substituting an unmodified arrow would move the wrong amount.
                if (event.action == KeyEvent.ACTION_DOWN) clearModifiers()
                return true
            }
        }
        if (physical && heldChordKey != KeyEvent.KEYCODE_UNKNOWN && code == heldChordKey) {
            if (event.action == KeyEvent.ACTION_UP) heldChordKey = KeyEvent.KEYCODE_UNKNOWN
            return true
        }
        val directEdit = if (physical && code in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) terminalHardwareEdit(
            codePoint = event.getUnicodeChar(0), ctrl = ctrl, alt = alt,
            leftAltOnly = meta and KeyEvent.META_ALT_LEFT_ON != 0 && meta and KeyEvent.META_ALT_RIGHT_ON == 0,
            shift = shift, command = command,
        ) else null
        if (directEdit != null) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                clearModifiers()
                heldChordKey = code
                if (canSwitchTab()) hardwareEdit(directEdit,ctrl,alt) else hardwareEditPending()
            }
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            val letter = event.getUnicodeChar(meta)
            if (physical && event.repeatCount == 0 && !ctrl && !alt && !command && canSwitchTab() &&
                code in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z &&
                (letter in 'a'.code..'z'.code || letter in 'A'.code..'Z'.code) &&
                modifiedLetter(letter.toChar()) != null) {
                heldChordKey = code
                return true
            }
            // Other keys and editor-originated key events are never converted into chords.
            clearModifiers()
        }
        val key = if (ctrl && !alt && !command && code == KeyEvent.KEYCODE_C) {
            TerminalKey.INTERRUPT
        } else if (ctrl || command) return true else when (code) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> TerminalKey.ENTER
            KeyEvent.KEYCODE_DEL -> TerminalKey.ERASE
            KeyEvent.KEYCODE_TAB -> TerminalKey.TAB
            KeyEvent.KEYCODE_ESCAPE -> TerminalKey.ESCAPE
            KeyEvent.KEYCODE_DPAD_UP -> TerminalKey.UP
            KeyEvent.KEYCODE_DPAD_DOWN -> TerminalKey.DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> TerminalKey.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> TerminalKey.RIGHT
            KeyEvent.KEYCODE_MOVE_HOME -> TerminalKey.HOME
            KeyEvent.KEYCODE_MOVE_END -> TerminalKey.END
            KeyEvent.KEYCODE_PAGE_UP -> TerminalKey.PAGE_UP
            KeyEvent.KEYCODE_PAGE_DOWN -> TerminalKey.PAGE_DOWN
            else -> null
        }
        if (key != null) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                accent = 0
                when {
                    key == TerminalKey.ERASE && eraseComposition(draft) -> Unit
                    key == TerminalKey.ENTER -> submit(draft)
                    else -> {
                        // Even a queued Escape or interrupt is not proof that the host
                        // discarded the already sent prefix. Keep the local submit fence.
                        if (draft?.unresolved == true) interrupted = true
                        draft?.clear()
                        keyIn(key)
                        reportResolved()
                    }
                }
            }
            return true
        }
        val char = event.getUnicodeChar(meta)
        if (char == 0) return false
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (char and KeyCharacterMap.COMBINING_ACCENT != 0) {
                accent = char and KeyCharacterMap.COMBINING_ACCENT_MASK
            } else if (Character.isValidCodePoint(char)) {
                draft?.clear()
                val previous = accent
                accent = 0
                val composed = if (previous == 0) char else KeyCharacterMap.getDeadChar(previous,char)
                val value = if (composed != 0) String(Character.toChars(composed))
                    else String(Character.toChars(previous)) + String(Character.toChars(char))
                interrupted = !textIn(value)
            }
        }
        return true
    }

    private inner class Editor : BaseInputConnection(this@TerminalKeyboard,false) {
        private fun active() = connection === this && canType()
        val draft = TerminalImeText(::active) { textIn(it) }

        override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence = ""
        override fun getTextAfterCursor(n: Int, flags: Int): CharSequence = ""
        override fun getSelectedText(flags: Int): CharSequence? = null
        override fun performContextMenuAction(id: Int): Boolean {
            if (active()) clearModifiers()
            return false
        }

        private fun ordinaryText() { if (active()) clearModifiers() }

        override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
            ordinaryText()
            return accepted(text,draft.compose(text))
        }

        override fun finishComposingText(): Boolean { ordinaryText(); return draft.finish() }

        override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
            ordinaryText()
            return accepted(text,draft.commit(text))
        }

        private fun accepted(text: CharSequence, received: Boolean): Boolean {
            if (received) {
                if (text.isNotEmpty()) interrupted = false
                reportResolved()
            }
            return received
        }

        fun submit() = active() && this@TerminalKeyboard.submit(draft)
        override fun sendKeyEvent(event: KeyEvent) = active() && receiveKey(event,draft,direct = false)

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            ordinaryText()
            return active() && beforeLength == 1 && afterLength == 0 &&
                (eraseComposition(draft) || keyIn(TerminalKey.ERASE))
        }

        override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int) =
            deleteSurroundingText(beforeLength,afterLength)

        override fun performEditorAction(editorAction: Int): Boolean {
            if (!active()) return false
            clearModifiers()
            return when (editorAction) {
                EditorInfo.IME_ACTION_NONE, EditorInfo.IME_ACTION_DONE, EditorInfo.IME_ACTION_UNSPECIFIED ->
                    submit()
                else -> false
            }
        }

        override fun closeConnection() {
            if (connection === this) {
                clearModifiers()
                retireEditor()
            } else draft.clear()
            super.closeConnection()
        }
    }
}
