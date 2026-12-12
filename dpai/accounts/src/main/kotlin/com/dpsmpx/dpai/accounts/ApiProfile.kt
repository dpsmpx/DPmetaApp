package com.dpsmpx.dpai.accounts

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.DiagnosticCollector
import com.dpsmpx.dpai.core.ids.AccountId
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.FormatHeader
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonBool
import com.dpsmpx.dpai.core.serialization.JsonFields
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.serialization.JsonValue
import java.net.URI
import java.net.URISyntaxException

/**
 * Провайдер API-профиля (D-98). [fixedBaseUrl] — адрес API провайдера с
 * версией пути; у OpenAI-совместимого его задаёт человек (OpenAI,
 * OpenRouter, DeepSeek, Mistral, свой сервер).
 */
enum class ProviderKind(val key: String, val fixedBaseUrl: String?) {
    ANTHROPIC("anthropic", "https://api.anthropic.com/v1"),
    OPENAI_COMPATIBLE("openai-compatible", null),
    GEMINI("gemini", "https://generativelanguage.googleapis.com/v1beta"),
    ;

    companion object {
        fun byKey(key: String): ProviderKind? = entries.firstOrNull { it.key == key }
    }
}

/**
 * API-профиль — отдельный вид аккаунта, не слот (D-98, `DPmetaApp:D-44`):
 * ходы Claude Code идут по подписке (D-29), профиль — для чата с моделью
 * по ключу. Ключа здесь нет: его держит хранилище ключей оболочки
 * (Android Keystore), документ профиля — только ссылка по [id] (D-14).
 *
 * [customHostAllowed] — человек отдельной отметкой разрешил адрес своего
 * сервера, которого нет во встроенном списке (`ProviderHosts`).
 * [maxOutputTokens] — предел длины ответа; `null` — по умолчанию провайдера.
 */
data class ApiProfile(
    val id: AccountId,
    val name: String,
    val kind: ProviderKind,
    val baseUrl: String,
    val model: String,
    val maxOutputTokens: Int?,
    val customHostAllowed: Boolean,
    val capabilities: ModelCapabilities? = null,
    val customEfforts: CustomEfforts? = null,
    val customAttachments: CustomAttachments? = null,
) {
    /** Хост [baseUrl] в нижнем регистре, IPv6 — без скобок (как сверяет список адресов); адрес проверен при создании. */
    val host: String get() = URI(baseUrl).host.lowercase().removeSurrounding("[", "]")
}

/** Явно заявленные человеком уровни reasoning_effort, только для точной модели и endpoint. */
data class CustomEfforts(val binding: String, val levels: List<String>) {
    init {
        require(binding.matches(Regex("[0-9a-f]{64}")))
        require(levels.isNotEmpty() && levels == LEVELS.filter { it in levels })
    }

    fun matches(profile: ApiProfile): Boolean = eligible(profile) && binding == ModelCapabilities.binding(profile)

    fun json(): JsonObject = JsonObject.of("binding" to JsonString(binding),
        "levels" to JsonArray(levels.map(::JsonString)))

    companion object {
        val LEVELS = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max")

        fun eligible(profile: ApiProfile): Boolean = profile.kind == ProviderKind.OPENAI_COMPATIBLE &&
            profile.model.isNotBlank() && profile.host !in setOf("api.openai.com", ApiPresets.XAI_HOST, ApiPresets.DEEPSEEK_HOST)

        fun read(raw: JsonValue): CustomEfforts? {
            val obj = raw as? JsonObject ?: return null
            if (obj.fields.keys != setOf("binding", "levels")) return null
            val binding = (obj["binding"] as? JsonString)?.value ?: return null
            val items = (obj["levels"] as? JsonArray)?.items ?: return null
            val levels = items.map { (it as? JsonString)?.value ?: return null }
            return runCatching { CustomEfforts(binding, levels) }.getOrNull()
        }
    }
}

