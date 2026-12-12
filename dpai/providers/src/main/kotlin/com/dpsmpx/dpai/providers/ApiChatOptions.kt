package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.accounts.ApiProfiles
import com.dpsmpx.dpai.accounts.ApiPresets
import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome

/** Параметры запроса API-чата. Изменение модели здесь не меняет профиль. */
class ApiChatOptions private constructor(val model: String, val effort: String?) {
    companion object {
        private val lowToHigh = listOf("low", "medium", "high")
        private val throughXHigh = lowToHigh + "xhigh"
        private val throughMax = throughXHigh + "max"
        private val fromNone = listOf("none") + throughXHigh
        private val fromMinimal = listOf("minimal") + lowToHigh
        private val gemini25FlashLiteBudgets = mapOf("none" to 0, "low" to 1024, "medium" to 4096, "high" to 16_384)
        private val datedSnapshot = Regex("-20[0-9]{2}-[0-9]{2}-[0-9]{2}$")
        // Claude API IDs из https://platform.claude.com/docs/en/about-claude/models/overview
        private val anthropicMultimodalModels = setOf("claude-fable-5-2", "claude-opus-5-5", "claude-sonnet-5-5", "claude-haiku-5-5")
        // Image and PDF input, text output: https://ai.google.dev/gemini-api/docs/models
        private const val geminiTiledImageModel = "gemini-2.5-flash-lite"
        private val geminiMultimodalModels = setOf(
            "gemini-4-carbon", "gemini-4-neon", "gemini-4-hydrogen", "gemini-4-argon",
            "gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite", "gemini-3.1-flash-lite",
            "gemini-3.1-pro-preview", "gemini-3-flash-preview", geminiTiledImageModel,
        )
        // Бюджеты detail=high для OpenAI: https://developers.openai.com/api/docs/guides/images-vision#model-sizing-behavior
        private val openAiImagePatchLimits = mapOf(
            "gpt-6-astra" to 2500,
            "gpt-5.6-sol" to 2500, "gpt-5.6-terra" to 2500, "gpt-5.6-luna" to 2500,
            "gpt-5.5" to 2500,
            "gpt-5.4" to 2500, "gpt-5.4-mini" to 2500, "gpt-5.4-nano" to 2500,
            "gpt-5.2" to 6144,
        )
        // Модели с входом text, image и их алиасы: https://docs.x.ai/developers/models
        private val grokImageModels = setOf(
            "grok-4.7", "grok-4.7-latest", "grok-4.6", "grok-4.6-latest",
            "grok-4.5", "grok-4.5-latest", "grok-build-latest", "grok-4.3", "grok-4.3-latest",
        )

        fun supportsImage(profile: ApiProfile, model: String): Boolean = when (profile.kind) {
            ProviderKind.ANTHROPIC -> anthropicSupportsAttachments(profile, model)
            ProviderKind.GEMINI -> geminiSupportsAttachments(profile, model)
            ProviderKind.OPENAI_COMPATIBLE -> if (profile.baseUrl == ApiPresets.XAI_BASE_URL) model in grokImageModels
                else openAiImagePatchLimit(profile, model) != null || customAttachments(profile, model)?.imageTokens != null
        }

        /** Дополнительные форматы по контракту API или явному выбору для конкретного стороннего профиля. */
        fun imageTypes(profile: ApiProfile, model: String): Set<String> = when {
            !supportsImage(profile, model) -> emptySet()
            profile.baseUrl == ApiPresets.XAI_BASE_URL -> ChatImage.basicTypes
            customAttachments(profile, model) != null -> buildSet {
                addAll(ChatImage.basicTypes)
                val formats = requireNotNull(profile.customAttachments)
                if (formats.webp) add(ChatImage.WEBP)
                if (formats.gif) add(ChatImage.GIF)
            }
            profile.kind == ProviderKind.GEMINI -> ChatImage.heifTypes
            else -> ChatImage.gifTypes
        }

        fun supportsPdf(profile: ApiProfile, model: String): Boolean =
            estimatedPdfPageTokens(profile, model) != null

        private fun anthropicSupportsAttachments(profile: ApiProfile, model: String): Boolean =
            profile.baseUrl == ProviderKind.ANTHROPIC.fixedBaseUrl && model in anthropicMultimodalModels

        private fun geminiSupportsAttachments(profile: ApiProfile, model: String): Boolean =
            profile.baseUrl == ProviderKind.GEMINI.fixedBaseUrl && model.removePrefix("models/") in geminiMultimodalModels

        private fun customAttachments(profile: ApiProfile, model: String) =
            profile.customAttachments?.takeIf { model == profile.model && it.matches(profile) }

        private fun estimatedPdfPageTokens(profile: ApiProfile, model: String): Long? = when (profile.kind) {
            // Верх типичного диапазона текста + максимум изображения страницы:
            // https://platform.claude.com/docs/en/build-with-claude/pdf-support#estimate-your-costs
            ProviderKind.ANTHROPIC -> (3000L + 1568L).takeIf { anthropicSupportsAttachments(profile, model) }
            // PDF по умолчанию: https://ai.google.dev/gemini-api/docs/document-processing#tokens-and-billing
            ProviderKind.GEMINI -> if (geminiSupportsAttachments(profile, model)) {
                if (model.removePrefix("models/") == geminiTiledImageModel) 258L else 560L
            } else null
            // Локальный резерв на извлечённый текст и изображение страницы с detail=high.
            // https://developers.openai.com/api/docs/guides/file-inputs#pdf-detail-levels
            ProviderKind.OPENAI_COMPATIBLE -> openAiImagePatchLimit(profile, model)?.let { 3000L + openAiPatchTokens(it) }
                ?: customAttachments(profile, model)?.pdfPageTokens?.toLong()
        }

        /** Бюджет всех двоичных вложений до получения фактического расхода. */
        fun estimatedAttachmentTokens(profile: ApiProfile, model: String, image: ChatImage?, pdf: ChatPdf?): Long {
            val pdfTokens = pdf?.let { it.pages * (estimatedPdfPageTokens(profile, model) ?: 0L) } ?: 0L
            return estimatedImageTokens(profile, model, image) + pdfTokens
        }

        /** Суммарный резерв всех снимков запроса, без Base64 в текстовом контексте. */
        fun estimatedAttachmentTokens(profile: ApiProfile, request: ChatRequest): Long =
            request.images.sumOf { estimatedImageTokens(profile, request.model, it) } + estimatedPdfTokens(profile, request)

        internal fun estimatedPdfTokens(profile: ApiProfile, request: ChatRequest): Long =
            request.pdfs.sumOf { it.pages * (estimatedPdfPageTokens(profile, request.model) ?: 0L) }

        const val MAX_BINARY_ATTACHMENTS = 4
        const val MAX_BINARY_BYTES = 4L * 1024 * 1024

        private fun decodedSize(base64: String): Long =
            base64.length.toLong() / 4 * 3 - if (base64.endsWith("==")) 2 else if (base64.endsWith("=")) 1 else 0

        /** Резерв для контекста хода. Фактический расход сообщает API. */
        fun estimatedImageTokens(profile: ApiProfile, model: String, image: ChatImage?): Long {
            if (image == null || !supportsImage(profile, model)) return 0
            return when (profile.kind) {
                ProviderKind.ANTHROPIC -> image.anthropicTokens
                ProviderKind.GEMINI -> if (model.removePrefix("models/") == geminiTiledImageModel) geminiTiledTokens(image) else 1120
                // Резерв приложения до первого ответа xAI. Реальный расход есть в image_tokens.
                ProviderKind.OPENAI_COMPATIBLE -> if (profile.baseUrl == ApiPresets.XAI_BASE_URL) {
                    ((image.width + 15) / 16L) * ((image.height + 15) / 16L)
                } else customAttachments(profile, model)?.imageTokens?.toLong() ?: openAiImageTokens(model, image)
            }
        }

        private fun openAiImageTokens(model: String, image: ChatImage): Long {
            val limit = openAiImagePatchLimits.getValue(model.replace(datedSnapshot, ""))
            val patches = ((image.width + 31) / 32) * ((image.height + 31) / 32)
            // Размеры после уменьшения могут дать меньше.
            return openAiPatchTokens(minOf(patches, limit))
        }

        private fun openAiImagePatchLimit(profile: ApiProfile, model: String): Int? =
            openAiImagePatchLimits[model.replace(datedSnapshot, "")].takeIf { profile.baseUrl == ApiPresets.OPENAI_BASE_URL }

        /** Множитель визуальных блоков у этих моделей — 1.2. */
        private fun openAiPatchTokens(patches: Int): Long = (patches * 6L + 4) / 5

        private fun geminiTiledTokens(image: ChatImage): Long {
            // https://ai.google.dev/gemini-api/docs/image-understanding#token-calculation
            if (maxOf(image.width, image.height) <= 384) return 258
            val crop = (minOf(image.width, image.height) * 2 / 3).coerceIn(1, 768)
            val columns = (image.width + crop - 1) / crop
            val rows = (image.height + crop - 1) / crop
            return 258L * columns * rows
        }

        fun imageFailure(profile: ApiProfile, model: String, image: ChatImage?): Outcome.Failure? = when {
            image == null -> null
            !supportsImage(profile, model) ->
                Outcome.failure(DiagCode.UNSUPPORTED, "выбранная модель не поддерживает отправку изображений")
            image.mediaType !in imageTypes(profile, model) ->
                Outcome.failure(DiagCode.UNSUPPORTED, "выбранная модель не поддерживает формат изображения")
            profile.baseUrl == ApiPresets.XAI_BASE_URL && (minOf(image.width, image.height) < 8 || image.width * image.height < 512) ->
                Outcome.failure(DiagCode.VALUE_INVALID, "для Grok изображение должно иметь не менее 8 пикселей по каждой стороне и не менее 512 пикселей всего")
            else -> null
        }

        fun attachmentFailure(profile: ApiProfile, model: String, image: ChatImage?, pdf: ChatPdf?): Outcome.Failure? =
            imageFailure(profile, model, image) ?: if (pdf != null && !supportsPdf(profile, model)) {
                Outcome.failure(DiagCode.UNSUPPORTED, "выбранная модель не поддерживает отправку PDF")
            } else null

        /** Общие ограничения применяются и в черновике, и при восстановлении очереди. */
        fun binaryAttachmentFailure(images: List<ChatImage>, pdfs: List<ChatPdf>): Outcome.Failure? {
            if (images.size.toLong() + pdfs.size > MAX_BINARY_ATTACHMENTS)
                return Outcome.failure(DiagCode.VALUE_INVALID, "до $MAX_BINARY_ATTACHMENTS двоичных вложений за ход")
            if (images.sumOf { decodedSize(it.base64) } + pdfs.sumOf { decodedSize(it.base64) } > MAX_BINARY_BYTES)
                return Outcome.failure(DiagCode.VALUE_INVALID, "суммарный размер вложений — до ${MAX_BINARY_BYTES / (1024 * 1024)} МиБ")
            if (pdfs.sumOf { it.pages } > ChatPdf.MAX_PAGES)
                return Outcome.failure(DiagCode.VALUE_INVALID, "суммарно до ${ChatPdf.MAX_PAGES} страниц PDF")
            return null
        }

        fun attachmentFailure(profile: ApiProfile, model: String, images: List<ChatImage>, pdfs: List<ChatPdf>): Outcome.Failure? {
            binaryAttachmentFailure(images, pdfs)?.let { return it }
            for (image in images) imageFailure(profile, model, image)?.let { return it }
            if (pdfs.isNotEmpty() && !supportsPdf(profile, model))
                return Outcome.failure(DiagCode.UNSUPPORTED, "выбранная модель не поддерживает отправку PDF")
            return null
        }

        internal fun attachmentFailure(profile: ApiProfile, request: ChatRequest): Outcome.Failure? {
            if (!request.hasAttachments) return null
            val count = request.additionalImages.size.toLong() + request.additionalPdfs.size +
                (if (request.image != null) 1 else 0) + (if (request.pdf != null) 1 else 0)
            if (count > MAX_BINARY_ATTACHMENTS) return Outcome.failure(DiagCode.VALUE_INVALID, "до $MAX_BINARY_ATTACHMENTS двоичных вложений за ход")
            if (request.messages.lastOrNull()?.role != ChatRole.USER)
                return Outcome.failure(DiagCode.VALUE_INVALID, "вложение должно относиться к последнему сообщению человека")
            return attachmentFailure(profile, request.model, request.images, request.pdfs)
        }

        /** Google перенаправляет эти API-идентификаторы с 1 декабря 2026 и меняет тариф. */
        fun replacementModel(profile: ApiProfile, model: String): String? {
            if (profile.kind != ProviderKind.GEMINI || profile.baseUrl != ProviderKind.GEMINI.fixedBaseUrl) return null
            return when (model.removePrefix("models/")) {
                "gemini-2.5-pro" -> "gemini-3.8-flash"
                "gemini-2.5-flash" -> "gemini-3.5-flash-lite"
                else -> null
            }
        }

        internal fun replacementFailure(profile: ApiProfile, model: String): Outcome.Failure? =
            replacementModel(profile, model)?.let {
                Outcome.failure(DiagCode.PROVIDER_REQUEST_REJECTED,
                    "Google изменил модель и тариф для $model. Выберите $it или другую разрешённую модель для нового хода.")
            }

        fun efforts(profile: ApiProfile, model: String, outputLimit: Int? = profile.maxOutputTokens): List<String> = when (profile.kind) {
            ProviderKind.ANTHROPIC -> EFFORT_LEVELS
            ProviderKind.GEMINI -> geminiEfforts(model.removePrefix("models/"), outputLimit)
            ProviderKind.OPENAI_COMPATIBLE -> when (profile.host) {
                OpenAiCompatibleProvider.OPENAI_HOST -> openAiEfforts(model.replace(datedSnapshot, ""))
                ApiPresets.XAI_HOST -> grokEfforts(model)
                ApiPresets.DEEPSEEK_HOST -> DeepSeekChat.efforts.takeIf { DeepSeekChat.supports(profile, model) }.orEmpty()
                else -> profile.customEfforts?.takeIf { model == profile.model && it.matches(profile) }?.levels.orEmpty()
            }
        }

        // Идентификаторы из таблиц провайдеров. Суффиксы preview, pro, chat и image
        // могут означать отдельный контракт, поэтому наследования по префиксу нет.
        private fun openAiEfforts(model: String): List<String> = when (model) {
            "gpt-5" -> fromMinimal
            "gpt-5.2", "gpt-5.4", "gpt-5.4-mini", "gpt-5.4-nano", "gpt-5.5" -> fromNone
            "gpt-5.6", "gpt-6-sol", "gpt-6-luna" -> listOf("none") + throughMax
            "gpt-6-astra", "gpt-6.1-sol" -> throughMax
            "gpt-6.2-astra", "gpt-6.2-sol" -> lowToHigh
            else -> emptyList()
        }

        private fun grokEfforts(model: String): List<String> = when (model) {
            "grok-4.7", "grok-4.7-latest", "grok-4.6", "grok-4.6-latest" -> throughXHigh
            "grok-4.5", "grok-4.5-latest", "grok-build-latest" -> lowToHigh
            "grok-4.3", "grok-4.3-latest" -> listOf("none", "low", "medium")
            else -> emptyList()
        }

        private fun geminiEfforts(model: String, outputLimit: Int?): List<String> = when (model) {
            "gemini-3-pro-preview" -> listOf("low", "high")
            "gemini-3.1-pro-preview", "gemini-3.8-flash", "gemini-4-carbon", "gemini-4-argon" -> lowToHigh
            "gemini-3-flash-preview", "gemini-3.1-flash-lite", "gemini-3.5-flash-lite", "gemini-3.6-flash" -> fromMinimal
            "gemini-4-neon", "gemini-4-hydrogen" -> throughXHigh
            // Ограничение ответа Gemini 2.5 включает токены рассуждения.
            else -> geminiThinkingBudgets(model).filterValues { outputLimit == null || it < outputLimit }.keys.toList()
        }

        private fun geminiThinkingBudgets(model: String): Map<String, Int> = when (model) {
            "gemini-2.5-flash-lite" -> gemini25FlashLiteBudgets
            else -> emptyMap()
        }

        internal fun geminiThinkingBudget(model: String, effort: String): Int? =
            geminiThinkingBudgets(model)[effort]

        internal fun effortFailure(profile: ApiProfile, model: String, effort: String?, outputLimit: Int? = profile.maxOutputTokens): Outcome.Failure? =
            if (effort != null && effort !in efforts(profile, model, outputLimit)) {
                Outcome.failure(DiagCode.PROVIDER_REQUEST_REJECTED, "модель не поддерживает выбранное усилие")
            } else {
                null
            }

        fun select(profile: ApiProfile, model: String?, effort: String?): Outcome<ApiChatOptions> {
            val selected = model ?: profile.model
            if (selected.isBlank() || !ApiProfiles.validModel(selected)) {
                return Outcome.failure(DiagCode.PROVIDER_REQUEST_REJECTED, "выберите допустимую модель ответа")
            }
            replacementFailure(profile, selected)?.let { return it }
            effortFailure(profile, selected, effort)?.let { return it }
            return Outcome.success(ApiChatOptions(selected, effort))
        }
    }
}
