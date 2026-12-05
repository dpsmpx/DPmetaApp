package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonNull
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonParser
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.serialization.json
import com.dpsmpx.dpai.execution.target.TargetPlatform
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2

/** Наблюдения из конфигурации, без запуска компилятора, Gradle и команд из файлов. */
internal object PlatformReports {
    const val COMPILE_DATABASE_LIMIT = 8 * 1024 * 1024
    private const val ANDROID = "http://schemas.android.com/apk/res/android"
    private val COMPONENTS = setOf("activity", "activity-alias", "service", "receiver", "provider")
    private val ANDROID_NAME = Regex("[A-Za-z0-9_$.]{1,240}")

    fun compileDatabase(text: String, projectRoot: String, platform: TargetPlatform, allowed: (String) -> Boolean,
        cancelled: () -> Boolean): Outcome<JsonObject> {
        if (cancelled()) return interrupted()
        val parsed = JsonParser(JsonParser.Limits(COMPILE_DATABASE_LIMIT, 12)).parse(text)
        if (parsed is Outcome.Failure) return parsed
        val entries = (parsed.valueOrNull() as? JsonArray)?.items ?: return invalid("база команд должна быть массивом JSON")
        if (entries.size > 20000) return invalid("в базе больше 20000 команд")
        val files = linkedMapOf<String, Int>()
        var excluded = 0
        for ((index, item) in entries.withIndex()) {
            if (cancelled()) return interrupted()
            val entry = item as? JsonObject ?: return invalid("команда №${index + 1} должна быть объектом")
            fun field(key: String) = (entry[key] as? JsonString)?.value?.takeIf { it.isNotBlank() }
            val directory = field("directory") ?: return invalid("у команды №${index + 1} нет рабочего каталога")
            val source = field("file") ?: return invalid("у команды №${index + 1} нет исходного файла")
            val args = (entry["arguments"] as? JsonArray)?.items
            if (field("command") == null && (args.isNullOrEmpty() || args.any { it !is JsonString })) {
                return invalid("у команды №${index + 1} нет строки command или массива arguments")
            }
            val path = relativeSource(projectRoot, directory, source, platform)?.takeIf(allowed)
            if (path == null) excluded++ else files.merge(path, 1, Int::plus)
        }
        val multiple = files.filterValues { it > 1 }
        return Outcome.success(JsonObject.of(
            "basis" to json("COMPILE_COMMANDS"), "sha256" to json(Hashing.sha256(text).hex),
            "entries" to json(entries.size), "projectFiles" to json(files.size), "excludedEntries" to json(excluded),
            "files" to ProjectSurvey.strings(files.keys.sorted().take(80)),
            "filesWithMultipleCommands" to json(multiple.size),
            "multipleCommands" to JsonArray(multiple.entries.sortedBy { it.key }.take(30).map { (path, count) ->
                JsonObject.of("path" to json(path), "commands" to json(count))
            }),
            "truncated" to json(files.size > 80 || multiple.size > 30), "freshnessVerified" to json(false),
            "note" to json("Показаны исходники внутри дерева. Флаги и команды не передаются. Свежесть базы и результат сборки проверяются отдельно."),
        ))
    }