/** Явное согласие на wire-формат вложений и локальный резерв токенов, не измерение провайдера. */
data class CustomAttachments(val binding: String, val imageTokens: Int?, val pdfPageTokens: Int?,
                             val webp: Boolean = false, val gif: Boolean = false) {
    init {
        require(binding.matches(Regex("[0-9a-f]{64}")))
        require(imageTokens != null || pdfPageTokens != null)
        require(imageTokens != null || (!webp && !gif))
        require(imageTokens == null || imageTokens in 1..MAX_TOKENS)
        require(pdfPageTokens == null || pdfPageTokens in 1..MAX_TOKENS)
    }

    fun matches(profile: ApiProfile): Boolean = CustomEfforts.eligible(profile) && binding == ModelCapabilities.binding(profile)

    fun json(): JsonObject = JsonObject.of("binding" to JsonString(binding)).let { base ->
        JsonObject(base.fields + listOfNotNull(
            if (webp) "webp" to JsonBool(true) else null,
            if (gif) "gif" to JsonBool(true) else null,
            imageTokens?.let { "imageTokens" to JsonNumber.of(it) },
            pdfPageTokens?.let { "pdfPageTokens" to JsonNumber.of(it) },
        ).toMap())
    }

    companion object {
        const val MAX_TOKENS = 1_000_000

        fun read(raw: JsonValue, version: Int): CustomAttachments? {
            val obj = raw as? JsonObject ?: return null
            val fields = setOf("binding", "imageTokens", "pdfPageTokens")
            val allowed = if (version >= 5) fields + setOf("webp", "gif") else fields
            if (obj.fields.keys.any { it !in allowed }) return null
            fun flag(key: String) = key in obj.fields && (obj[key] as JsonBool).value
            val binding = (obj["binding"] as? JsonString)?.value ?: return null
            fun count(key: String): Int? {
                if (key !in obj.fields) return null
                val n = (obj[key] as? JsonNumber)?.toLongExact()
                require(n != null && n in 1L..MAX_TOKENS.toLong())
                return n.toInt()
            }
            return runCatching { CustomAttachments(binding, count("imageTokens"), count("pdfPageTokens"), flag("webp"), flag("gif")) }.getOrNull()
        }
    }
}

/** Готовые адреса OpenAI-совместимых провайдеров (D-98): выбор вместо ручного ввода. */
object ApiPresets {
    data class Preset(val name: String, val baseUrl: String)

    const val OPENAI_BASE_URL = "https://api.openai.com/v1"
    const val XAI_HOST = "api.x.ai"
    const val XAI_BASE_URL = "https://$XAI_HOST/v1"
    const val DEEPSEEK_HOST = "api.deepseek.com"
    const val DEEPSEEK_BASE_URL = "https://$DEEPSEEK_HOST/v1"

    val OPENAI_COMPATIBLE: List<Preset> = listOf(
        Preset("OpenAI", OPENAI_BASE_URL),
        Preset("xAI (Grok)", XAI_BASE_URL),
        Preset("OpenRouter", "https://openrouter.ai/api/v1"),
        Preset("DeepSeek", DEEPSEEK_BASE_URL),
        Preset("Mistral", "https://api.mistral.ai/v1"),
    )

    /**
     * Локальные модели (D-105): llama.cpp на телефоне — свой порт на
     * `127.0.0.1`; на ПК — Ollama или сервер llama.cpp по адресу частной
     * сети, который вводит человек (D-68). Ключа у них нет.
     */
    const val PHONE_LLAMA_PORT: Int = 8080

    fun phoneLlama(port: Int = PHONE_LLAMA_PORT): Preset = Preset("Телефон: llama.cpp", "http://127.0.0.1:$port/v1")

    fun pcOllama(host: String): Preset = Preset("ПК: Ollama", "http://$host:11434/v1")

    fun pcLlama(host: String): Preset = Preset("ПК: llama.cpp", "http://$host:8080/v1")
}

/** Проверка полей профиля: что сохраняется, то и годится для запроса. */
object ApiProfiles {
    const val MAX_NAME = 64
    const val MAX_URL = 256
    const val MAX_MODEL = 128
    const val MAX_OUTPUT_TOKENS = 1_000_000

    /** Модель: латиница, цифры и `._:/@-` — так пишут имена OpenAI, OpenRouter, Gemini и Ollama. */
    private val MODEL = Regex("[A-Za-z0-9._:/@+-]*")

    fun validModel(model: String): Boolean = model.length <= MAX_MODEL && MODEL.matches(model)

