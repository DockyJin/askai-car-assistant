package com.cheji.askai

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 存在应用私有目录里的小 JSON 文件，原子写入，写到一半断电也不会损坏。只在主线程使用。 */
abstract class JsonStore(context: Context, name: String) {
    private val file = AtomicFile(File(context.filesDir, name))
    protected val items = ArrayList<JSONObject>()

    init {
        try {
            val arr = JSONArray(String(file.readFully(), Charsets.UTF_8))
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let(items::add)
        } catch (_: Exception) {
            // 文件不存在或损坏：从空开始
        }
    }

    protected fun save() {
        val out = file.startWrite()
        try {
            out.write(JSONArray(items).toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
        }
    }

    protected fun nextId(): Int = (items.maxOfOrNull { it.optInt("id") } ?: 0) + 1

    fun clear() {
        items.clear()
        save()
    }

    fun removeId(id: Int): Boolean {
        val ok = items.removeAll { it.optInt("id") == id }
        if (ok) save()
        return ok
    }
}

/** 长期记忆：只存车主明确说“记住…”的事实。 */
class MemoryStore(context: Context) : JsonStore(context, "memories.json") {

    data class Item(val id: Int, val fact: String, val created: Long)

    fun all(): List<Item> = items.map { Item(it.optInt("id"), it.optString("fact"), it.optLong("created")) }

    fun add(fact: String) {
        val f = fact.trim().take(200)
        if (f.length < 2 || items.any { it.optString("fact") == f }) return
        items.add(JSONObject().put("id", nextId()).put("fact", f).put("created", System.currentTimeMillis()))
        while (items.size > MAX) items.removeAt(0)
        save()
    }

    /** 删除包含关键词的记忆；关键词为空时删除最近一条。返回删掉的条数。 */
    fun forget(what: String): Int {
        if (what.isBlank()) {
            if (items.isEmpty()) return 0
            items.removeAt(items.size - 1)
            save()
            return 1
        }
        val terms = Manual.terms(what).toSet()
        val before = items.size
        items.removeAll { o ->
            val f = o.optString("fact")
            f.contains(what) || (terms.isNotEmpty() && Manual.terms(f).count { it in terms } * 2 >= terms.size)
        }
        if (items.size != before) save()
        return before - items.size
    }

    /** 拼进系统提示词的文字，最近的优先，有长度上限。 */
    fun promptText(limitChars: Int = 600): String {
        val sb = StringBuilder()
        for (o in items.asReversed()) {
            val line = "- " + o.optString("fact") + "\n"
            if (sb.length + line.length > limitChars) break
            sb.append(line)
        }
        return sb.toString()
    }

    companion object { const val MAX = 50 }
}

/** 语音备忘录：本地保存文字（不存录音）。 */
class MemoStore(context: Context) : JsonStore(context, "memos.json") {

    data class Item(val id: Int, val text: String, val due: String, val created: Long, val done: Boolean, val pushed: Boolean)

    private fun item(o: JSONObject) = Item(
        o.optInt("id"), o.optString("text"), o.optString("due"), o.optLong("created"),
        o.optBoolean("done"), o.optBoolean("pushed"),
    )

    fun all(): List<Item> = items.map(::item)

    fun add(text: String, due: String = ""): Item {
        val o = JSONObject().put("id", nextId()).put("text", text.trim().take(2000)).put("due", due.trim().take(40))
            .put("created", System.currentTimeMillis()).put("done", false).put("pushed", false)
        items.add(o)
        while (items.size > MAX) items.removeAt(0)
        save()
        return item(o)
    }

    fun setDone(id: Int, done: Boolean = true): Boolean {
        val o = items.firstOrNull { it.optInt("id") == id } ?: return false
        o.put("done", done)
        save()
        return true
    }

    fun setPushed(id: Int) {
        items.firstOrNull { it.optInt("id") == id }?.put("pushed", true)
        save()
    }

    fun lastId(): Int? = items.lastOrNull()?.optInt("id")

    /** 给模型的列表文字。 */
    fun listText(scope: String): String {
        val today = day(System.currentTimeMillis())
        val list = all().filter {
            when (scope) {
                "today" -> day(it.created) == today || it.due.contains(today)
                "pending" -> !it.done
                else -> true
            }
        }.takeLast(20)
        if (list.isEmpty()) return "没有符合条件的备忘。"
        return list.joinToString("\n") { m ->
            "#${m.id} ${if (m.done) "[已完成] " else ""}${m.text}" +
                (if (m.due.isNotEmpty()) "（时间：${m.due}）" else "") + "（记于 ${time(m.created)}）"
        }
    }

    fun exportText(): String = all().joinToString("\n") { m ->
        "${time(m.created)}\t${if (m.done) "已完成" else "待办"}\t${m.due}\t${m.text}"
    }

    companion object {
        const val MAX = 300
        fun day(t: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(t))
        fun time(t: Long): String = SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(t))
    }
}
