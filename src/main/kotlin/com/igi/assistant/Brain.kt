package com.igi.assistant

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.provider.AlarmClock
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** Разбор запроса: часы, дата, будильник, таймер, напоминание, погода, остальное идёт в Groq. */
object Brain {
    class Reply(val text: String, val ok: Boolean)

    private const val SYSTEM =
        "Ты Иджи, голосовой помощник на телефоне. Отвечай по-русски, максимально коротко: " +
            "одно-два предложения, без списков, без markdown, без эмодзи. " +
            "Числа и единицы пиши так, чтобы их было удобно произнести вслух."

    fun answer(ctx: Context, raw: String, history: List<Pair<String, String>>): Reply {
        val tk = Wake.tokens(raw)
        val t = tk.joinToString(" ")
        localIntent(ctx, t, tk)?.let { return it }
        return askGroq(ctx, raw, history)
    }

    // ---------------------------------------------------------------- локальные команды

    private fun localIntent(ctx: Context, t: String, tk: List<String>): Reply? {
        if (Regex("(который час|сколько времени|сколько сейчас времени|сколько время)").containsMatchIn(t)) {
            val c = Calendar.getInstance()
            return Reply(String.format(Locale("ru"), "Сейчас %d:%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE)), true)
        }
        if (Regex("(какое сегодня число|какой сегодня день|какая сегодня дата|какое число)").containsMatchIn(t)) {
            val f = SimpleDateFormat("d MMMM, EEEE", Locale("ru"))
            return Reply("Сегодня " + f.format(Date()), true)
        }
        if (t.contains("погод")) return weather(ctx)
        if (t.contains("будильник")) return alarmCommand(ctx, tk)
        if (t.contains("таймер")) return timerCommand(ctx, tk)
        if (t.contains("напомни")) return reminderCommand(ctx, tk)
        return null
    }

    private fun alarmCommand(ctx: Context, tk: List<String>): Reply {
        val c = clock(tk, 0) ?: return Reply("Не расслышал, на какое время поставить будильник", false)
        val ok = launch(ctx, Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, c.h)
            .putExtra(AlarmClock.EXTRA_MINUTES, c.m)
            .putExtra(AlarmClock.EXTRA_MESSAGE, "Иджи")
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
        return if (ok) Reply(String.format(Locale("ru"), "Будильник на %d:%02d", c.h, c.m), true)
        else Reply("Не получилось поставить будильник", false)
    }

    private fun timerCommand(ctx: Context, tk: List<String>): Reply {
        val d = duration(tk) ?: return Reply("Не расслышал, на сколько поставить таймер", false)
        val ok = launch(ctx, Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, d.sec)
            .putExtra(AlarmClock.EXTRA_MESSAGE, "Иджи")
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
        return if (ok) Reply("Таймер на " + fmtDur(d.sec), true) else Reply("Не получилось поставить таймер", false)
    }

    private fun reminderCommand(ctx: Context, tk: List<String>): Reply {
        val dur = duration(tk)
        if (dur != null) {
            val skip = HashSet<Int>()
            for (i in dur.start until dur.end) skip.add(i)
            if (dur.start > 0 && tk[dur.start - 1] == "через") skip.add(dur.start - 1)
            val msg = message(tk, skip)
            val ok = launch(ctx, Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, dur.sec)
                .putExtra(AlarmClock.EXTRA_MESSAGE, msg)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
            return if (ok) Reply("Напомню через " + fmtDur(dur.sec), true) else Reply("Не получилось поставить напоминание", false)
        }
        val vIdx = tk.indexOf("в")
        val c = if (vIdx >= 0) clock(tk, vIdx + 1) else null
        if (c != null) {
            val skip = HashSet<Int>()
            skip.add(vIdx)
            for (i in c.start until c.end) skip.add(i)
            val msg = message(tk, skip)
            val ok = launch(ctx, Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, c.h)
                .putExtra(AlarmClock.EXTRA_MINUTES, c.m)
                .putExtra(AlarmClock.EXTRA_MESSAGE, msg)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
            return if (ok) Reply(String.format(Locale("ru"), "Напомню в %d:%02d", c.h, c.m), true)
            else Reply("Не получилось поставить напоминание", false)
        }
        return Reply("Не расслышал, когда напомнить", false)
    }

    private fun message(tk: List<String>, skip: Set<Int>): String {
        val drop = setOf("напомни", "мне", "что")
        val out = ArrayList<String>()
        for (i in tk.indices) {
            if (i in skip || tk[i] in drop) continue
            out.add(tk[i])
        }
        val s = out.joinToString(" ")
        return if (s.isBlank()) "Напоминание" else s
    }

    private fun launch(ctx: Context, i: Intent): Boolean {
        return try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
            true
        } catch (e: Exception) {
            false
        }
    }

    // ---------------------------------------------------------------- числа и время словами

    private val ones = mapOf(
        "ноль" to 0, "один" to 1, "одна" to 1, "одну" to 1, "два" to 2, "две" to 2, "три" to 3,
        "четыре" to 4, "пять" to 5, "шесть" to 6, "семь" to 7, "восемь" to 8, "девять" to 9,
        "десять" to 10, "одиннадцать" to 11, "двенадцать" to 12, "тринадцать" to 13,
        "четырнадцать" to 14, "пятнадцать" to 15, "шестнадцать" to 16, "семнадцать" to 17,
        "восемнадцать" to 18, "девятнадцать" to 19
    )
    private val tens = mapOf("двадцать" to 20, "тридцать" to 30, "сорок" to 40, "пятьдесят" to 50, "шестьдесят" to 60)

    /** Число, начинающееся на позиции i: (значение, следующая позиция). */
    private fun num(tk: List<String>, i: Int): Pair<Int, Int>? {
        if (i >= tk.size) return null
        val w = tk[i]
        val digits = w.toIntOrNull()
        if (digits != null) return Pair(digits, i + 1)
        val t = tens[w]
        if (t != null) {
            val nx = if (i + 1 < tk.size) ones[tk[i + 1]] else null
            return if (nx != null && nx in 1..9) Pair(t + nx, i + 2) else Pair(t, i + 1)
        }
        val o = ones[w]
        if (o != null) return Pair(o, i + 1)
        return null
    }

    private class Clock(val h: Int, val m: Int, val start: Int, val end: Int)

    private fun clock(tk: List<String>, from: Int): Clock? {
        for (i in from until tk.size) {
            val first = num(tk, i) ?: continue
            var h = first.first
            if (h > 23) continue
            var j = first.second
            if (j < tk.size && tk[j].startsWith("час")) j++
            var m = 0
            val second = num(tk, j)
            if (second != null && second.first <= 59) {
                m = second.first
                j = second.second
                if (m == 0) {
                    val third = num(tk, j)
                    if (third != null && third.first in 0..9) {
                        m = third.first
                        j = third.second
                    }
                }
                if (j < tk.size && tk[j].startsWith("минут")) j++
            }
            val mod = if (j < tk.size) tk[j] else ""
            if (mod == "вечера" || mod == "дня") {
                if (h in 1..11) h += 12
                j++
            } else if (mod == "ночи") {
                if (h == 12) h = 0
                j++
            } else if (mod == "утра") {
                j++
            }
            return Clock(h, m, i, j)
        }
        return null
    }

    private class Dur(val sec: Int, val start: Int, val end: Int)

    private fun duration(tk: List<String>): Dur? {
        for (i in tk.indices) {
            val w = tk[i]
            if (w == "полчаса") return Dur(1800, i, i + 1)
            if ((w == "час") && i > 0 && (tk[i - 1] == "через" || tk[i - 1] == "на")) return Dur(3600, i, i + 1)
            val n = num(tk, i) ?: continue
            val u = if (n.second < tk.size) tk[n.second] else continue
            val mult = when {
                u.startsWith("секунд") -> 1
                u.startsWith("минут") -> 60
                u == "час" || u == "часа" || u == "часов" -> 3600
                else -> 0
            }
            if (mult > 0) return Dur(n.first * mult, i, n.second + 1)
        }
        return null
    }

    private fun plural(n: Int, one: String, few: String, many: String): String {
        val a = n % 100
        val b = n % 10
        return when {
            a in 11..14 -> many
            b == 1 -> one
            b in 2..4 -> few
            else -> many
        }
    }

    private fun fmtDur(sec: Int): String {
        return when {
            sec % 3600 == 0 -> { val h = sec / 3600; "$h " + plural(h, "час", "часа", "часов") }
            sec % 60 == 0 -> { val m = sec / 60; "$m " + plural(m, "минуту", "минуты", "минут") }
            else -> "$sec " + plural(sec, "секунду", "секунды", "секунд")
        }
    }

    // ---------------------------------------------------------------- погода

    fun refreshLocation(ctx: Context) {
        val l = lastLocation(ctx)
        if (l != null) Prefs.saveLocation(ctx, l.latitude, l.longitude)
    }

    private fun lastLocation(ctx: Context): Location? {
        val coarse = ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val fine = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!coarse && !fine) return null
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        var best: Location? = null
        for (p in lm.getProviders(true)) {
            val l = try { lm.getLastKnownLocation(p) } catch (e: SecurityException) { null } ?: continue
            val b = best
            if (b == null || l.time > b.time) best = l
        }
        return best
    }