    /** Старые формы сохраняют сведения только для той же модели и адреса. */
    fun retainCapabilities(previous: ApiProfile?, next: ApiProfile): ApiProfile = if (next.capabilities != null) next else
        next.copy(capabilities = previous?.capabilities?.takeIf { it.binding == ModelCapabilities.binding(next) })

    fun form(
        id: AccountId,
        name: String,
        kind: ProviderKind,
        baseUrl: String,
        model: String,
        maxOutputTokens: Int?,
        customHostAllowed: Boolean,
    ): Outcome<ApiProfile> {
        val n = name.trim()
        val m = model.trim()
        val url = (kind.fixedBaseUrl ?: baseUrl.trim()).trimEnd('/')
        return when {
            n.isEmpty() || n.length > MAX_NAME || n.any { it.isISOControl() } ->
                Outcome.failure(DiagCode.VALUE_INVALID, "имя профиля — 1…$MAX_NAME знаков без управляющих", "profile")
            !validModel(m) ->
                Outcome.failure(DiagCode.VALUE_INVALID, "модель — до $MAX_MODEL знаков: латиница, цифры и ._:/@+-", "profile")
            maxOutputTokens != null && maxOutputTokens !in 1..MAX_OUTPUT_TOKENS ->
                Outcome.failure(DiagCode.VALUE_INVALID, "предел ответа — 1…$MAX_OUTPUT_TOKENS токенов", "profile")
            else -> baseUrl(url).let { bad ->
                if (bad != null) {
                    Outcome.failure(DiagCode.VALUE_INVALID, bad, "profile")
                } else {
                    // У Anthropic и Gemini адрес свой и встроенный: отметка своего адреса не нужна.
                    Outcome.success(ApiProfile(id, n, kind, url, m, maxOutputTokens, customHostAllowed && kind.fixedBaseUrl == null))
                }
            }
        }
    }

    /** Почему адрес API не годится; `null` — годится. Только http(s), хост, без входа, запроса и якоря. */
    fun baseUrl(url: String): String? {
        if (url.isEmpty() || url.length > MAX_URL) return "адрес API — 1…$MAX_URL знаков"
        val u = try {
            URI(url)
        } catch (_: URISyntaxException) {
            return "адрес API не разбирается"
        }
        val scheme = u.scheme?.lowercase()
        return when {
            scheme != "https" && scheme != "http" -> "адрес API — https:// (http:// — только своя сеть)"
            u.host.isNullOrEmpty() -> "в адресе API нет хоста"
            u.userInfo != null -> "имя и пароль в адресе запрещены — ключ вводится отдельно"
            u.rawQuery != null || u.rawFragment != null -> "адрес API — без ?запроса и #якоря"
            else -> null
        }
    }
}

/** Профили приложения — документ `dpai.api-profiles` (`docs/DATA_MODEL.md`); ключей в нём нет. */
object ApiProfileBook {
    const val FORMAT = "dpai.api-profiles"
    const val VERSION = 5
    const val MAX_PROFILES = 64

    fun toJson(profiles: List<ApiProfile>): JsonObject = JsonObject(
        linkedMapOf(
            *FormatHeader.write(FORMAT, VERSION),
            "profiles" to JsonArray(
                profiles.map { p ->
                    JsonObject(
                        linkedMapOf<String, JsonValue>(
                            "id" to JsonString(p.id.value),
                            "name" to JsonString(p.name),
                            "provider" to JsonString(p.kind.key),
                            "baseUrl" to JsonString(p.baseUrl),
                            "model" to JsonString(p.model),
                            "customHost" to JsonBool(p.customHostAllowed),
                        ).also { m ->
                            p.maxOutputTokens?.let { m["maxOutputTokens"] = JsonNumber.of(it) }
                            p.capabilities?.let { m["capabilities"] = it.json() }
                            p.customEfforts?.let { m["customEfforts"] = it.json() }
                            p.customAttachments?.let { m["customAttachments"] = it.json() }
                        },
                    )
                },
            ),
        ),
    )

