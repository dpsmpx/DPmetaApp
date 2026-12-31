package com.dpsmpx.dpai.android

import android.content.Context
import com.dpsmpx.dpai.core.clock.Clock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Diagnostic
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.execution.process.Completed
import com.dpsmpx.dpai.execution.process.ProcessSpec
import com.dpsmpx.dpai.execution.process.run
import com.dpsmpx.dpai.execution.target.DoctorResult
import com.dpsmpx.dpai.execution.target.ExecutionTargetManager
import com.dpsmpx.dpai.jsch.EcdsaSignerIdentity
import com.dpsmpx.dpai.jsch.HostKeyProbe
import com.dpsmpx.dpai.jsch.JschProcessHost
import com.dpsmpx.dpai.jsch.ProbedHostKey
import com.dpsmpx.dpai.jsch.SshKeys
import com.dpsmpx.dpai.storage.document.DocumentStore
import com.dpsmpx.dpai.storage.vfs.NioVfs
import com.dpsmpx.dpai.ui.KnownHosts
import com.dpsmpx.dpai.ui.LiveSystem
import com.dpsmpx.dpai.ui.ProjectBook
import com.dpsmpx.dpai.ui.ProjectEntry
import com.dpsmpx.dpai.ui.ProjectForm
import com.dpsmpx.dpai.ui.SettingsSnapshot
import com.dpsmpx.dpai.ui.SetupGuide
import com.dpsmpx.dpai.ui.TargetBook
import com.dpsmpx.dpai.ui.TargetEntry
import com.dpsmpx.dpai.ui.TargetForm
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Ключ входа приложения (D-35): ECDSA P-256. С D-184 (`DPmetaApp:D-157`) — переносимый:
 * закрытый ключ файлом в `noBackupFilesDir`, зашифрованный ключом Keystore без входа
 * (фоновые подключения к target идут и при запертом телефоне), и попадает в копию под
 * паролем (`AppSecrets`). Прежний ключ внутри Keystore не извлекается: он работает, пока
 * его не сменят на переносимый ([renew]). В журнал и на target — только открытая строка.
 */
object KeystoreKey {
    private const val ALIAS = "dpai-ssh"
    private const val WRAP = "dpai-ssh-wrap"
    private const val FILE = "ssh.key"
    private const val FORMAT = "dpai.ssh-key"
    const val COMMENT = "dpai-android"

    /** Каталог `noBackupFilesDir` приложения — не сам Context (утечка в статическом поле). */
    @Volatile private var app: java.io.File? = null
    @Volatile private var cached: java.security.KeyPair? = null

    /** Оболочка — при запуске процесса: где лежит переносимый ключ. */
    fun install(context: Context) { app = context.applicationContext.noBackupFilesDir }

    private fun store(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun legacy(): Boolean = try { store().containsAlias(ALIAS) } catch (_: Exception) { false }

    /** Переносимый ключ есть (и попадёт в копию под паролем). */
    fun portable(): Boolean = app?.let { KeyWrap.exists(it, FILE) } == true

    @Synchronized
    private fun loadPortable(): java.security.KeyPair? {
        cached?.let { return it }
        val base = app ?: return null
        val plain = (KeyWrap.read(base, WRAP, userAuth = false, FILE) as? Outcome.Success)?.value ?: return null
        return try { decode(String(plain, Charsets.UTF_8)) } finally { plain.fill(0) }?.also { cached = it }
    }

    internal fun decode(text: String): java.security.KeyPair? = runCatching {
        val o = com.dpsmpx.dpai.core.serialization.JsonParser().parse(text).valueOrNull() as com.dpsmpx.dpai.core.serialization.JsonObject
        require((o["format"] as com.dpsmpx.dpai.core.serialization.JsonString).value == FORMAT)
        require((o["version"] as com.dpsmpx.dpai.core.serialization.JsonNumber).toLongExact() == 1L)
        val f = java.security.KeyFactory.getInstance("EC")
        val b64 = java.util.Base64.getDecoder()
        val priv = f.generatePrivate(java.security.spec.PKCS8EncodedKeySpec(b64.decode((o["private"] as com.dpsmpx.dpai.core.serialization.JsonString).value)))
        val pub = f.generatePublic(java.security.spec.X509EncodedKeySpec(b64.decode((o["public"] as com.dpsmpx.dpai.core.serialization.JsonString).value))) as ECPublicKey
        require(pub.params.curve.field.fieldSize == 256)
        // Формально корректные ключи могут принадлежать разным парам: такая
        // копия не должна заменить рабочий ключ и лишить доступа к target.
        val probe = "dpai ssh key pair".toByteArray(Charsets.US_ASCII)
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(priv); update(probe); sign()
        }
        require(Signature.getInstance("SHA256withECDSA").run {
            initVerify(pub); update(probe); verify(signature)
        })
        java.security.KeyPair(pub, priv)
    }.getOrNull()

