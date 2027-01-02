package app.anima.phone.backend

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import app.anima.phone.Msg
import app.anima.phone.R
import app.anima.phone.SaidException
import app.anima.phone.msg
import app.anima.phone.said
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/**
 * 앱 안의 모델 폴더. 있어야 할 파일의 크기와 SHA-256은 assets/models.tsv에 있다(모델을 올릴 때 만든다).
 *
 * 크기만 보면 뒤바뀐 파일을 못 거른다(묶음 0과 1은 크기가 같다). 그렇다고 그릴 때마다 3.9GB를 읽을 수는 없어서,
 * 넣을 때 한 번 확인한 값을 verified.tsv에 적어 두고 그것과 비교한다.
 */
internal class ModelStore(val dir: File, private val manifest: List<Entry>) {
    data class Entry(val sha256: String, val size: Long, val path: String) {
        /** 이 파일을 쓰는 판. null이면 모든 판이 같이 쓴다. 0.2판의 파일은 처음 나온 자리(맨 위 폴더)에 그대로 있고, 다른 판은 자기 폴더에 있다 */
        val model: String? get() = path.substringBefore('/', "").takeIf { it.startsWith("turbo-") } ?: FIRST.takeIf { OWN.matches(path) }
    }

    /** 고른 폴더 안의 파일 하나. 시험에서는 진짜 파일로 바꿔 끼운다. */
    class Source(val size: Long, val open: () -> InputStream)

    constructor(context: Context) : this(File(context.filesDir, "models"), context.assets.open("models.tsv").bufferedReader().use { parse(it.readText()) })

    private val verified = File(dir, "verified.tsv")

    /** 목록에 있는 판. 0.2가 처음이다 */
    val models = listOf(FIRST) + manifest.mapNotNull { it.model }.distinct().filter { it != FIRST }

    private fun files(model: String) = manifest.filter { it.model == null || it.model == model }

    /** 모든 판이 같이 쓰는 파일이 목록에 있는가 */
    fun has(path: String) = manifest.any { it.path == path }

    fun has(model: String, name: String) = manifest.any { it.model == model && it.path.substringAfterLast('/') == name }

    fun totalBytes(model: String = FIRST) = files(model).sumOf { it.size }

    fun ownBytes(model: String) = manifest.filter { it.model == model }.sumOf { it.size }

    fun missing(model: String = FIRST): List<Entry> {
        val known = readVerified()
        return files(model).filterNot { it in known && File(dir, it.path).length() == it.size }
    }

    /** 이 판만 쓰는 파일이 지금 차지하는 크기. 앱을 갱신해 못 쓰게 된 옛 파일과 받다 만 조각도 센다 */
    fun keptBytes(model: String) = kept(model).sumOf { it.length() }

    /** 이 판만 쓰는 파일을 지운다. 옛 파일과 받다 만 조각도 지운다 */
    fun delete(model: String) {
        val files = kept(model)
        val own = manifest.filter { it.model == model }.map { it.path }
        writeVerified(readVerified().filter { it.path !in own })
        files.forEach { it.delete() }
    }

    private fun kept(model: String): List<File> {
        val own = manifest.filter { it.model == model }.mapTo(HashSet()) { it.path }
        return dir.walk().filter { it.isFile && it.relativeTo(dir).invariantSeparatorsPath.replace(PART_NAME, "") in own }.toList()
    }

    private fun part(entry: Entry) = File(dir, "${entry.path}.${entry.sha256.take(8)}$PART")

