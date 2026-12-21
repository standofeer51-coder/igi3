package com.igi.assistant

import android.content.Context
import android.content.res.AssetManager
import java.io.File
import java.io.FileOutputStream

/** Общее состояние, которое сервис пишет, а экран настроек читает. */
object Shared {
    @Volatile var lastHeard: String = ""
    @Volatile var status: String = "Остановлен"
}

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("igi", Context.MODE_PRIVATE)

    fun groqKey(c: Context): String = sp(c).getString("groq", "") ?: ""
    fun setGroqKey(c: Context, v: String) { sp(c).edit().putString("groq", v.trim()).apply() }

    fun volume(c: Context): Int = sp(c).getInt("vol", 55)
    fun setVolume(c: Context, v: Int) { sp(c).edit().putInt("vol", v).apply() }

    fun stripEnabled(c: Context): Boolean = sp(c).getBoolean("strip", true)
    fun setStripEnabled(c: Context, v: Boolean) { sp(c).edit().putBoolean("strip", v).apply() }

    fun stripVisible(c: Context): Boolean = sp(c).getBoolean("stripVis", false)
    fun setStripVisible(c: Context, v: Boolean) { sp(c).edit().putBoolean("stripVis", v).apply() }

    fun enabled(c: Context): Boolean = sp(c).getBoolean("enabled", true)
    fun setEnabled(c: Context, v: Boolean) { sp(c).edit().putBoolean("enabled", v).apply() }

    fun saveLocation(c: Context, lat: Double, lon: Double) {
        sp(c).edit().putString("lat", lat.toString()).putString("lon", lon.toString()).apply()
    }
    fun savedLocation(c: Context): Pair<Double, Double>? {
        val la = sp(c).getString("lat", null)?.toDoubleOrNull()
        val lo = sp(c).getString("lon", null)?.toDoubleOrNull()
        return if (la != null && lo != null) Pair(la, lo) else null
    }
}

/** Копирует модель распознавания из assets во внутреннюю память (один раз). */
object VoskLoader {
    fun ensure(ctx: Context): String {
        val dst = File(ctx.filesDir, "vosk-model-ru")
        val ok = File(dst, ".ok")
        if (!ok.exists()) {
            dst.deleteRecursively()
            dst.mkdirs()
            copy(ctx.assets, "vosk-model-ru", dst)
            ok.writeText("1")
        }
        return dst.absolutePath
    }

    private fun copy(am: AssetManager, path: String, dst: File) {
        val list = am.list(path) ?: emptyArray()
        if (list.isEmpty()) {
            dst.parentFile?.mkdirs()
            am.open(path).use { input ->
                FileOutputStream(dst).use { out -> input.copyTo(out) }
            }
        } else {
            dst.mkdirs()
            for (name in list) {
                copy(am, "$path/$name", File(dst, name))
            }
        }
    }
}

/** Поиск слова «Иджи» в распознанном тексте по звучанию (набор вариантов + склейка коротких слов). */
object Wake {
    private val variants = setOf(
        "иджи", "эйджи", "айджи", "эджи", "аджи", "иджей", "иджии", "ижи", "иджа",
        "эйджей", "айджей", "иджиай", "айдижиай", "эйджиай", "айджиай", "айдиджиай", "айдиджейай"
    )

    fun tokens(s: String): List<String> =
        s.lowercase().replace('ё', 'е').split(Regex("[^а-яa-z0-9]+")).filter { it.isNotEmpty() }

    /** Возвращает (начало, конец-не-включая) в списке слов или null. */
    fun find(text: String): Pair<Int, Int>? {
        val tk = tokens(text)
        for (i in tk.indices) {
            var cat = ""
            for (j in i until minOf(tk.size, i + 5)) {
                cat += tk[j]
                if (cat.length > 12) break
                if (isVariant(cat)) return Pair(i, j + 1)
            }
        }
        return null
    }

    /** Текст после слова-обращения. Если обращения нет, возвращает весь текст. */
    fun strip(text: String): String {
        val tk = tokens(text)
        val m = find(text) ?: return tk.joinToString(" ")
        return tk.drop(m.second).joinToString(" ")
    }

    private fun isVariant(cat: String): Boolean {
        if (cat in variants) return true
        if (cat.length < 5) return false
        for (v in variants) {
            if (v.length >= 5 && lev(cat, v) <= 1) return true
        }
        return false
    }

    private fun lev(a: String, b: String): Int {
        if (kotlin.math.abs(a.length - b.length) > 1) return 2
        val dp = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) dp[i][0] = i
        for (j in 0..b.length) dp[0][j] = j
        for (i in 1..a.length) {
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[i][j] = minOf(dp[i - 1][j] + 1, dp[i][j - 1] + 1, dp[i - 1][j - 1] + cost)
            }
        }
        return dp[a.length][b.length]
    }
}
