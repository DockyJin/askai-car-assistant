package com.cheji.askai

import java.net.URI

/** 只允许把语音和 Key 发到阿里官方的实时语音地址，防止被改成别人的服务器。 */
object Endpoint {
    private val ALLOWED_SUFFIX = listOf(".qianwenaiapi.com", ".aliyuncs.com")
    private val MODEL_RE = Regex("^[a-z0-9][a-z0-9.\\-]{1,63}$")

    /** 返回 null 表示合法，否则返回原因。 */
    fun check(url: String): String? {
        val u = try { URI(url.trim()) } catch (_: Exception) { return "地址格式不对" }
        if (u.scheme != "wss") return "必须是 wss:// 开头"
        val host = u.host?.lowercase() ?: return "地址里没有域名"
        if (ALLOWED_SUFFIX.none { host.endsWith(it) }) return "只允许阿里官方域名（qianwenaiapi.com / aliyuncs.com）"
        if (u.rawUserInfo != null) return "地址里不能带用户名密码"
        if (u.port != -1 && u.port != 443) return "端口只能是 443"
        if (!(u.rawPath ?: "").startsWith("/api-ws/")) return "路径应以 /api-ws/ 开头"
        if (u.rawQuery != null || u.rawFragment != null) return "地址里不要带 ? 或 # 参数"
        return null
    }

    fun checkModel(model: String): String? =
        if (MODEL_RE.matches(model.trim())) null else "模型名只能包含小写字母、数字、点和横线"

    /** ntfy 推送地址：只允许 https。 */
    fun checkNtfy(server: String): String? {
        val u = try { URI(server.trim()) } catch (_: Exception) { return "推送服务器地址格式不对" }
        if (u.scheme != "https" || u.host.isNullOrEmpty()) return "推送服务器必须是 https:// 开头"
        if (u.rawUserInfo != null) return "地址里不能带用户名密码"
        return null
    }

    private val TOPIC_RE = Regex("^[A-Za-z0-9_-]{16,64}$")
    fun checkTopic(t: String): String? =
        if (TOPIC_RE.matches(t)) null else "频道名需 16～64 位字母、数字、横线或下划线"
}
