package com.cheji.askai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 给模型用的本地工具（白名单）。模型只能调用这里列出的几个函数，参数都做了类型和长度检查；
 * 没有任何工具能控制车辆、执行命令或打开其他应用。
 */
object Tools {

    fun definitions(kind: Mode.Tools): JSONArray = when (kind) {
        Mode.Tools.MANUAL -> JSONArray().put(
            fn(
                "search_manual", "在《2025款比亚迪宋PLUS DM-i用户手册》中检索相关内容，返回带页码的原文片段。回答车辆相关问题前必须先调用。",
                props("query" to str("检索关键词，用手册里可能出现的词，例如“胎压 标准值”“保养 周期”“充电口 打开”")), listOf("query"),
            )
        )
        Mode.Tools.MEMO -> JSONArray()
            .put(
                fn(
                    "add_memo", "新建一条备忘或待办，保存在车机上（开启推送时同时推送到车主手机）。",
                    props(
                        "content" to str("备忘内容，保留车主原话要点"),
                        "due" to str("相关时间，换算成具体日期，例如“2026-12-21 上午”；没有就留空"),
                    ),
                    listOf("content"),
                )
            )
            .put(
                fn(
                    "list_memos", "查询备忘录。",
                    props("scope" to JSONObject().put("type", "string").put("enum", JSONArray().put("today").put("pending").put("all"))
                        .put("description", "today=今天记的或今天要做的，pending=未完成，all=全部")),
                    listOf("scope"),
                )
            )
            .put(fn("delete_memo", "删除一条备忘。", props("id" to int("备忘编号；0 表示最近一条")), listOf("id")))
            .put(fn("complete_memo", "把一条备忘标记为已完成。", props("id" to int("备忘编号；0 表示最近一条")), listOf("id")))
        Mode.Tools.NONE -> JSONArray()
    }

    fun searchManual(context: Context, args: JSONObject): String {
        val q = args.optString("query").trim().take(60)
        if (q.isEmpty()) return "缺少检索关键词。"
        return Manual.load(context).answer(q)
    }

    /** 在主线程执行。 */
    fun runMemoTool(name: String, args: JSONObject, memos: MemoStore, push: (MemoStore.Item) -> Unit): String {
        fun id(): Int? = args.optInt("id", -1).let { if (it == 0) memos.lastId() else if (it > 0) it else null }
        return when (name) {
            "add_memo" -> {
                val content = args.optString("content").trim()
                if (content.length < 2) return "内容太短，没有保存。"
                val m = memos.add(content, args.optString("due"))
                push(m)
                "已保存，编号 ${m.id}。"
            }
            "list_memos" -> memos.listText(args.optString("scope", "pending"))
            "delete_memo" -> id()?.let { if (memos.removeId(it)) "已删除编号 $it。" else null } ?: "没有找到这条备忘。"
            "complete_memo" -> id()?.let { if (memos.setDone(it)) "已标记编号 $it 为完成。" else null } ?: "没有找到这条备忘。"
            else -> "不支持的操作。"
        }
    }

    private fun fn(name: String, desc: String, properties: JSONObject, required: List<String>) = JSONObject()
        .put("type", "function")
        .put(
            "function", JSONObject().put("name", name).put("description", desc).put(
                "parameters",
                JSONObject().put("type", "object").put("properties", properties).put("required", JSONArray(required)),
            )
        )

    private fun props(vararg p: Pair<String, JSONObject>) = JSONObject().also { o -> p.forEach { o.put(it.first, it.second) } }
    private fun str(d: String) = JSONObject().put("type", "string").put("description", d)
    private fun int(d: String) = JSONObject().put("type", "integer").put("description", d)
}
