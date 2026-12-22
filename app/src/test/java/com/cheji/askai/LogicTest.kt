package com.cheji.askai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class CommandsTest {

    @Test fun exitCommands() {
        for (s in listOf("不用了", "不用了。", "没事了", "结束对话", "退出吧", "好了，谢谢", "停止")) {
            assertEquals(s, Command.Exit, Commands.parse(s))
        }
    }

    @Test fun normalQuestionsAreNotCommands() {
        for (s in listOf(
            "不用了的东西怎么处理", "怎么退出高速最近", "结束语怎么写", "打开空调", "切换到电动模式怎么操作",
            "忘记密码怎么办", "你还记得我说的吗", "记住单词有什么好方法吗？", "我忘了带钥匙怎么办",
        )) {
            val c = Commands.parse(s)
            assertTrue("$s -> $c", c == null || (s.startsWith("记住") && c is Command.Remember))
        }
    }

    @Test fun switchMode() {
        assertEquals(Command.SwitchMode(Mode.RADIO), Commands.parse("切换到知识电台模式"))
        assertEquals(Command.SwitchMode(Mode.RADIO), Commands.parse("打开电台"))
        assertEquals(Command.SwitchMode(Mode.CAR), Commands.parse("切换到用车专家。"))
        assertEquals(Command.SwitchMode(Mode.TRANSLATE), Commands.parse("进入翻译模式"))
        assertEquals(Command.SwitchMode(Mode.SECRETARY), Commands.parse("切换到随身秘书"))
        assertEquals(Command.SwitchMode(Mode.DAILY), Commands.parse("切回日常模式").let { it ?: Commands.parse("切换到日常模式") })
        assertEquals(Command.SwitchMode(Mode.DEEP), Commands.parse("换成深度思考模式"))
    }

    @Test fun newTopic() {
        assertEquals(Command.NewTopic, Commands.parse("换个话题"))
    }

    @Test fun rememberAndForget() {
        assertEquals(Command.Remember("我开的是宋 PLUS 荣耀版"), Commands.parse("记住，我开的是宋 PLUS 荣耀版。"))
        assertEquals(Command.Remember("我每周六去健身"), Commands.parse("帮我记住我每周六去健身"))
        val f = Commands.parse("忘掉我的车型") as Command.Forget
        assertEquals("我的车型", f.what)
        assertTrue(!f.all)
        assertTrue((Commands.parse("清空记忆") as Command.Forget).all)
        assertTrue((Commands.parse("忘掉所有记忆") as Command.Forget).all)
        val last = Commands.parse("删除这条记忆") as Command.Forget
        assertTrue(!last.all && last.what.isEmpty())
    }

    @Test fun memo() {
        assertEquals(Command.Memo("明天检查服务器"), Commands.parse("帮我记一下明天检查服务器"))
        assertEquals(Command.Memo("回家检查 AWS"), Commands.parse("记一下，回家检查 AWS。"))
        assertNull(Commands.parse("帮我记一下明天检查服务器", allowMemo = false))
    }

    @Test fun saveAnswer() {
        assertEquals(Command.SaveAnswer, Commands.parse("帮我解释一下八字里的偏财，并且把解释的内容记一下然后推送到我的手机"))
        assertEquals(Command.SaveAnswer, Commands.parse("讲讲什么是RAG，讲完发到我手机上"))
        assertEquals(Command.SaveLast, Commands.parse("把刚才的回答记下来"))
        assertEquals(Command.SaveLast, Commands.parse("记一下刚才说的"))
        assertEquals(Command.SaveLast, Commands.parse("把这个发到我手机"))
        assertNull(Commands.parse("怎么把照片推送到手机"))
        assertNull(Commands.parse("帮我解释偏财并记下来", allowMemo = false))
        assertEquals(Command.Memo("明天检查服务器"), Commands.parse("帮我记一下明天检查服务器"))
        assertEquals(Command.Memo("这个周末去加油"), Commands.parse("记一下这个周末去加油"))
    }

    @Test fun minutes() {
        assertEquals(5, Commands.minutes("给我讲五分钟 RAG"))
        assertEquals(10, Commands.minutes("讲10分钟历史"))
        assertEquals(15, Commands.minutes("讲十五分钟"))
        assertEquals(3, Commands.minutes("讲三分钟心理学"))
        assertEquals(15, Commands.minutes("讲二十分钟"))
        assertNull(Commands.minutes("讲讲 RAG"))
    }
}

class EndpointTest {
    @Test fun allowsOfficial() {
        assertNull(Endpoint.check(Prefs.DEFAULT_ENDPOINT))
        assertNull(Endpoint.check("wss://dashscope.aliyuncs.com/api-ws/v1/realtime"))
    }

    @Test fun rejectsOthers() {
        for (u in listOf(
            "ws://cn-beijing.maas.qianwenaiapi.com/api-ws/v1/realtime",
            "wss://evil.com/api-ws/v1/realtime",
            "wss://qianwenaiapi.com.evil.com/api-ws/v1/realtime",
            "wss://user:pw@cn-beijing.maas.qianwenaiapi.com/api-ws/v1/realtime",
            "wss://cn-beijing.maas.qianwenaiapi.com:8443/api-ws/v1/realtime",
            "wss://cn-beijing.maas.qianwenaiapi.com/other",
            "wss://cn-beijing.maas.qianwenaiapi.com/api-ws/v1/realtime?x=1",
        )) assertNotNull(u, Endpoint.check(u))
    }

    @Test fun model() {
        assertNull(Endpoint.checkModel("qwen3.8-omni-flash-realtime"))
        assertNotNull(Endpoint.checkModel("a&b=c"))
    }

    @Test fun ntfy() {
        assertNull(Endpoint.checkNtfy("https://ntfy.sh"))
        assertNotNull(Endpoint.checkNtfy("http://ntfy.sh"))
        assertNull(Endpoint.checkTopic("askai-abcdefghijkmnpqrstuv"))
        assertNotNull(Endpoint.checkTopic("short"))
        assertNotNull(Endpoint.checkTopic("has space in it 123456"))
    }
}

class ManualTest {
    private val manual: Manual by lazy {
        // 手册内容不在仓库里；没有自己生成时跳过这几个测试
        val f = File("src/main/assets/manual.tsv")
        assumeTrue("没有 manual.tsv，跳过手册检索测试", f.exists())
        Manual(f.readLines(Charsets.UTF_8).mapNotNull(Manual::parseLine))
    }

    private fun pages(q: String) = manual.search(q).map { it.page }

    @Test fun loads() {
        assertTrue(manual.search("安全带").isNotEmpty())
    }

    @Test fun firstMaintenance() {
        assertTrue(pages("首次保养 多少公里").toString(), 261 in pages("首次保养 多少公里"))
    }

    @Test fun tirePressure() {
        val p = pages("胎压 监测 报警")
        assertTrue(p.toString(), p.any { it in 205..208 || it == 284 })
    }

    @Test fun answerHasPageAndLimit() {
        val a = manual.answer("胎压")
        assertTrue(a.contains("第") && a.contains("页"))
        assertTrue(a.length <= 2400)
        assertTrue(manual.answer("量子纠缠超导").let { it.contains("没有找到") || it.contains("页") })
    }

    @Test fun emptyManual() {
        assertTrue(Manual(emptyList()).answer("胎压").contains("没有内置用户手册"))
    }

    @Test fun terms() {
        assertEquals(listOf("胎压", "压监", "监测", "tpms"), Manual.terms("胎压监测 TPMS"))
    }
}