    internal fun relativeSource(root: String, directory: String, source: String, platform: TargetPlatform,
        permitted: (String) -> Boolean = DevelopmentTools::safePath): String? {
        val windows = platform == TargetPlatform.WINDOWS
        fun separators(path: String) = if (windows) path.replace('\\', '/') else path
        fun absolute(path: String) = path.startsWith('/') || windows && path.length >= 3 && path[1] == ':' && path[2] == '/'
        fun normalize(path: String): List<String>? {
            val parts = ArrayList<String>()
            for (part in path.split('/')) when (part) {
                "", "." -> Unit
                ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.lastIndex)
                else -> parts.add(part)
            }
            return parts
        }
        val origin = separators(root)
        val working = separators(directory)
        val file = separators(source)
        if (!absolute(origin) || listOf(working, file).any { it.length > 4096 || it.any(Char::isISOControl) }) return null
        val absoluteDir = if (absolute(working)) working else "$origin/$working"
        val fullSource = if (absolute(file)) file else "$absoluteDir/$file"
        val originParts = normalize(origin) ?: return null
        val fileParts = normalize(fullSource) ?: return null
        if (fileParts.size <= originParts.size || originParts.indices.any { !originParts[it].equals(fileParts[it], ignoreCase = windows) }) return null
        return fileParts.drop(originParts.size).joinToString("/").takeIf(permitted)
    }

    fun androidManifest(text: String, cancelled: () -> Boolean): Outcome<JsonObject> {
        data class Component(val type: String, val name: String?, val exported: String?, var filter: Boolean = false)
        var minSdk: String? = null
        var targetSdk: String? = null
        var sdkCount = 0
        var elements = 0
        val tags = mutableListOf<String>()
        val permissions = sortedSetOf<String>()
        val components = mutableListOf<Component>()
        val handler = object : DefaultHandler2() {
            override fun resolveEntity(publicId: String?, systemId: String?): InputSource = throw SAXException("external entity")
            override fun resolveEntity(name: String?, publicId: String?, baseURI: String?, systemId: String?): InputSource = throw SAXException("external entity")
            override fun startDTD(name: String?, publicId: String?, systemId: String?) { throw SAXException("DTD forbidden") }
            override fun startElement(uri: String?, local: String, qualified: String, attrs: Attributes) {
                if (cancelled() || tags.size >= 48 || ++elements > 10000) throw SAXException("manifest limit")
                if (tags.isEmpty() && (local != "manifest" || !uri.isNullOrEmpty())) throw SAXException("manifest root")
                fun android(name: String) = attrs.getValue(ANDROID, name)
                if (uri.isNullOrEmpty()) when {
                    tags.size == 1 && local == "uses-sdk" -> {
                        if (++sdkCount > 1) throw SAXException("multiple uses-sdk")
                        minSdk = android("minSdkVersion")
                        targetSdk = android("targetSdkVersion")
                    }
                    tags.size == 1 && local in setOf("uses-permission", "uses-permission-sdk-23", "uses-permission-sdk-m") ->
                        android("name")?.takeIf(ANDROID_NAME::matches)?.let(permissions::add)
                    tags.size == 2 && tags[1] == "application" && local in COMPONENTS ->
                        components.add(Component(local, android("name")?.takeIf(ANDROID_NAME::matches), android("exported")))
                    tags.size == 3 && tags[1] == "application" && tags[2] in COMPONENTS && local == "intent-filter" ->
                        components.lastOrNull()?.filter = true
                }
                tags.add(if (uri.isNullOrEmpty()) local else "<namespace>")
            }
            override fun endElement(uri: String?, local: String, qualified: String) { tags.removeAt(tags.lastIndex) }
        }
        try {
            DevelopmentReports.readXml(text, namespaceAware = true, handler)
        } catch (_: SAXException) {
            if (cancelled()) return interrupted()
            return invalid("AndroidManifest повреждён, неоднозначен или превышает предел")
        } catch (_: javax.xml.parsers.ParserConfigurationException) {
            return Outcome.failure(DiagCode.UNSUPPORTED, "XML-парсер не поддерживает безопасный разбор манифеста")
        } catch (_: java.io.IOException) {
            return invalid("не удалось прочитать манифест")
        }
        val min = minSdk?.toIntOrNull()?.takeIf { it > 0 }
        val target = targetSdk?.toIntOrNull()?.takeIf { it > 0 }
        val missing = components.filter { it.filter && it.exported == null && it.type != "provider" }
        val issues = buildList {
            if (min != null && target != null && min > target) add("MIN_SDK_ABOVE_TARGET")
            if (target != null && target >= 31 && missing.isNotEmpty()) add("MISSING_EXPORTED")
        }
        return Outcome.success(JsonObject.of(
            "basis" to json("MANIFEST_XML"), "sha256" to json(Hashing.sha256(text).hex),
            "minSdk" to (min?.let { json(it) } ?: JsonNull), "targetSdk" to (target?.let { json(it) } ?: JsonNull),
            "minSdkDeclared" to json(minSdk != null), "targetSdkDeclared" to json(targetSdk != null),
            "permissions" to ProjectSurvey.strings(permissions.take(100)), "components" to json(components.size),
            "issues" to ProjectSurvey.strings(issues), "intentFilterWithoutExported" to JsonArray(missing.take(40).map {
                JsonObject.of("type" to json(it.type), "name" to (it.name?.let { name -> json(name) } ?: JsonNull))
            }),
            "truncated" to json(permissions.size > 100 || missing.size > 40),
            "note" to json("Сведения относятся к прочитанному XML. Итоговый манифест, значения Gradle и разрешения установки проверяются на артефакте."),
        ))
    }

    private fun invalid(message: String): Outcome<Nothing> = Outcome.failure(DiagCode.VALUE_INVALID, message)
    private fun interrupted(): Outcome<Nothing> = Outcome.failure(DiagCode.CANCELLED_BY_USER, "анализ конфигурации отменён")
}