    /** 없는 것만 복사한다. 하나가 끝날 때마다 적어 두므로, 끊겨도 다음에는 남은 것부터 한다. */
    fun import(model: String = FIRST, list: () -> Map<String, Source>): Flow<ImportEvent> = flow {
        val need = missing(model)
        val total = need.sumOf { it.size }
        emit(ImportEvent.Progress(0, total))
        if (need.isEmpty()) return@flow emit(ImportEvent.Done)
        try {
            val found = list()
            val absent = need.filter { it.path !in found }
            if (absent.isNotEmpty()) return@flow emit(ImportEvent.Failed(msg(R.string.import_absent, names(absent))))
            val wrong = need.filter { found.getValue(it.path).size != it.size }
            if (wrong.isNotEmpty()) return@flow emit(ImportEvent.Failed(msg(R.string.import_wrong_size, names(wrong))))
            dir.mkdirs()
            dir.walk().filter { it.name.endsWith(PART) }.forEach { it.delete() }
            val room = dir.usableSpace + need.sumOf { File(dir, it.path).length() }
            if (room < total + SPARE) return@flow emit(ImportEvent.Failed(msg(R.string.import_no_space, gb(total + SPARE - room))))
            var done = 0L
            val buffer = ByteArray(1 shl 20)
            for (entry in need) {
                val target = File(dir, entry.path)
                val part = File(dir, entry.path + PART)
                target.parentFile!!.mkdirs()
                writeVerified(readVerified().filter { it.path != entry.path })
                target.delete() // 옛 판을 먼저 지워야 공간이 난다
                try {
                    val digest = MessageDigest.getInstance("SHA-256")
                    found.getValue(entry.path).open().use { from ->
                        part.outputStream().use { to ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = from.read(buffer)
                                if (n < 0) break
                                to.write(buffer, 0, n)
                                digest.update(buffer, 0, n)
                                val before = done
                                done += n
                                if (done / STEP != before / STEP) emit(ImportEvent.Progress(done, total))
                            }
                            to.fd.sync()
                        }
                    }
                    if (digest.digest().joinToString("") { "%02x".format(it) } != entry.sha256) {
                        return@flow emit(ImportEvent.Failed(msg(R.string.import_corrupt, entry.path)))
                    }
                    replace(part, target)
                } finally {
                    part.delete()
                }
                writeVerified(readVerified() + entry)
            }
            emit(ImportEvent.Progress(total, total))
            emit(ImportEvent.Done)
        } catch (e: IOException) {
            emit(ImportEvent.Failed(msg(R.string.import_copy_failed, e.said())))
        } catch (e: SecurityException) {
            emit(ImportEvent.Failed(msg(R.string.import_denied)))
        }
    }.flowOn(Dispatchers.IO)

    /**
     * 없는 것만 인터넷에서 받는다. 받던 파일(.part)은 취소하거나 실패해도 남겨 두고 다음에 그 뒤부터 받는다.
     * 이름에 해시를 넣어, 앱을 갱신해 모델 판이 바뀌면 옛 판의 조각에 이어 붙이지 않는다.
     */
    fun download(http: ModelDownload, model: String = FIRST): Flow<ImportEvent> = flow {
        val need = missing(model)
        val total = need.sumOf { it.size }
        if (need.isEmpty()) {
            emit(ImportEvent.Progress(0, 0))
            return@flow emit(ImportEvent.Done)
        }
        try {
            val parts = need.associateWith(::part)
            val keep = manifest.map(::part).toSet() // 다른 판을 받다 만 조각은 남긴다
            dir.walk().filter { it.name.endsWith(PART) && it !in keep }.toList().forEach { it.delete() }
            parts.forEach { (entry, part) -> if (part.length() > entry.size) part.delete() }
            var done = parts.values.sumOf { it.length() }
            emit(ImportEvent.Progress(done, total))
            dir.mkdirs()
            val room = dir.usableSpace + need.sumOf { File(dir, it.path).length() }
            if (room < total - done + SPARE) return@flow emit(ImportEvent.Failed(msg(R.string.import_no_space, gb(total - done + SPARE - room))))
            var told = System.nanoTime()
            for ((entry, part) in parts) {
                val target = File(dir, entry.path)
                target.parentFile!!.mkdirs()
                writeVerified(readVerified().filter { it.path != entry.path })
                target.delete()
                val others = done - part.length()
                http.fetch(entry, part) { size ->
                    done = others + size
                    val now = System.nanoTime()
                    if (now - told > TELL) {
                        told = now
                        emit(ImportEvent.Progress(done, total))
                    }
                }
                replace(part, target)
                writeVerified(readVerified() + entry)
                done = others + entry.size
            }
            emit(ImportEvent.Progress(total, total))
            emit(ImportEvent.Done)
        } catch (e: ModelDownload.Stopped) {
            emit(ImportEvent.Failed(e.text))
        } catch (e: IOException) {
            emit(ImportEvent.Failed(msg(R.string.import_write_failed, e.said())))
        }
    }.flowOn(Dispatchers.IO)

    private fun readVerified(): Set<Entry> = if (verified.exists()) parse(verified.readText()).toSet() else emptySet()

    private fun writeVerified(entries: Collection<Entry>) {
        val part = File(dir, "verified.tsv$PART")
        part.writeText(entries.joinToString("") { "${it.sha256}\t${it.size}\t${it.path}\n" })
        replace(part, verified)
    }

    private fun replace(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    companion object {
        const val FIRST = "turbo-v0.2"

        /** 맨 위 폴더의 파일 가운데 0.2판만 쓰는 것: 컴파일된 블록, 마지막 층, 변조값, adaLN 가중치 */
        private val OWN = Regex("""[npu][sl]?\d_\d+.*|final_w\.bin|\w+mods(_\w+)?\.bin|(\w+_)?adaln\.bin""")
        private const val PART = ".part"
        /** 받다 만 조각에 붙는 이름. 해시는 옛 목록의 것일 수도 있다 */
        private val PART_NAME = Regex("""(\.[0-9a-f]{8})?\.part$""")
        private const val SPARE = 500_000_000L
        private const val STEP = 32L shl 20 // 이만큼 복사할 때마다 알린다
        private const val TELL = 250_000_000L // 받을 때는 이 시간(ns)마다 알린다

        fun parse(text: String) = text.lines().filter { it.isNotBlank() }.map { l -> l.split('\t').let { Entry(it[0], it[1].toLong(), it[2].trim()) } }

        private fun names(files: List<Entry>): Msg = files.take(3).joinToString { it.path }
            .let { if (files.size > 3) msg(R.string.and_more, it, files.size - 3) else Msg.Raw(it) }

        private fun gb(bytes: Long) = "%.1f".format(bytes / 1e9 + 0.05)

        /** 사용자가 고른 폴더(ACTION_OPEN_DOCUMENT_TREE)의 파일들. 한 단계 아래 폴더(t/)까지 본다. */
        fun list(context: Context, tree: Uri): Map<String, Source> {
            val out = mutableMapOf<String, Source>()
            fun walk(id: String, prefix: String, depth: Int) {
                val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE, Document.COLUMN_MIME_TYPE)
                val cursor = context.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), columns, null, null, null)
                    ?: throw SaidException(msg(R.string.import_folder_unopened))
                cursor.use { c ->
                    while (c.moveToNext()) {
                        val child = c.getString(0)
                        val name = prefix + c.getString(1)
                        if (c.getString(3) == Document.MIME_TYPE_DIR) {
                            if (depth > 0) walk(child, "$name/", depth - 1)
                        } else {
                            val uri = DocumentsContract.buildDocumentUriUsingTree(tree, child)
                            out[name] = Source(c.getLong(2)) { context.contentResolver.openInputStream(uri) ?: throw SaidException(msg(R.string.import_file_unopened, name)) }
                        }
                    }
                }
            }
            walk(DocumentsContract.getTreeDocumentId(tree), "", 1)
            return out
        }
    }
}