    /**
     * Чтение строгое (D-09): неизвестное поле, чужой провайдер, недопустимое
     * значение — находка с путём, а не профиль «похожий» (D-05); документ с
     * находкой не читается целиком.
     */
    fun fromJson(value: JsonValue): Outcome<List<ApiProfile>> {
        val d = DiagnosticCollector()
        val f = JsonFields.root(value, d) ?: return Outcome.Failure(d.all)
        val version = FormatHeader.read(f, FORMAT, 1..VERSION, d) ?: return Outcome.Failure(d.all)
        val items = f.array("profiles")?.items.orEmpty()
        f.finish()
        if (items.size > MAX_PROFILES) d.error(DiagCode.VALUE_INVALID, "профилей больше $MAX_PROFILES", "$.profiles")
        val out = items.take(MAX_PROFILES).mapIndexedNotNull { i, item ->
            val at = "$.profiles[$i]"
            val obj = item as? JsonObject ?: return@mapIndexedNotNull null.also { d.error(DiagCode.FIELD_TYPE, "ожидался объект", at) }
            val p = JsonFields(obj, at, d)
            val id = p.string("id")?.let { IdKinds.ACCOUNT.parse(it).valueOrNull() }
            val name = p.string("name")
            val kind = p.string("provider")?.let(ProviderKind::byKey)
            val baseUrl = p.string("baseUrl")
            val model = p.string("model")
            val custom = p.boolean("customHost")
            val max = p.optLong("maxOutputTokens")
            val capabilities = if (version >= 2) p.raw("capabilities", required = false)?.let { raw ->
                when (val read = ModelCapabilities.read(raw)) {
                    is Outcome.Success -> read.value
                    is Outcome.Failure -> null.also { read.errors.forEach { d.error(it.code, it.message, "$at.capabilities") } }
                }
            } else null
            val customEfforts = if (version >= 3) p.raw("customEfforts", required = false)?.let { raw ->
                CustomEfforts.read(raw) ?: null.also { d.error(DiagCode.VALUE_INVALID, "неверные уровни усилия", "$at.customEfforts") }
            } else null
            val customAttachments = if (version >= 4) p.raw("customAttachments", required = false)?.let { raw ->
                CustomAttachments.read(raw, version) ?: null.also { d.error(DiagCode.VALUE_INVALID, "неверный резерв вложений", "$at.customAttachments") }
            } else null
            p.finish()
            if (id == null || name == null || kind == null || baseUrl == null || model == null || custom == null) {
                d.error(DiagCode.VALUE_INVALID, "профиль неполон, id не аккаунта или провайдер неизвестен", at)
                return@mapIndexedNotNull null
            }
            if (kind.fixedBaseUrl != null && baseUrl != kind.fixedBaseUrl) {
                d.error(DiagCode.VALUE_INVALID, "адрес ${kind.key} — только встроенный", "$at.baseUrl")
                return@mapIndexedNotNull null
            }
            val maxInt = max?.let { if (it in 1..ApiProfiles.MAX_OUTPUT_TOKENS.toLong()) it.toInt() else -1 }
            when (val r = ApiProfiles.form(id, name, kind, baseUrl, model, maxInt, custom)) {
                is Outcome.Success -> if (capabilities == null || capabilities.binding == ModelCapabilities.binding(r.value)) {
                    if (customEfforts != null && !customEfforts.matches(r.value)) {
                        null.also { d.error(DiagCode.STATE_CONFLICT, "уровни усилия относятся к другой модели или адресу", "$at.customEfforts") }
                    } else if (customAttachments != null && !customAttachments.matches(r.value)) {
                        null.also { d.error(DiagCode.STATE_CONFLICT, "вложения относятся к другой модели или адресу", "$at.customAttachments") }
                    } else r.value.copy(capabilities = capabilities, customEfforts = customEfforts, customAttachments = customAttachments)
                } else null.also { d.error(DiagCode.STATE_CONFLICT, "сведения относятся к другой модели или адресу", "$at.capabilities.binding") }
                is Outcome.Failure -> null.also { r.errors.forEach { e -> d.error(e.code, e.message, at) } }
            }
        }
        val ids = out.groupBy { it.id }.filterValues { it.size > 1 }.keys
        ids.forEach { d.error(DiagCode.VALUE_INVALID, "id профиля повторяется: ${it.value}", "$.profiles") }
        return if (d.hasErrors) Outcome.Failure(d.all) else Outcome.success(out, d.all)
    }
}
