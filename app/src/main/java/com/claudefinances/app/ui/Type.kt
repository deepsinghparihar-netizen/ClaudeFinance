package com.claudefinances.app.ui

import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView

/**
 * Claude's two voices, as in the Ink Launcher: a serif for Claude's own words (the total,
 * headings, empty states) and a sans for the interface.
 *
 * If assets/fonts/serif.ttf and sans.ttf exist (Anthropic Serif and Sans, copied from the
 * Claude desktop app for a local build), they are used. They are not in the public repo, so
 * the serif falls back to the bundled Source Serif 4 (SIL Open Font Licence) and the sans
 * to Google Sans on a Pixel, or the system sans elsewhere.
 */
object Type {
    private val faces = HashMap<String, Typeface>()
    private var assets: android.content.res.AssetManager? = null
    private var hasClaudeSerif = false
    private var hasClaudeSans = false
    private var systemSans: Typeface = Typeface.DEFAULT

    fun init(context: Context) {
        if (assets != null) return
        val a = context.applicationContext.assets
        assets = a
        val files = try { a.list("fonts")?.toSet().orEmpty() } catch (e: Exception) { emptySet() }
        hasClaudeSerif = "serif.ttf" in files
        hasClaudeSans = "sans.ttf" in files
        systemSans = Typeface.create("google-sans", Typeface.NORMAL) ?: Typeface.DEFAULT
    }

    private fun variable(file: String, wght: Int, opsz: Float): Typeface? {
        val o = opsz.coerceIn(16f, 48f).toInt()
        val key = "$file:$wght:$o"
        faces[key]?.let { return it }
        val a = assets ?: return null
        val face = try {
            Typeface.Builder(a, "fonts/$file")
                .setFontVariationSettings("'wght' $wght, 'opsz' $o")
                .build()
        } catch (e: Exception) {
            null
        }
        if (face != null) faces[key] = face
        return face
    }

    /** Interface text. Body 380, controls 420, labels 500. */
    fun sans(weight: Int = 380): Typeface {
        if (hasClaudeSans) variable("sans.ttf", weight, 16f)?.let { return it }
        val w = when {
            weight >= 500 -> 500
            else -> 400
        }
        return if (Build.VERSION.SDK_INT >= 28) Typeface.create(systemSans, w, false)
        else Typeface.create(systemSans, if (w >= 500) Typeface.BOLD else Typeface.NORMAL)
    }

    /** Claude's voice, with the optical size following the text size in sp. */
    fun serif(sizeSp: Float = 16f, weight: Int = 380): Typeface {
        val file = if (hasClaudeSerif) "serif.ttf" else "serif-fallback.ttf"
        return variable(file, weight, sizeSp) ?: Typeface.SERIF
    }

    /**
     * Walks a view tree and sets each TextView's face from its tag:
     * "serif" and "serif-light" for Claude's voice, "label" for section labels and
     * controls, anything else gets the body sans.
     */
    fun apply(view: View) {
        if (view is TextView) style(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) apply(view.getChildAt(i))
    }

    fun style(t: TextView) {
        val sp = t.textSize / t.resources.displayMetrics.scaledDensity
        t.typeface = when (t.tag as? String) {
            "serif" -> serif(sp, 380)
            "serif-light" -> serif(sp, 360)
            "label" -> sans(500)
            "control" -> sans(420)
            else -> sans(380)
        }
        if (t.tag == "serif" || t.tag == "serif-light") t.letterSpacing = -0.01f
    }

    fun sp(context: Context, v: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, context.resources.displayMetrics)
}
