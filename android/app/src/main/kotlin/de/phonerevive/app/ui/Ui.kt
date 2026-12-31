package de.phonerevive.app.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView

/** Kleine Helfer für Oberflächen ohne XML (funktioniert ab Android 4.4 ohne Bibliotheken). */
class Ui(val ctx: Context) {
    companion object {
        /** Ältere Android-Versionen (vor 6) haben keine Farb-Emojis: Symbole dort weglassen, ✓/✗ bleiben. */
        private val noEmoji = android.os.Build.VERSION.SDK_INT < 23
        private val emojiRe = Regex("(?:[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{2712}\\x{2714}-\\x{2716}\\x{2718}-\\x{27BF}\\x{2B00}-\\x{2BFF}\\x{FE0F}\\x{200D}])+ ?")

        /** Warnzeichen, das auch auf alten Geräten erscheint. */
        val WARN: String = if (noEmoji) "!" else "⚠"

        fun clean(text: CharSequence): CharSequence {
            if (!noEmoji || text !is String) return text
            return text.replace("⚠", "!").replace(emojiRe, "").replace(Regex("^\\s+"), "").replace(Regex("\\s{2,}"), " ")
        }
    }

    fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun column(padding: Int = 20) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
    }

    fun row() = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    fun title(text: String) = TextView(ctx).apply {
        this.text = clean(text); textSize = 26f; setTypeface(typeface, Typeface.BOLD); setTextColor(0xFF0D47A1.toInt())
        setPadding(0, 0, 0, dp(8))
    }

    fun heading(text: String) = TextView(ctx).apply {
        this.text = clean(text); textSize = 18f; setTypeface(typeface, Typeface.BOLD); setTextColor(Color.BLACK)
        setPadding(0, dp(16), 0, dp(4))
    }

    fun text(text: CharSequence, size: Float = 15f, color: Int = 0xFF37474F.toInt()) = TextView(ctx).apply {
        this.text = clean(text); textSize = size; setTextColor(color); setPadding(0, dp(2), 0, dp(2))
    }

    fun mono(text: String) = TextView(ctx).apply {
        this.text = text; typeface = Typeface.MONOSPACE; textSize = 14f; setTextColor(Color.BLACK)
        setBackgroundColor(0xFFECEFF1.toInt()); setPadding(dp(8), dp(8), dp(8), dp(8)); setTextIsSelectable(true)
    }

    fun input(hint: String, value: String = "", type: Int = InputType.TYPE_CLASS_TEXT) = EditText(ctx).apply {
        this.hint = hint; setText(value); inputType = type; setSingleLine(true)
    }

    fun labeled(parent: ViewGroup, label: String, field: View): View {
        parent.addView(text(label, 14f, 0xFF546E7A.toInt()))
        parent.addView(field, LinearLayout.LayoutParams(-1, -2))
        return field
    }

    fun button(text: String, onClick: () -> Unit) = Button(ctx).apply { this.text = clean(text); setOnClickListener { onClick() } }

    fun check(text: String, checked: Boolean, enabled: Boolean = true) = CheckBox(ctx).apply {
        this.text = clean(text); isChecked = checked; isEnabled = enabled; textSize = 16f
    }

    fun radioGroup(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit): RadioGroup {
        val g = RadioGroup(ctx)
        options.forEachIndexed { i, (id, label) ->
            g.addView(RadioButton(ctx).apply { this.id = 1000 + i; text = clean(label); textSize = 16f; isChecked = id == selected; setPadding(0, dp(6), 0, dp(6)) })
        }
        g.setOnCheckedChangeListener { _, checkedId -> options.getOrNull(checkedId - 1000)?.let { onSelect(it.first) } }
        return g
    }

    fun spacer(h: Int = 12) = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(1, dp(h)) }
}