    internal fun encode(pair: java.security.KeyPair): String {
        val b64 = java.util.Base64.getEncoder()
        return com.dpsmpx.dpai.core.serialization.CanonicalJson.write(com.dpsmpx.dpai.core.serialization.JsonObject.of(
            "format" to com.dpsmpx.dpai.core.serialization.JsonString(FORMAT),
            "version" to com.dpsmpx.dpai.core.serialization.JsonNumber.of(1),
            "private" to com.dpsmpx.dpai.core.serialization.JsonString(b64.encodeToString(pair.private.encoded)),
            "public" to com.dpsmpx.dpai.core.serialization.JsonString(b64.encodeToString(pair.public.encoded)),
        ))
    }

    @Synchronized
    private fun createPortable(): java.security.KeyPair {
        val base = checkNotNull(app) { "KeystoreKey.install не вызван" }
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val w = KeyWrap.write(base, WRAP, userAuth = false, FILE, encode(pair).toByteArray(Charsets.UTF_8))
        check(w is Outcome.Success) { "ключ SSH не записан" }
        cached = pair
        return pair
    }

    @Synchronized
    fun publicKey(): ECPublicKey {
        loadPortable()?.let { return it.public as ECPublicKey }
        // Файл есть, но не читается — не подменять ключ молча: строка на target перестала бы подходить
        // (проверка PR #190). Новый — только явно, «Новый переносимый ключ SSH…».
        check(!portable()) { "ключ SSH не читается — восстановите копию или создайте новый ключ явно" }
        if (legacy()) return store().getCertificate(ALIAS).publicKey as ECPublicKey
        return createPortable().public as ECPublicKey
    }

    /** Есть ли ключ — для аварийного отзыва; проверка не создаёт новый. */
    fun exists(): Boolean = portable() || legacy()

    /**
     * Стереть ключ (аварийный отзыв, `DPmetaApp:D-151`): следующее подключение создаст
     * новый — его открытую строку надо снова добавить на target.
     */
    @Synchronized
    fun erase(): Outcome<Unit> = try {
        cached = null
        app?.let { KeyWrap.delete(it, FILE) }
        if (legacy()) store().deleteEntry(ALIAS)
        Outcome.success(Unit)
    } catch (e: Exception) {
        Outcome.failure(Diagnostic.fromThrowable(DiagCode.STORAGE_IO_FAILED, "ключ SSH не стёрт", e))
    }

    /** Сменить ключ на новый переносимый (D-184): прежняя строка на target перестаёт подходить. */
    @Synchronized
    fun renew(): Outcome<String> = when (val e = erase()) {
        is Outcome.Failure -> e
        is Outcome.Success -> runCatching { createPortable() }.fold({ Outcome.success(authorizedKey()) },
            { Outcome.failure(Diagnostic.fromThrowable(DiagCode.STORAGE_IO_FAILED, "новый ключ SSH не создан", it)) })
    }

    /** Значение для копии под паролем: переносимый ключ; прежний неизвлекаемый — `null`. */
    fun exportValue(): com.dpsmpx.dpai.core.diagnostics.Secret? = loadPortable()?.let { com.dpsmpx.dpai.core.diagnostics.Secret(encode(it)) }

    /** Ключ из копии (D-184): заменяет и прежний неизвлекаемый, и переносимый. */
    @Synchronized
    fun importValue(text: String): Outcome<Unit> {
        val pair = decode(text) ?: return Outcome.failure(DiagCode.VALUE_INVALID, "ключ SSH в копии не читается")
        val base = app ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "приложение не готово")
        return when (val w = KeyWrap.write(base, WRAP, userAuth = false, FILE, encode(pair).toByteArray(Charsets.UTF_8))) {
            is Outcome.Failure -> w
            is Outcome.Success -> {
                // Новая переносимая копия уже записана: при отказе записи прежний
                // неизвлекаемый ключ остаётся и продолжает открывать target.
                cached = pair
                if (legacy()) runCatching { store().deleteEntry(ALIAS) }
                Outcome.success(Unit)
            }
        }
    }

    fun identity(): EcdsaSignerIdentity = EcdsaSignerIdentity(COMMENT, publicKey()) { data ->
        Signature.getInstance("SHA256withECDSA").run {
            initSign(loadPortable()?.private ?: store().getKey(ALIAS, null) as PrivateKey)
            update(data)
            sign()
        }
    }

    /** Строка для `~/.ssh/authorized_keys` на target. */
    fun authorizedKey(): String = SshKeys.authorizedKey(publicKey(), COMMENT)
}

