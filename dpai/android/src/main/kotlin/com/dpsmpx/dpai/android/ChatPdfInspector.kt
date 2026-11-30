package com.dpsmpx.dpai.android

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.dpsmpx.dpai.chatui.ChatDocument
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.providers.ChatPdf
import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Изолированный процесс получает только дескриптор выбранных байтов. */
class ChatPdfInspectorService : Service() {
    private val worker = HandlerThread("Chat PDF")
    private lateinit var messenger: Messenger

    override fun onCreate() {
        super.onCreate()
        worker.start()
        messenger = Messenger(Handler(worker.looper) { message ->
            @Suppress("DEPRECATION")
            val fd = message.data.getParcelable<ParcelFileDescriptor>(PDF_DESCRIPTOR)
            val pages = try {
                fd?.use { PdfRenderer(it).use { renderer -> renderer.pageCount } } ?: 0
            } catch (_: SecurityException) {
                PDF_PROTECTED
            } catch (_: IOException) {
                0
            } catch (_: IllegalArgumentException) {
                0
            }
            try {
                message.replyTo?.send(Message.obtain(null, 0, pages, 0))
            } catch (_: RemoteException) {
                // Окно уже закрылось.
            }
            true
        })
    }

    override fun onBind(intent: Intent): IBinder = messenger.binder

    override fun onDestroy() {
        worker.quitSafely()
        super.onDestroy()
    }
}

private const val PDF_DESCRIPTOR = "pdf"
private const val PDF_PROTECTED = -1

internal suspend fun inspectChatPdf(context: Context, file: ChatDocument): Outcome<ChatPdf> {
    if (!ChatPdf.hasHeader(file.bytes)) return Outcome.failure(DiagCode.VALUE_INVALID, "выберите читаемый PDF")
    val copy = try {
        val fd = Os.memfd_create("chat-pdf", OsConstants.MFD_CLOEXEC)
        try {
            ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(fd)).use { it.write(file.bytes) }
            Os.lseek(fd, 0, OsConstants.SEEK_SET)
            ParcelFileDescriptor.dup(fd)
        } finally {
            Os.close(fd)
        }
    } catch (_: IOException) {
        return Outcome.failure(DiagCode.STORAGE_IO_FAILED, "не удалось подготовить PDF к проверке")
    } catch (_: ErrnoException) {
        return Outcome.failure(DiagCode.STORAGE_IO_FAILED, "не удалось подготовить PDF к проверке")
    }
    return copy.use { readPageCount(context, it).then { pages -> ChatPdf.fromBytes(file.name, pages, file.bytes) } }
}

private suspend fun readPageCount(context: Context, copy: ParcelFileDescriptor): Outcome<Int> = withContext(Dispatchers.Main) {
    var binding: ServiceConnection? = null
    try {
        withTimeoutOrNull<Outcome<Int>>(10_000L) {
            suspendCancellableCoroutine { continuation ->
                fun finish(result: Outcome<Int>) {
                    if (continuation.isActive) continuation.resume(result)
                }
                fun unavailable() = finish(Outcome.failure(DiagCode.STORAGE_IO_FAILED, "проверка PDF недоступна"))
                val reply = Messenger(Handler(Looper.getMainLooper()) { message ->
                    finish(when {
                        message.arg1 > 0 -> Outcome.success(message.arg1)
                        message.arg1 == PDF_PROTECTED -> Outcome.failure(DiagCode.VALUE_INVALID, "PDF защищён. Выберите копию без пароля")
                        else -> Outcome.failure(DiagCode.VALUE_INVALID, "не удалось прочитать страницы PDF")
                    })
                    true
                })
                val connection = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName, service: IBinder) {
                        if (!continuation.isActive) return
                        try {
                            Messenger(service).send(Message.obtain(null, 0).apply {
                                replyTo = reply
                                data = Bundle().apply { putParcelable(PDF_DESCRIPTOR, copy) }
                            })
                        } catch (_: RemoteException) {
                            unavailable()
                        }
                    }

                    override fun onServiceDisconnected(name: ComponentName) = unavailable()
                    override fun onNullBinding(name: ComponentName) = unavailable()
                    override fun onBindingDied(name: ComponentName) = unavailable()
                }
                try {
                    val bound = context.bindService(Intent(context, ChatPdfInspectorService::class.java), connection, Context.BIND_AUTO_CREATE)
                    binding = connection
                    if (!bound) unavailable()
                } catch (_: SecurityException) {
                    unavailable()
                }
            }
        } ?: Outcome.failure(DiagCode.STORAGE_IO_FAILED, "истекло время проверки PDF")
    } finally {
        binding?.let(context::unbindService)
    }
}