    private fun weather(ctx: Context): Reply {
        val live = lastLocation(ctx)
        if (live != null) Prefs.saveLocation(ctx, live.latitude, live.longitude)
        val pos = if (live != null) Pair(live.latitude, live.longitude) else Prefs.savedLocation(ctx)
            ?: return Reply("Не знаю, где ты. Открой Иджи и разреши геолокацию", false)
        val url = "https://api.open-meteo.com/v1/forecast?latitude=${pos.first}&longitude=${pos.second}" +
            "&current=temperature_2m,weather_code,wind_speed_10m&wind_speed_unit=ms&timezone=auto"
        val cur = JSONObject(httpGet(url)).getJSONObject("current")
        val temp = cur.getDouble("temperature_2m").roundToInt()
        val code = cur.getInt("weather_code")
        val wind = cur.getDouble("wind_speed_10m").roundToInt()
        val tw = when {
            temp < 0 -> "минус " + (-temp)
            temp > 0 -> "плюс $temp"
            else -> "ноль"
        }
        return Reply("Сейчас $tw, ${weatherWord(code)}, ветер $wind " + plural(wind, "метр", "метра", "метров") + " в секунду", true)
    }

    private fun weatherWord(code: Int): String = when (code) {
        0 -> "ясно"
        1, 2 -> "малооблачно"
        3 -> "пасмурно"
        45, 48 -> "туман"
        in 51..57 -> "морось"
        in 61..67 -> "дождь"
        in 71..77 -> "снег"
        in 80..82 -> "ливень"
        85, 86 -> "снегопад"
        in 95..99 -> "гроза"
        else -> "облачно"
    }

