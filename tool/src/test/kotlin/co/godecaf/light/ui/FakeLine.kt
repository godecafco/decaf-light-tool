package co.godecaf.light.ui

import co.godecaf.light.line.Line
import co.godecaf.light.line.LineAnswer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * A line the test scripts: each request is answered by the first rule whose path prefix
 * matches; a rule can answer once or every time, or throw. Every request is recorded.
 */
class FakeLine : Line {
    data class Call(val method: String, val path: String, val form: Map<String, String>)

    private class Rule(val prefix: String, val once: Boolean, val answer: () -> LineAnswer)

    private val rules = ArrayList<Rule>()
    val calls = ArrayList<Call>()

    fun on(prefix: String, status: Int = 200, json: String, once: Boolean = false) {
        rules += Rule(prefix, once) { LineAnswer(status, obj(json)) }
    }

    fun fail(prefix: String, once: Boolean = false, error: () -> Exception) {
        rules += Rule(prefix, once) { throw error() }
    }

    override suspend fun get(path: String): LineAnswer = answer(Call("GET", path, emptyMap()))

    override suspend fun post(path: String, form: Map<String, String>): LineAnswer = answer(Call("POST", path, form))

    fun count(prefix: String) = calls.count { it.path.startsWith(prefix) }

    private fun answer(call: Call): LineAnswer {
        calls += call
        val rule = rules.firstOrNull { call.path.startsWith(it.prefix) } ?: error("no rule for ${call.path}")
        if (rule.once) rules.remove(rule)
        return rule.answer()
    }

    companion object {
        fun obj(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

        fun threads(limit: Boolean = false, more: Boolean = false, vararg names: String): String {
            val rows = names.mapIndexed { i, n ->
                """{"g":"iMessage;-;$n","name":"$n","group":false,"at":${1_763_300_000 - i * 100},"me":${i == 1},"preview":"hi $n","unread":false}"""
            }
            return """{"v":1,"line":{"room_epoch":0},"limit":$limit,"more":$more,"threads":[${rows.joinToString(",")}]}"""
        }
    }
}