/**
 * Контроллер приложения (D-35): targets приложения, их known_hosts и
 * проверка агента по SSH через JSch с ключом Keystore. Документ targets —
 * `dpai.app-targets` через `DocumentStore` (атомарная замена, D-24).
 * Вызовы сети — с фонового потока.
 */
class Controller(
    private val root: File,
    val version: String?,
    workspaceCopyRoot: File = File(root, "workspace-changes"),
    noBackupRoot: File? = null,
) {
    private val runnerTrustVault = noBackupRoot?.let { ControllerTrustVault(it.toPath(), KeyWrap::controllerTrustKey) }

    /** Маршрут должен потребовать строгого запуска до обращения к этому хранилищу. */
    internal fun strictRunnerTrust(target: TargetEntry): Outcome<com.dpsmpx.dpai.orchestrator.RunnerControllerTrust> =
        if (target.type != com.dpsmpx.dpai.execution.target.TargetType.LINUX_SSH) isolatedRouteUnsupported()
        else runnerTrustVault?.load(target.id, target.runnerLocation()) ?: runnerTrustUnavailable()

    /** Проверяем актуальный target ещё раз, уже после подтверждения в диалоге. */
    @Synchronized
    internal fun storeReviewedRunnerTrust(
        target: TargetEntry, review: ControllerTrustReview, confirmedDigest: String,
    ): Outcome<Unit> {
        val current = targets().firstOrNull { it.id == target.id }
            ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "цель подключения больше не существует")
        if (current.type != com.dpsmpx.dpai.execution.target.TargetType.LINUX_SSH) return isolatedRouteUnsupported()
        val vault = runnerTrustVault ?: return runnerTrustUnavailable()
        return review.save(vault, current.id, current.runnerLocation(), confirmedDigest)
    }

    @Synchronized
    internal fun runnerTlsSelection(target: TargetEntry): Outcome<ControllerTlsSelection> {
        val current = targets().firstOrNull { it.id == target.id }
            ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "цель подключения больше не существует")
        if (current.type != com.dpsmpx.dpai.execution.target.TargetType.LINUX_SSH) return isolatedRouteUnsupported()
        if (current.runnerLocation() != target.runnerLocation())
            return Outcome.failure(DiagCode.STATE_CONFLICT, "маршрут CLI изменился; откройте настройки заново")
        return runnerTrustVault?.loadTlsSelection(current.id, current.runnerLocation()) ?: runnerTrustUnavailable()
    }

    internal fun saveRunnerTlsSelection(
        context: android.content.Context, target: TargetEntry, expected: ControllerTlsSelection, alias: String?,
    ): Outcome<Unit> {
        if (alias != null) {
            val identity = loadControllerTlsIdentity(context, expected.trust, alias)
            if (identity is Outcome.Failure) return identity
        }
        // KeyChain может ждать другой процесс; не держим блокировку Controller.
        return storeRunnerTlsSelection(target, expected, alias)
    }

    @Synchronized
    private fun storeRunnerTlsSelection(target: TargetEntry, expected: ControllerTlsSelection, alias: String?): Outcome<Unit> {
        val current = targets().firstOrNull { it.id == target.id }
            ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "цель подключения больше не существует")
        if (current.type != com.dpsmpx.dpai.execution.target.TargetType.LINUX_SSH) return isolatedRouteUnsupported()
        if (!expected.trust.matchesRoute(current.id, current.runnerLocation()))
            return Outcome.failure(DiagCode.STATE_CONFLICT, "маршрут CLI изменился; откройте настройки заново")
        val vault = runnerTrustVault ?: return runnerTrustUnavailable()
        return vault.saveTlsSelection(current.id, current.runnerLocation(), expected, alias)
    }

    private fun isolatedRouteUnsupported() =
        Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "для подтверждения контроллера нужен внешний Linux SSH target")

    private fun runnerTrustUnavailable() =
        Outcome.failure(DiagCode.STORAGE_UNAVAILABLE, "нет отдельного Android-хранилища доверия контроллеру CLI")

    private val vfs = NioVfs(root.toPath())
    private val docs = DocumentStore(vfs, "docs")
    val workspaceChanges = com.dpsmpx.dpai.ui.WorkspaceChangeStore(
        NioVfs(workspaceCopyRoot.toPath()), DraftEncryption)

    val manualProfiles = com.dpsmpx.dpai.ui.ManualProfiles(
        DocumentStore(NioVfs(File(root.parentFile, "manual-profiles").toPath()), "docs"), IdGenerator(Clock.SYSTEM, RandomSource.secure()), Clock.SYSTEM,
        beforeRelease = ::bindLatestPr)

    /** Только фиксированная подготовка PR, пока якорь запуска ещё держит весь контур. */
    @Synchronized
    private fun bindLatestPr(run: com.dpsmpx.dpai.ui.ManualRun, output: String): Outcome<Unit> {
        if (!com.dpsmpx.dpai.ui.LatestPullRequest.isProfile(run.profile)) return Outcome.success(Unit)
        return when (val updated = com.dpsmpx.dpai.ui.LatestPullRequest.rebind(projects(), run, output)) {
            is Outcome.Failure -> updated
            is Outcome.Success -> when (val written = docs.write(PROJECTS, com.dpsmpx.dpai.ui.Projects.toJson(updated.value))) {
                is Outcome.Failure -> { projectsCache = null; written }
                is Outcome.Success -> { projectsCache = updated.value; Outcome.success(Unit) }
            }
        }
    }

    /** Клиент закреплённого target: смена настроек не перенаправит остановку старой команды. */
    fun profileAgent(target: TargetEntry, inApp: com.dpsmpx.dpai.execution.process.ProcessHost?): com.dpsmpx.dpai.execution.agent.AgentClient? {
        val host = if (target.inApp) inApp ?: return null else JschProcessHost(checkNotNull(target.toTarget(knownHostsFile).ssh), target.platform, identities = listOf(KeystoreKey.identity()))
        val t = target.toTarget(knownHostsFile)
        return com.dpsmpx.dpai.execution.agent.AgentClient(host, t.agentCommand, t.agentHome, target.label)
    }

    val knownHostsFile: String = File(root, KNOWN_HOSTS).path

    /** Файлы дерева [root] на ПК-target по SFTP тем же входом, что команды (D-162); [writable] — с записью (D-166). */
    fun pcFiles(target: TargetEntry, root: String, writable: Boolean = false): Outcome<com.dpsmpx.dpai.jsch.SftpTree> {
        if (target.inApp) return Outcome.failure(DiagCode.VALUE_INVALID, "это Linux приложения, не ПК", target.label)
        val ssh = target.toTarget(knownHostsFile).ssh ?: return Outcome.failure(DiagCode.VALUE_INVALID, "у target нет адреса SSH", target.label)
        return com.dpsmpx.dpai.jsch.SftpTree.open(ssh, target.platform, root, listOf(KeystoreKey.identity()), writable = writable)
    }

    /** Команды на ПК-target по SSH тем же входом (D-31): предпросмотр на ПК (D-169). */
    fun pcHost(target: TargetEntry, knownHostsSnapshot: String? = null): Outcome<JschProcessHost> {
        if (target.inApp) return Outcome.failure(DiagCode.VALUE_INVALID, "это Linux приложения, не ПК", target.label)
        val ssh = target.toTarget(knownHostsFile).ssh ?: return Outcome.failure(DiagCode.VALUE_INVALID, "у target нет адреса SSH", target.label)
        return Outcome.success(JschProcessHost(ssh, target.platform, identities = listOf(KeystoreKey.identity()), knownHostsSnapshot = knownHostsSnapshot))
    }
    private val ids = IdGenerator(Clock.SYSTEM, RandomSource.secure())

    init {
        root.mkdirs()
    }

    /**
     * Облачная копия, разложенная прошлым запуском (D-107), применяется здесь —
     * при создании контроллера, до первого чтения документов и журнала
     * (свойства инициализируются по порядку: это — после [vfs] и до всего,
     * что читает данные). Итог: `true` — применена; отказ — с причиной.
     */
    val cloudRestored: com.dpsmpx.dpai.core.result.Outcome<Boolean> = if (manualProfiles.blocked) Outcome.success(false) else com.dpsmpx.dpai.sync.CloudRestore(vfs, Clock.SYSTEM).applyPending()

    /** Каталог данных контура — для облачной копии (D-107). */
    val dataRoot: File get() = root

    /**
     * Настройки восстановлены из прежней целой версии (`STORAGE_RECOVERED_LKG`) —
     * об этом стоит сказать человеку: последняя правка targets не сохранилась
     * (D-87). Список заполняется чтением [targets] и [project].
     */
    val recoveredNotices: List<com.dpsmpx.dpai.core.diagnostics.Diagnostic> get() = synchronized(notices) { notices.values.toList() }

    /**
     * По одной находке на код и предмет, не больше [MAX_NOTICES] (аудит
     * стабильности 2 ноября 2026, A-3): настройки читаются около раза в
     * секунду, и одно «прочитана прежняя версия» дописывалось каждый раз —
     * за недели список съедал память.
     */
    private val notices = LinkedHashMap<Pair<String, String?>, com.dpsmpx.dpai.core.diagnostics.Diagnostic>()

    private fun notice(ds: List<com.dpsmpx.dpai.core.diagnostics.Diagnostic>) = synchronized(notices) {
        for (d in ds) {
            notices.remove(d.code.name to d.subject)
            notices[d.code.name to d.subject] = d
        }
        while (notices.size > MAX_NOTICES) notices.remove(notices.keys.first())
    }

    /**
     * Документ настроек целиком: предупреждения чтения — в [recoveredNotices],
     * а не в мусор. Первое — прочитан ли документ (нет его — тоже «да»).
     */
    private fun <T> bookDocument(key: String, parse: (com.dpsmpx.dpai.core.serialization.JsonObject) -> Outcome<T>): Pair<Boolean, T?> =
        when (val read = docs.read(key)) {
            is Outcome.Success -> {
                notice(read.warnings)
                true to read.value?.let { parse(it.content).valueOrNull() }
            }
            is Outcome.Failure -> {
                notice(read.errors)
                false to null
            }
        }

    /**
     * Targets и проект — в памяти (AI:A-16): экраны спрашивают их часто и
     * из главного потока, а документы меняет только этот контроллер
     * (единственный в процессе). С диска — первое чтение и после неудачной
     * записи; неудачное чтение не запоминается.
     */
    @Volatile
    private var targetsCache: List<TargetEntry>? = null

    @Volatile
    private var projectsCache: com.dpsmpx.dpai.ui.Projects? = null

    @Synchronized
    fun targets(): List<TargetEntry> {
        targetsCache?.let { return it }
        val (ok, value) = bookDocument(BOOK) { TargetBook.fromJson(it) }
        return value.orEmpty().also { if (ok) targetsCache = it }
    }

    /** Записать список targets; кэш — записанное, а при отказе — сброс до чтения с диска. */
    private fun writeTargets(list: List<TargetEntry>) = manualProfiles.edit {
        docs.write(BOOK, TargetBook.toJson(list)).also { targetsCache = if (it is Outcome.Success) list else null }
    }

    fun form(label: String, host: String, port: String, user: String, windows: Boolean, agent: String, configDir: String): Outcome<TargetEntry> =
        TargetForm.validate(ids.next(IdKinds.TARGET), label, host, port, user, windows, agent, configDir)

    /**
     * Рабочие проекты (`DPmetaApp:D-147`; D-179): документ `dpai.app-projects`, а до первой
     * записи — прежний одиночный `dpai.app-project` как список из одного. Неудачное чтение
     * не запоминается.
     */
    @Synchronized
    fun projects(): com.dpsmpx.dpai.ui.Projects {
        projectsCache?.let { return it }
        val (ok, value) = bookDocument(PROJECTS) { com.dpsmpx.dpai.ui.Projects.fromJson(it) }
        if (!ok) return com.dpsmpx.dpai.ui.Projects.EMPTY
        if (value != null) return value.also { projectsCache = it }
        val (legacyOk, legacy) = bookDocument(PROJECT) { com.dpsmpx.dpai.ui.Projects.fromJson(it) }
        val v = legacy ?: com.dpsmpx.dpai.ui.Projects.EMPTY
        if (legacyOk) projectsCache = v
        return v
    }

    /** Выбранный рабочий проект — его показывают экраны (D-179); остальные работают в фоне. */
    fun project(): ProjectEntry? = projects().current

    /** Записать список; прежний одиночный документ после этого не нужен. Отказ — кэш сброшен до чтения с диска. */
    private fun writeProjects(p: com.dpsmpx.dpai.ui.Projects): Outcome<Unit> = manualProfiles.edit {
        when (val w = docs.write(PROJECTS, com.dpsmpx.dpai.ui.Projects.toJson(p))) {
            is Outcome.Failure -> { projectsCache = null; w }
            is Outcome.Success -> {
                projectsCache = p
                if ((docs.read(PROJECT) as? Outcome.Success)?.value != null) docs.delete(PROJECT)
                Outcome.success(Unit)
            }
        }
    }

    /** Добавить или заменить рабочий проект и выбрать его. */
    @Synchronized
    fun putProject(p: ProjectEntry): Outcome<Unit> = when (val n = projects().put(p)) {
        is Outcome.Failure -> n
        is Outcome.Success -> writeProjects(n.value)
    }

    @Synchronized
    internal fun registerChatProject(p: ProjectEntry): Outcome<Unit> {
        val previous = projects()
        return when (val n = previous.registerForChat(p)) {
            is Outcome.Failure -> n
            is Outcome.Success -> if (n.value == previous) Outcome.success(Unit) else writeProjects(n.value)
        }
    }

    @Synchronized
    fun selectProject(id: com.dpsmpx.dpai.core.ids.ProjectId): Outcome<Unit> = when (val n = projects().select(id)) {
        is Outcome.Failure -> n
        is Outcome.Success -> if (n.value == projects()) Outcome.success(Unit) else writeProjects(n.value)
    }

    @Synchronized
    fun removeProject(id: com.dpsmpx.dpai.core.ids.ProjectId): Outcome<Unit> = writeProjects(projects().remove(id))

    @Synchronized
    internal fun updateProjectChecks(p: ProjectEntry, steps: List<com.dpsmpx.dpai.verification.VerifyStep>): Outcome<Unit> {
        return updateProject(p, p.copy(checks = steps))
    }

    @Synchronized
    internal fun updateProject(p: ProjectEntry, replacement: ProjectEntry): Outcome<Unit> {
        val current = projects()
        if (p !in current.projects) return Outcome.failure(DiagCode.STATE_CONFLICT, "рабочий проект изменился")
        return writeProjects(current.copy(projects = current.projects.map { if (it == p) replacement else it }))
    }

    /** [claudeOn] — где идёт ход Claude, если не на [target] (D-50); ключ и known_hosts — пути на нём. */
    fun projectForm(
        target: TargetEntry,
        root: String,
        worktreeRoot: String,
        branch: String,
        check: String,
        claudeOn: TargetEntry? = null,
        identityFile: String = "",
        knownHostsFile: String = "",
    ): Outcome<ProjectEntry> = ProjectForm.validate(ids, target, root, worktreeRoot, branch, check, claudeOn, identityFile, knownHostsFile)

    /** Прежний вход экранов: [p] — добавить или заменить и выбрать; `null` — убрать выбранный. */
    @Synchronized
    fun setProject(p: ProjectEntry?): Outcome<Unit> =
        if (p != null) putProject(p) else projects().current?.let { removeProject(it.project) } ?: Outcome.success(Unit)

    /** Настоящий контроллер над [targets]: SSH — JSch с ключом Keystore, журнал — в каталоге контроллера. */
    /** Разрешены ли уведомления приложения (D-36) — сигнал самодиагностики; задаёт экран. */
    @Volatile
    var notificationsOk: () -> Boolean? = { null }

    fun live(
        targets: List<TargetEntry>,
        project: ProjectEntry?,
        onEvents: (List<com.dpsmpx.dpai.core.events.EventEnvelope>) -> Unit = {},
        onProblem: (Diagnostic) -> Unit = {},
        /** Агент target «в приложении» (D-75, шаг 5); `null` — таких targets нет или Linux не установлен. */
        inAppHost: com.dpsmpx.dpai.execution.process.ProcessHost? = null,
        /** Процессы гостя — Git проекта на target «в приложении». */
        inAppGuest: com.dpsmpx.dpai.execution.process.ProcessHost? = null,
        /** Сессии контуров других рабочих проектов (D-179). */
        neighbours: com.dpsmpx.dpai.orchestrator.NeighbourLoad = com.dpsmpx.dpai.orchestrator.NeighbourLoad.NONE,
        automationGate: com.dpsmpx.dpai.automation.AutomationGate = com.dpsmpx.dpai.automation.AutomationGate.NONE,
        contextProfile: () -> Outcome<com.dpsmpx.dpai.contexts.ContextProfile> = { Outcome.success(com.dpsmpx.dpai.contexts.ContextProfile()) },
        contextSources: (com.dpsmpx.dpai.tasks.TaskRecord, String?) -> Outcome<List<com.dpsmpx.dpai.contexts.ContextSource>> = { _, _ -> Outcome.success(emptyList()) },
        chatFileReferences: ((com.dpsmpx.dpai.core.ids.TaskId, com.dpsmpx.dpai.git.Worktree, com.dpsmpx.dpai.contexts.ContextProfile, com.dpsmpx.dpai.contexts.CliFileBinding) -> Outcome<Unit>)? = null,
    ): LiveSystem {
        // Журнал контура — свой у каждого рабочего проекта; первый (прежний) — в `live/` (D-179).
        val dir = NioVfs(File(root, project?.let { projects().journalDir(it.project) } ?: "live").apply { mkdirs() }.toPath())
        // Карантин хвоста журнала — только после «да» человека и только на одну сборку (D-24).
        val confirmed = dir.exists(QUARANTINE_CONFIRMED)
        return LiveSystem(
            Clock.SYSTEM, dir, targets,
            { e, p -> JschProcessHost(e, p, identities = listOf(KeystoreKey.identity())) }, knownHostsFile,
            controllerVersion = version,
            project = project,
            onEvents = onEvents,
            onProblem = onProblem,
            notificationsOk = notificationsOk,
            quarantineConfirmed = confirmed,
            inAppHost = inAppHost,
            inAppGuest = inAppGuest,
            externalPause = { manualProfiles.blocked || project?.let { workspaceChanges.blocked(it.project.value) } == true },
            neighbours = neighbours,
            automationGate = automationGate,
            contextProfile = contextProfile, contextSources = contextSources, chatFileReferences = chatFileReferences,
        ).also { if (confirmed) runCatching { dir.delete(QUARANTINE_CONFIRMED) } }
    }

    /**
     * Человек подтвердил: журнал испорчен в середине, хвост после порчи — в
     * карантин (D-24; аудит надёжности, A-1). Следующая сборка контура
     * откроет журнал с карантином; отметка одноразовая.
     */
    fun confirmJournalQuarantine() {
        NioVfs(File(root, "live").apply { mkdirs() }.toPath()).write(QUARANTINE_CONFIRMED, "подтверждено человеком\n".toByteArray())
    }

    /**
     * Строка открытого ключа приложения; копия — в `app_key.pub` каталога
     * контроллера: ключ не секретный, а файл проще перенести на target,
     * чем переписать строку.
     */
    fun publicKeyLine(): String {
        val line = KeystoreKey.authorizedKey()
        runCatching { vfs.write(APP_KEY, "$line\n".toByteArray()) }
        return line
    }

    /** Ключ хоста — для сверки отпечатка человеком; в known_hosts он попадает только через [add]. */
    fun probe(entry: TargetEntry): Outcome<ProbedHostKey> = HostKeyProbe.fetch(entry.host, entry.port)

    /** Сохранить target вместе с подтверждённым ключом его хоста. */
    @Synchronized
    fun add(entry: TargetEntry, confirmed: ProbedHostKey): Outcome<Unit> {
        try {
            KnownHosts.save(vfs, KNOWN_HOSTS, confirmed.knownHostsLine)
        } catch (e: java.io.IOException) {
            return Outcome.failure(Diagnostic.fromThrowable(DiagCode.STORAGE_IO_FAILED, "known_hosts не записан", e, KNOWN_HOSTS))
        }
        return when (val w = writeTargets(targets().filter { it.id != entry.id } + entry)) {
            is Outcome.Failure -> w
            is Outcome.Success -> Outcome.success(Unit)
        }
    }

    /**
     * Ещё один слот «в приложении» (D-75, шаг 5; D-29): target без SSH с
     * каталогом слота `/root/.claude-slot-N` в госте — следующий свободный
     * номер. Ключа хоста нет — сверять нечего.
     */
    @Synchronized
    fun addInApp(id: com.dpsmpx.dpai.core.ids.ExecutionTargetId, executor: com.dpsmpx.dpai.core.ids.Executor = com.dpsmpx.dpai.core.ids.Executor.CLAUDE): Outcome<TargetEntry> {
        val used = targets().filter { it.inApp && it.executor == executor }.mapNotNull { it.configDir?.substringAfterLast("-")?.toIntOrNull() }.toSet()
        val n = (1..99).firstOrNull { it !in used } ?: return Outcome.failure(DiagCode.VALUE_INVALID, "слотов «в приложении» — не больше 99")
        val label = if (executor == com.dpsmpx.dpai.core.ids.Executor.CLAUDE) "Linux в приложении · слот $n" else "Linux в приложении · ${executor.title} $n"
        val entry = when (val e = TargetForm.inApp(id, label, com.dpsmpx.dpai.orchestrator.linux.LinuxEnvironment.slotDir(n, executor), executor)) {
            is Outcome.Failure -> return e
            is Outcome.Success -> e.value
        }
        return when (val w = writeTargets(targets() + entry)) {
            is Outcome.Failure -> w
            is Outcome.Success -> Outcome.success(entry)
        }
    }

    /** «Держать сессию в tmux» (D-111): настройка target; остальное не меняется. */
    @Synchronized
    fun setTmux(entry: TargetEntry, on: Boolean): Outcome<Unit> =
        when (val w = writeTargets(targets().map { if (it.id == entry.id) it.copy(tmux = on) else it })) {
            is Outcome.Failure -> w
            is Outcome.Success -> Outcome.success(Unit)
        }

    /**
     * Мест для сессий ИИ на target (`DPmetaApp:D-148`; D-180): 1…4; запись списка targets
     * пересобирает контуры, идущие сессии продолжаются.
     */
    @Synchronized
    fun setSessions(entry: TargetEntry, n: Int): Outcome<Unit> {
        if (n !in com.dpsmpx.dpai.ui.TargetForm.SESSIONS) return Outcome.failure(DiagCode.VALUE_INVALID, "мест — от 1 до 4", "sessions")
        return when (val w = writeTargets(targets().map { if (it.id == entry.id) it.copy(sessions = n) else it })) {
            is Outcome.Failure -> w
            is Outcome.Success -> Outcome.success(Unit)
        }
    }

    /** Переименовать target (слот): имя — от 1 до 60 знаков, как в форме; остальное не меняется. */
    @Synchronized
    fun rename(entry: TargetEntry, label: String): Outcome<Unit> {
        val name = label.trim()
        if (name.isEmpty() || name.length > 60 || name.any { it.isISOControl() }) {
            return Outcome.failure(DiagCode.VALUE_INVALID, "имя — от 1 до 60 знаков", "label")
        }
        return when (val w = writeTargets(targets().map { if (it.id == entry.id) it.copy(label = name) else it })) {
            is Outcome.Failure -> w
            is Outcome.Success -> Outcome.success(Unit)
        }
    }

    @Synchronized
    fun remove(entry: TargetEntry): Outcome<Unit> =
        when (val w = writeTargets(targets().filter { it.id != entry.id })) {
            is Outcome.Failure -> w
            is Outcome.Success -> Outcome.success(Unit)
        }

    /** Настройки для копии (D-51): targets, проект, ключи хостов. */
    @Synchronized
    fun snapshot(): SettingsSnapshot = SettingsSnapshot(targets(), project(), vfs.read(KNOWN_HOSTS)?.toString(Charsets.UTF_8).orEmpty())

    /**
     * Настройки — как в копии (D-51): targets, проект и ключи хостов
     * заменяются целиком. known_hosts — атомарно (A-85).
     */
    @Synchronized
    fun restore(s: SettingsSnapshot): Outcome<Unit> = manualProfiles.edit { restoreSettings(s) }

    private fun restoreSettings(s: SettingsSnapshot): Outcome<Unit> {
        try {
            val tmp = "$KNOWN_HOSTS.tmp"
            vfs.write(tmp, s.knownHosts.toByteArray(Charsets.UTF_8))
            vfs.fsync(tmp)
            vfs.rename(tmp, KNOWN_HOSTS)
        } catch (e: java.io.IOException) {
            return Outcome.failure(Diagnostic.fromThrowable(DiagCode.STORAGE_IO_FAILED, "known_hosts не записан", e, KNOWN_HOSTS))
        }
        writeTargets(s.targets).let { if (it is Outcome.Failure) return it }
        return setProject(s.project)
    }

    /** `dpai agent doctor` на target — по SSH с ключом приложения; «в приложении» — агентом процесса [inAppHost] (D-75). */
    fun doctor(entry: TargetEntry, inAppHost: com.dpsmpx.dpai.execution.process.ProcessHost? = null): Outcome<DoctorResult> {
        val manager = ExecutionTargetManager(
            Clock.SYSTEM,
            sshHost = { e, p -> JschProcessHost(e, p, identities = listOf(KeystoreKey.identity())) },
            controllerVersion = version,
            inAppHost = inAppHost,
        )
        manager.register(entry.toTarget(knownHostsFile))
        return manager.doctor(entry.id)
    }

    /** Проверка Java, arm64 AAPT2 и SDK на обычном SSH-target, без команд пользователя и без записи (D-216). */
    fun sshBuildDoctor(entry: TargetEntry, cancelled: () -> Boolean = { false }): Outcome<com.dpsmpx.dpai.core.serialization.JsonObject> {
        if (entry.inApp || entry.platform != com.dpsmpx.dpai.execution.target.TargetPlatform.POSIX)
            return Outcome.failure(DiagCode.UNSUPPORTED, "проба сборки по SSH доступна для POSIX-target")
        val ssh = checkNotNull(entry.toTarget(knownHostsFile).ssh)
        val host = JschProcessHost(ssh, entry.platform, identities = listOf(KeystoreKey.identity()))
        // JschProcessHost намеренно не принимает workDir: короткие пробы работают в домашнем каталоге SSH.
        return com.dpsmpx.dpai.ui.ToolchainDoctor.run(host, com.dpsmpx.dpai.ui.ToolchainDoctor.sshBuildProbes(), null, cancelled)
    }

    companion object {
        private const val MAX_NOTICES = 20

        /** Отметка «карантин хвоста журнала подтверждён» — в каталоге контура (D-24). */
        private const val QUARANTINE_CONFIRMED = "quarantine-confirmed"
        private const val BOOK = "targets"
        private const val PROJECT = "project"
        private const val PROJECTS = "projects"
        private const val KNOWN_HOSTS = "known_hosts"
        private const val APP_KEY = "app_key.pub"

        @Volatile
        private var instance: Controller? = null

        /**
         * Одна система на процесс; версия — подсистемы «AI» ([BuildConfig.DPAI_VERSION], D-103): с ней
         * `doctor` сверяет версию агента. Кто бы ни создал контроллер первым (экран, служба после
         * перезапуска, терминал), версия та же — и в приложении DPmetaApp, где у APK своя версия.
         */
        private var noBackupRoot: File? = null
        fun install(context: Context) { noBackupRoot = context.applicationContext.noBackupFilesDir }

        fun get(filesDir: File): Controller = instance ?: synchronized(this) {
            instance ?: Controller(File(filesDir, "controller"), BuildConfig.DPAI_VERSION,
                File(noBackupRoot ?: filesDir, "workspace-changes"), noBackupRoot).also { instance = it }
        }
    }
}
