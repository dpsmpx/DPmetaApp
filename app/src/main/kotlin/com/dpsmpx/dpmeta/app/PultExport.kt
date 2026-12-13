package com.dpsmpx.dpmeta.app

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.MutableState
import androidx.core.content.FileProvider
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpmeta.app.data.PultRepository
import com.dpsmpx.dpmeta.app.screens.Export
import com.dpsmpx.dpmeta.app.screens.Stats
import com.dpsmpx.dpmeta.app.ui.PultView
import java.io.File
import java.util.concurrent.ExecutorService

/** Регистрируется вместе с Activity, до onCreate. Пул и репозиторий доступны после её инициализации. */
internal class PultExport(
    private val activity: PultActivity,
    private val view: MutableState<PultView>,
    private val pool: () -> ExecutorService,
    private val repo: () -> PultRepository,
) {
    /**
     * Что экспортируется (F-36), пока системный выбор ищет место: формат и срок
     * переживают пересоздание окна (поворот), текст собирается заново из истории.
     */
    private var pending: Pending? = null

    /** Экспорт в ожидании места: формат, срок и срез (время), по которому названо имя файла. */
    private data class Pending(val json: Boolean, val period: Stats.Period, val asOf: Long)

    private val saveCsv = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { writeExport(it) }
    private val saveJson = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { writeExport(it) }

    fun restore(savedInstanceState: Bundle?) {
        savedInstanceState?.getString(PENDING_PERIOD)?.let { p ->
            Stats.Period.entries.firstOrNull { it.name == p }?.let {
                pending = Pending(savedInstanceState.getBoolean(PENDING_JSON), it, savedInstanceState.getLong(PENDING_AS_OF))
            }
        }
    }

    fun save(outState: Bundle) {
        pending?.let { p ->
            outState.putBoolean(PENDING_JSON, p.json)
            outState.putString(PENDING_PERIOD, p.period.name)
            outState.putLong(PENDING_AS_OF, p.asOf)
        }
    }

    fun export(json: Boolean, period: Stats.Period, share: Boolean) {
        val s = view.value.state ?: return
        val name = Export.fileName(period, s.asOf, if (json) "json" else "csv")
        val what = Pending(json, period, s.asOf.epochMillis)
        if (share) {
            if (pool().isShutdown) return
            pool().execute {
                val text = exportText(what)
                activity.runOnUiThread { if (text == null) noExport() else shareExport(name, text, if (json) "application/json" else "text/csv") }
            }
            return
        }
        pending = what
        if (json) saveJson.launch(name) else saveCsv.launch(name)
    }

    /**
     * Текст экспорта — из истории на диске за срок до среза, по которому
     * названо имя файла: после пересоздания окна и после синхронизации,
     * прошедшей во время выбора места, он тот же. Не в главном потоке.
     */
    private fun exportText(what: Pending): String? {
        val history = (repo().history() as? Outcome.Success)?.value ?: return null
        val asOf = com.dpsmpx.dpai.core.clock.Timestamp(what.asOf)
        val points = Export.points(history, what.period, asOf).filter { it.asOf.epochMillis <= what.asOf }
        return if (what.json) Export.json(points, what.period, asOf) else Export.csv(points)
    }

    private fun noExport() {
        view.value = view.value.copy(statusDetails = "", status = "Экспорт не собран: нет среза или истории.")
    }

    /**
     * «Поделиться» (D-67): у каждой отправки — свой каталог в кэше экспорта
     * (повторное нажатие не стирает файл, который ещё читает прошлый
     * получатель); получателю — право чтения только этого файла через
     * [ExportProvider]. Каталог чистится при следующем входе в пульт.
     */
    private fun shareExport(name: String, text: String, mime: String) {
        val ok = runCatching {
            val dir = File(File(activity.cacheDir, PultActivity.EXPORT_DIR), System.nanoTime().toString()).apply { mkdirs() }
            val file = File(dir, name).apply { writeText(text, Charsets.UTF_8) }
            val uri = FileProvider.getUriForFile(activity, ExportProvider.authority(activity), file)
            val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newRawUri(name, uri)
            activity.startActivity(Intent.createChooser(send, "Поделиться: $name"))
        }.isSuccess
        if (!ok) view.value = view.value.copy(statusDetails = "", status = "Не поделиться: файл экспорта не создан.")
    }

    private fun writeExport(uri: Uri?) {
        val what = pending
        pending = null
        if (uri == null || pool().isShutdown) return
        pool().execute {
            val text = what?.let(::exportText)
            val ok = text != null && runCatching { activity.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) } ?: error("нет потока") }.isSuccess
            // Выбор места уже создал файл: не записан — убрать пустой, а не оставить его в «Загрузках».
            if (!ok) runCatching { DocumentsContract.deleteDocument(activity.contentResolver, uri) }
            activity.runOnUiThread { view.value = view.value.copy(statusDetails = "", status = if (ok) "Экспорт сохранён." else "Экспорт не сохранён: файл не записан.") }
        }
    }

    private companion object {
        private const val PENDING_JSON = "export.json"
        private const val PENDING_PERIOD = "export.period"
        private const val PENDING_AS_OF = "export.asOf"
    }
}
