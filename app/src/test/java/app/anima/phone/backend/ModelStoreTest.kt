package app.anima.phone.backend

import app.anima.phone.shown
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ModelStoreTest {
    @get:Rule val temp = TemporaryFolder()

    private val files = mapOf("a.bin" to ByteArray(3_000_000) { (it * 31).toByte() }, "t/b.bin" to ByteArray(500) { it.toByte() })
    private val manifest = files.map { (path, bytes) -> ModelStore.Entry(sha(bytes), bytes.size.toLong(), path) }
    private val dir by lazy { File(temp.root, "models") }
    private val store get() = ModelStore(dir, manifest) // 매번 새로 만들어 디스크에 남은 것만 본다

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun sources(f: Map<String, ByteArray> = files) = f.mapValues { (_, b) -> ModelStore.Source(b.size.toLong()) { ByteArrayInputStream(b) } }
    private fun import(s: Map<String, ModelStore.Source> = sources()) = runBlocking { store.import { s }.toList() }
    private fun missing() = store.missing().map { it.path }
    private fun parts() = dir.walk().filter { it.name.endsWith(".part") }.toList()

    @Test fun 처음부터_끝까지() {
        assertEquals(listOf("a.bin", "t/b.bin"), missing())
        val events = import()
        assertEquals(ImportEvent.Done, events.last())
        assertEquals(ImportEvent.Progress(3_000_500, 3_000_500), events[events.size - 2])
        files.forEach { (path, bytes) -> assertArrayEquals(bytes, File(dir, path).readBytes()) }
        assertEquals(emptyList<String>(), missing())
        assertEquals(emptyList<File>(), parts())
        assertEquals("다 있으면 폴더를 보지도 않는다", listOf(ImportEvent.Progress(0, 0), ImportEvent.Done), runBlocking { store.import { error("보면 안 된다") }.toList() })
    }

    @Test fun 크기만_같은_다른_판은_없는_것으로_친다() {
        import()
        val next = files + ("a.bin" to files.getValue("a.bin").copyOf().also { it[7]++ })
        val updated = ModelStore(dir, next.map { (p, b) -> ModelStore.Entry(sha(b), b.size.toLong(), p) })
        assertEquals(listOf("a.bin"), updated.missing().map { it.path })
        assertEquals(ImportEvent.Done, runBlocking { updated.import { sources(next) }.toList() }.last())
        assertArrayEquals(next.getValue("a.bin"), File(dir, "a.bin").readBytes())
    }

    @Test fun 확인하지_않은_파일이나_잘린_파일은_없는_것으로_친다() {
        dir.mkdirs()
        File(dir, "a.bin").writeBytes(files.getValue("a.bin"))
        assertEquals(listOf("a.bin", "t/b.bin"), missing())
        import()
        File(dir, "a.bin").writeBytes(ByteArray(10))
        assertEquals(listOf("a.bin"), missing())
    }

    @Test fun 폴더가_틀리면_손대지_않는다() {
        import()
        File(dir, "t/b.bin").delete()
        assertTrue((import(sources(files - "t/b.bin")).last() as ImportEvent.Failed).message.shown.contains("t/b.bin"))
        assertTrue((import(sources(files + ("t/b.bin" to ByteArray(3)))).last() as ImportEvent.Failed).message.shown.contains("크기"))
        assertEquals(listOf("t/b.bin"), missing())
    }

    @Test fun 손상된_파일은_남기지_않고_끝난_것은_이어서_쓴다() {
        val bad = files + ("t/b.bin" to ByteArray(500))
        assertTrue((import(sources(bad)).last() as ImportEvent.Failed).message.shown.contains("손상"))
        assertEquals(listOf("t/b.bin"), missing())
        assertEquals(false, File(dir, "t/b.bin").exists())
        assertEquals(emptyList<File>(), parts())
        assertEquals(ImportEvent.Progress(0, 500), import().first())
        assertEquals(emptyList<String>(), missing())
    }

    @Test fun 읽다가_끊기면_알리고_찌꺼기를_지운다() {
        val broken = sources() + ("a.bin" to ModelStore.Source(3_000_000) { throw IOException("끊김") })
        assertTrue((import(broken).last() as ImportEvent.Failed).message.shown.contains("끊김"))
        assertEquals(emptyList<File>(), parts())
        assertEquals(listOf("a.bin", "t/b.bin"), missing())
    }

    // 여러 판: 0.2판의 파일은 맨 위에, 다른 판은 자기 폴더에 있다
    private val many = listOf("enc.onnx" to 100, "u0_1024_qnn.bin" to 1983, "n0_1024.onnx" to 7, "headn.onnx" to 11, "sp8_mods.bin" to 30, "adaln.bin" to 7, "sp8_adaln.bin" to 3, "refmods_char.bin" to 40, "sp8.txt" to 5, "turbo-v1.1/u0_1024_qnn.bin" to 2100, "turbo-v1.1/final_w.bin" to 60, "turbo-v1.2/u0_1024_qnn.bin" to 2200)
        .associate { (path, size) -> path to ByteArray(size) { (it + size).toByte() } }
    private val manyStore get() = ModelStore(dir, many.map { (p, b) -> ModelStore.Entry(sha(b), b.size.toLong(), p) })

    @Test fun 판마다_필요한_것만_넣고_지운다() = runBlocking {
        assertEquals(listOf("turbo-v0.2", "turbo-v1.1", "turbo-v1.2"), manyStore.models)
        assertEquals("같이 쓰는 116 + 자기 것", listOf(2186L, 2276L, 2316L), manyStore.models.map { manyStore.totalBytes(it) })
        assertEquals(listOf(2070L, 2160L, 2200L), manyStore.models.map { manyStore.ownBytes(it) })
        assertEquals(ImportEvent.Done, manyStore.import("turbo-v1.1") { sources(many) }.toList().last())
        assertEquals("0.2판에는 자기 것만 남는다", 2070L, manyStore.missing("turbo-v0.2").sumOf { it.size })
        assertEquals(emptyList<ModelStore.Entry>(), manyStore.missing("turbo-v1.1"))
        assertEquals(ImportEvent.Done, manyStore.import { sources(many) }.toList().last())
        manyStore.delete("turbo-v1.1")
        assertEquals(emptyList<ModelStore.Entry>(), manyStore.missing())
        assertEquals("같이 쓰는 파일은 남는다", 2160L, manyStore.missing("turbo-v1.1").sumOf { it.size })
        manyStore.delete("turbo-v0.2")
        assertEquals(listOf("enc.onnx", "headn.onnx", "sp8.txt", "verified.tsv"), dir.walk().filter { it.isFile }.map { it.name }.sorted().toList())
    }

    @Test fun 맨_위_폴더의_판마다_다른_파일을_이름으로_가려낸다() {
        val model = { path: String -> ModelStore.Entry("0", 1, path).model }
        for (name in listOf("u0_1024_qnn.bin", "p0_512.onnx", "n1_512.onnx", "ps0_1024.onnx", "ns1_1024.onnx", "pl0_1024.onnx", "pl1_1024.onnx", "final_w.bin", "sp8_mods.bin", "lo8_fmods.bin", "refmods_cs.bin", "adaln.bin", "lo8_adaln.bin"))
            assertEquals(name, "turbo-v0.2", model(name))
        for (name in listOf("enc.onnx", "encn.onnx", "encn_qnn.bin", "decn_qnn.bin", "headn.onnx", "lq.bin", "g_none.ab", "sp8.txt", "lo8.txt", "t/te8.onnx", "lite/pose.bin")) assertEquals(name, null, model(name))
        assertEquals("turbo-v1.1", model("turbo-v1.1/pl0_1024.onnx"))
    }

    @Test fun 앱을_갱신해_못_쓰게_된_옛_파일도_세고_지운다() = runBlocking {
        for (model in manyStore.models) assertEquals(ImportEvent.Done, manyStore.import(model) { sources(many) }.toList().last())
        assertEquals(manyStore.models.map { manyStore.ownBytes(it) }, manyStore.models.map { manyStore.keptBytes(it) })
        File(dir, "turbo-v1.1/u0_1024_qnn.bin.0123abcd.part").writeBytes(ByteArray(9)) // 옛 목록으로 받다 만 조각
        val next = many.mapValues { (path, bytes) -> if ("u0_" in path) ByteArray(bytes.size + 50) else bytes }
        val updated = ModelStore(dir, next.map { (p, b) -> ModelStore.Entry(sha(b), b.size.toLong(), p) })
        assertEquals(listOf("turbo-v1.1/u0_1024_qnn.bin"), updated.missing("turbo-v1.1").map { it.path })
        assertEquals("옛 크기에 조각까지", listOf(2070L, 2169L, 2200L), updated.models.map { updated.keptBytes(it) })
        updated.delete("turbo-v1.1")
        assertEquals("다른 판의 것은 남는다", listOf(2070L, 0L, 2200L), updated.models.map { updated.keptBytes(it) })
        assertEquals(emptyList<File>(), File(dir, "turbo-v1.1").listFiles().orEmpty().toList())
        assertEquals("같이 쓰는 파일은 그대로", listOf("u0_1024_qnn.bin"), updated.missing().map { it.path })
    }

    @Test fun 처음에는_남은_것이_없다() = assertEquals(listOf(0L, 0L, 0L), manyStore.models.map { manyStore.keptBytes(it) })
}
