package com.cheji.askai

/**
 * 在车机本地识别的语音指令（根据服务端返回的识别文字）。
 * 规则故意定得很严：整句话基本就是指令本身才算，普通提问里带了这些词不会误触发。
 */
sealed class Command {
    object Exit : Command()
    object NewTopic : Command()
    data class SwitchMode(val mode: Mode) : Command()
    data class Remember(val fact: String) : Command()
    data class Forget(val what: String, val all: Boolean) : Command()
    data class Memo(val text: String) : Command()
    /** “把刚才的回答记下来 / 发到我手机”：保存上一次的回答。 */
    object SaveLast : Command()
    /** “解释一下偏财，并且记下来推送到手机”：这一轮回答完后自动保存。 */
    object SaveAnswer : Command()
}

object Commands {

    private val PUNCT = Regex("[\\s，。！？、,.!?；;：:~～…“”\"'‘’]+")
    private val TAIL = Regex("(吧|啦|了吧|呀|啊|哈|嘛|哦|喔)+$")

    fun normalize(s: String): String = s.replace(PUNCT, "")

    private val EXIT = setOf(
        "不用了", "没事了", "没事", "没有了", "结束", "结束对话", "退出", "再见", "拜拜", "关闭", "关掉",
        "停止", "停", "停下", "算了", "好了不用了", "不用了谢谢", "谢谢不用了", "好了谢谢", "就这样", "关掉吧",
        "退下", "闭嘴",
    )
    private val NEW_TOPIC = setOf("新话题", "换个话题", "开始新话题", "开个新话题", "重新开始", "换一个话题")

    private val SWITCH = Regex("^(请)?(帮我)?(切换|切|换|转|进入|打开|开启|改成|改为|用)(到|成|为|回)?(.{1,8}?)(模式)?$")
    private val REMEMBER = Regex("^(请)?(你)?(帮我)?(记住)(一下)?(：|:)?(.{2,120})$")
    private val FORGET = Regex("^(请)?(你)?(帮我)?(忘掉|忘了|忘记|删掉|删除|清空|清除)(关于)?(.{0,40}?)(的)?(这条|这个|那条)?(记忆|这件事)?$")
    private val MEMO = Regex("^(请)?(帮我)?(记一下|记下来|记下|记个|记一条|备忘一下|备忘)(备忘录|备忘|待办)?(：|:)?(.{2,200})$")

    /** [allowMemo]：随身秘书模式下备忘录由模型的工具处理，这里就不再识别。 */
    fun parse(raw: String, allowMemo: Boolean = true): Command? {
        val n = normalize(raw)
        if (n.isEmpty()) return null
        val bare = n.replace(TAIL, "")
        if (n in EXIT || bare in EXIT) return Command.Exit
        if (n in NEW_TOPIC || bare in NEW_TOPIC) return Command.NewTopic

        if (n.length <= 14) {
            SWITCH.find(bare)?.let { m ->
                val target = m.groupValues[5]
                Mode.values().firstOrNull { mode -> mode.aliases.any { it == target } }?.let { return Command.SwitchMode(it) }
            }
        }

        // 用原句（保留标点）取内容，读起来更自然
        val body = raw.trim().trimEnd('。', '.', '！', '!')
        val wantsSave = allowMemo && SAVE.any { n.contains(it) }
        if (wantsSave && n.length <= 22 && REF.any { n.contains(it) }) return Command.SaveLast
        if (allowMemo) {
            MEMO.find(n)?.let { return Command.Memo(stripLead(body, MEMO_LEADS)) }
        }
        REMEMBER.find(n)?.let { return Command.Remember(stripLead(body, REMEMBER_LEADS)) }

        FORGET.find(n)?.let { m ->
            val what = m.groupValues[6]
            val all = what.contains("所有") || what.contains("全部") ||
                (what.isEmpty() && m.groupValues[8].isEmpty())
            // “忘记密码怎么办”这类提问：没有“记忆/这件事”结尾、也不是“忘掉”，就不当指令
            val explicit = m.groupValues[4] == "忘掉" || m.groupValues[9].isNotEmpty() ||
                (m.groupValues[4] in setOf("清空", "清除") && all)
            if (explicit) return Command.Forget(what, all)
        }
        // 提问里顺带要求“记下来 / 推送到手机”；“怎么把照片推送到手机”这种问法不算
        if (wantsSave && HOWTO.none { n.startsWith(it) }) return Command.SaveAnswer
        return null
    }

    private val SAVE = listOf(
        "记一下", "记下来", "记下", "记录下来", "记录一下", "存一下", "存下来", "保存下来", "保存一下",
        "推送到", "推送给我", "推到手机", "推到我手机", "推给我", "发到手机", "发到我手机", "发到我的手机", "发给我的手机", "发我手机",
    )
    private val REF = listOf("刚才", "刚刚", "上面", "你说的", "你刚说", "这段", "那段", "把这个", "把它", "把这些", "这个回答", "这个答案", "这个内容", "那个回答")
    private val HOWTO = listOf("怎么", "怎样", "如何", "为什么", "为啥")

    private val MEMO_LEADS = listOf("请", "帮我", "记一下", "记下来", "记下", "记个", "记一条", "备忘一下", "备忘", "备忘录", "待办", "：", ":", "，", ",")
    private val REMEMBER_LEADS = listOf("请", "你", "帮我", "记住", "一下", "：", ":", "，", ",")

    private fun stripLead(s: String, leads: List<String>): String {
        var t = s.trim()
        var changed = true
        while (changed) {
            changed = false
            for (l in leads) if (t.startsWith(l)) { t = t.removePrefix(l).trim(); changed = true }
        }
        return t
    }

    private val CN_NUM = mapOf('一' to 1, '两' to 2, '二' to 2, '三' to 3, '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9, '十' to 10)

    /** 从“给我讲五分钟 RAG”里取出 5；没说就返回 null。 */
    fun minutes(raw: String): Int? {
        val m = Regex("([0-9]{1,2}|[一两二三四五六七八九十]{1,3}|半)\\s*(个)?\\s*(分钟|分)").find(raw) ?: return null
        val v = m.groupValues[1]
        val n = v.toIntOrNull() ?: when {
            v == "半" -> 1
            v.length == 1 -> CN_NUM[v[0]]
            v.startsWith("十") -> 10 + (CN_NUM[v.getOrElse(1) { ' ' }] ?: 0)
            v.endsWith("十") -> (CN_NUM[v[0]] ?: 1) * 10
            else -> (CN_NUM[v[0]] ?: 0) * 10 + (CN_NUM[v.last()] ?: 0)
        } ?: return null
        return n.coerceIn(1, 15)
    }
}
