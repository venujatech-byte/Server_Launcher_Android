package dev.serverlauncher.ui.screens

import android.content.Context
import android.os.Build
import android.text.InputType
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import uniffi.server_launcher_core.TerminalKey

/** Terminal input sink, not an editable copy of remote text. Only this focused view sends. */
internal class TerminalKeyboard(context: Context) : TextView(context) {
    var ready: () -> Boolean = { false }
    var textIn: (String) -> Boolean = { false }
    var keyIn: (TerminalKey) -> Boolean = { false }
    private var connection: Editor? = null
    private var accent = 0
    private var interrupted = false

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        isSaveEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= 29) importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        setTextIsSelectable(false)
        setOnClickListener {
            if (ready() && hasWindowFocus() && requestFocus())
                context.getSystemService(InputMethodManager::class.java)?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
        }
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

    /** Switching must not discard one half of a not-yet-submitted remote line. */
    fun canSwitchTab() = !interrupted && accent == 0 && connection?.draft?.unresolved != true

    fun accessoryErase(): Boolean {
        if (!canUseKeys()) return false
        if (hasFocus() && connection?.draft?.eraseComposition() == true) return true
        return keyIn(TerminalKey.ERASE)
    }

    private fun submit(draft: TerminalImeText?): Boolean =
        canType() && !interrupted && (draft == null || draft.finish()) && keyIn(TerminalKey.ENTER)

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(attributes: EditorInfo): InputConnection? {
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

    override fun onTextContextMenuItem(id: Int) = false

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if (!hasWindowFocus) retireEditor()
        super.onWindowFocusChanged(hasWindowFocus)
    }

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        if (!focused) retireEditor()
        super.onFocusChanged(focused,direction,previouslyFocusedRect)
    }

    override fun onDetachedFromWindow() {
        retireEditor()
        ready = { false }
        textIn = { false }
        keyIn = { false }
        super.onDetachedFromWindow()
    }

    private fun retireEditor() {
        val old = connection
        connection = null
        if (old?.draft?.unresolved == true) interrupted = true
        old?.draft?.clear()
        accent = 0
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent) =
        receiveKey(event,connection?.draft) || super.onKeyDown(keyCode,event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent) =
        receiveKey(event,connection?.draft) || super.onKeyUp(keyCode,event)

    private fun receiveKey(event: KeyEvent, draft: TerminalImeText?): Boolean {
        if (!canType()) return false
        val code = event.keyCode
        // Events injected by some keyboards provide only the left/right modifier bit.
        val meta = KeyEvent.normalizeMetaState(event.metaState)
        val ctrl = meta and KeyEvent.META_CTRL_ON != 0
        val command = meta and KeyEvent.META_META_ON != 0
        val shift = meta and KeyEvent.META_SHIFT_ON != 0
        val alt = meta and KeyEvent.META_ALT_ON != 0
        if (code == KeyEvent.KEYCODE_PASTE || code == KeyEvent.KEYCODE_INSERT && shift ||
            (ctrl || command) && code == KeyEvent.KEYCODE_V) return true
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
                    key == TerminalKey.ERASE && draft?.eraseComposition() == true -> Unit
                    key == TerminalKey.ENTER -> submit(draft)
                    else -> {
                        // Even a queued Escape or interrupt is not proof that the host
                        // discarded the already sent prefix. Keep the local submit fence.
                        if (draft?.unresolved == true) interrupted = true
                        draft?.clear()
                        keyIn(key)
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
        override fun performContextMenuAction(id: Int) = false
        override fun setComposingText(text: CharSequence, newCursorPosition: Int) =
            draft.compose(text).also { if (it && text.isNotEmpty()) interrupted = false }

        override fun finishComposingText() = draft.finish()

        override fun commitText(text: CharSequence, newCursorPosition: Int) =
            draft.commit(text).also { if (it && text.isNotEmpty()) interrupted = false }

        fun submit() = active() && this@TerminalKeyboard.submit(draft)
        override fun sendKeyEvent(event: KeyEvent) = active() && receiveKey(event,draft)

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) =
            active() && beforeLength == 1 && afterLength == 0 &&
                (draft.eraseComposition() || keyIn(TerminalKey.ERASE))

        override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int) =
            deleteSurroundingText(beforeLength,afterLength)

        override fun performEditorAction(editorAction: Int): Boolean {
            if (!active()) return false
            return when (editorAction) {
                EditorInfo.IME_ACTION_NONE, EditorInfo.IME_ACTION_DONE, EditorInfo.IME_ACTION_UNSPECIFIED ->
                    submit()
                else -> false
            }
        }

        override fun closeConnection() {
            if (connection === this) retireEditor() else draft.clear()
            super.closeConnection()
        }
    }
}