    private fun httpGet(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000
            c.readTimeout = 10000
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    // ---------------------------------------------------------------- Groq

    private fun askGroq(ctx: Context, userText: String, history: List<Pair<String, String>>): Reply {
        val key = Prefs.groqKey(ctx)
        if (key.isBlank()) return Reply("Нет ключа Groq. Открой Иджи и вставь ключ", false)
        val msgs = JSONArray()
        msgs.put(JSONObject().put("role", "system").put("content", SYSTEM))
        for ((q, a) in history.takeLast(4)) {
            msgs.put(JSONObject().put("role", "user").put("content", q))
            msgs.put(JSONObject().put("role", "assistant").put("content", a))
        }
        msgs.put(JSONObject().put("role", "user").put("content", userText))

        fun body(effort: Boolean): String {
            val o = JSONObject()
            o.put("model", "openai/gpt-oss-120b")
            o.put("messages", msgs)
            o.put("temperature", 0.4)
            o.put("max_completion_tokens", 800)
            if (effort) o.put("reasoning_effort", "low")
            return o.toString()
        }

        var r = post("https://api.groq.com/openai/v1/chat/completions", key, body(true))
        if (r.first == 400) r = post("https://api.groq.com/openai/v1/chat/completions", key, body(false))
        if (r.first == 401) return Reply("Ключ Groq не подходит. Проверь его в настройках", false)
        if (r.first !in 200..299) return Reply("Сервер ответил ошибкой " + r.first, false)
        val txt = JSONObject(r.second).getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").optString("content")
        val clean = txt.replace(Regex("[*#`_>]"), "").trim()
        if (clean.isEmpty()) return Reply("Не получил ответа, попробуй ещё раз", false)
        return Reply(clean, true)
    }

    private fun post(url: String, key: String, body: String): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 10000
            c.readTimeout = 30000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Authorization", "Bearer $key")
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val txt = stream?.bufferedReader()?.use { it.readText() } ?: ""
            return Pair(code, txt)
        } finally {
            c.disconnect()
        }
    }
}
