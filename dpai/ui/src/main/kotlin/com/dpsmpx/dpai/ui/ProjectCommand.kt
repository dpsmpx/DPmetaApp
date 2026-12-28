package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.serialization.json

/** Типизированный вход в environment.command. Одобрение и исполнение остаются у каталога. */
object ProjectCommand {
    const val TOOL = "run_command"
    const val ID = "environment.command"

    fun tool() = Triple(TOOL,
        "Команда Linux в корне выбранного проекта. Передай argv, например [\"git\",\"status\",\"-sb\"] или [\"/bin/sh\",\"-c\",\"pwd && git log -5 --oneline\"]. Требует разрешения. Проверь status, exitCode и output.",
        JsonObject.of("type" to json("object"), "additionalProperties" to json(false),
            "properties" to JsonObject.of(
                "argv" to JsonObject.of("type" to json("array"), "minItems" to json(1), "maxItems" to json(64),
                    "items" to JsonObject.of("type" to json("string"), "maxLength" to json(4096))),
                "timeoutSeconds" to JsonObject.of("type" to json("integer"), "minimum" to json(1), "maximum" to json(3600))),
            "required" to JsonArray(listOf(json("argv")))))

    fun parameters(input: JsonObject): Outcome<JsonObject> {
        val argv = input["argv"] as? JsonArray
        if (input.fields.keys.any { it != "argv" && it != "timeoutSeconds" } || argv == null ||
            argv.items.size !in 1..64 || argv.items.any { it !is JsonString })
            return Outcome.failure(DiagCode.VALUE_INVALID, "нужен argv из 1…64 строк и необязательный timeoutSeconds")
        val encoded = CanonicalJson.write(argv)
        if (encoded.length > 4096) return Outcome.failure(DiagCode.VALUE_INVALID, "сократите JSON argv до 4096 символов")
        val params = mutableMapOf("argv" to JsonString(encoded))
        if ("timeoutSeconds" in input.fields) {
            val seconds = (input["timeoutSeconds"] as? JsonNumber)?.toLongExact()
            if (seconds == null || seconds !in 1L..3600L)
                return Outcome.failure(DiagCode.VALUE_INVALID, "timeoutSeconds — целое число от 1 до 3600")
            params["timeoutSeconds"] = JsonString(seconds.toString())
        }
        return Outcome.success(JsonObject(params))
    }
}
