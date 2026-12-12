package app.mindspen.android.ui.editor

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Tryb edytora na tym urządzeniu: ciągły tekst (domyślnie; przesuwa się tylko zaznaczone bloki)
 * albo każda linia osobno (każdą linię można przeciągnąć).
 */
class EditorModeStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _lines = MutableStateFlow(prefs.getBoolean("editorLines", false))
    val lines: StateFlow<Boolean> = _lines

    fun setLines(value: Boolean) {
        prefs.edit().putBoolean("editorLines", value).apply()
        _lines.value = value
    }
}
