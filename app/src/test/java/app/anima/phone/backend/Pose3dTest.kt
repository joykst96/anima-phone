package app.anima.phone.backend

import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.math.max
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 3D 포즈 계산이 원본 JS(anima-webgpu-next)와 같은지. 기준값은 work/b9/pose_ref.mjs가 만든다 */
@RunWith(RobolectricTestRunner::class)
class Pose3dTest {
    private val rigs by lazy { PoseRigs(File("src/main/assets/pose/mhr_bodies.json").readText(), File("src/main/assets/pose/mhr_bodies.bin").readBytes()) }
    private val ref by lazy { JSONObject(resource("pose_ref.json.gz").decodeToString()) }

    private fun resource(name: String) = GZIPInputStream(javaClass.getResourceAsStream("/pose/$name")!!).use { it.readBytes() }

    private fun JSONArray.objects() = List(length()) { getJSONObject(it) }
    private fun JSONArray.numbers() = DoubleArray(length()) { getDouble(it) }

    // 묶음마다의 가장 큰 오차를 재고 끝에 알린다
    private class Error(val name: String, val limit: Double) {
        var worst = 0.0
        fun near(expected: Double, actual: Double, at: String) {
            val d = abs(expected - actual)
            assertTrue("$name $at: $expected 인데 $actual", d <= limit)
            worst = max(worst, d)
        }
        fun near(expected: DoubleArray, actual: DoubleArray, at: String) {
            assertEquals("$name $at 개수", expected.size, actual.size)
            for (i in expected.indices) near(expected[i], actual[i], "$at[$i]")
        }
        // 사원수는 부호가 반대여도 같은 회전이다
        fun turn(expected: DoubleArray, actual: DoubleArray, at: String) {
            var d = 0.0
            for (i in 0 until 4) d += expected[i] * actual[i]
            near(expected, if (d < 0) DoubleArray(4) { -actual[it] } else actual, at)
        }
        fun report() = println("최대 오차 $name: $worst (허용 $limit)")
    }

    private fun rotations(o: JSONObject) = o.keys().asSequence().associateWith { o.getJSONArray(it).numbers() }

    private fun flat(list: Array<DoubleArray?>) = list.flatMap { it!!.asList() }.toDoubleArray()

    @Test fun `체형마다 뼈의 세계 좌표와 꼭짓점이 원본과 같다`() {
        val error = Error("뼈와 꼭짓점", 1e-6)
        assertEquals(listOf("female", "mhr", "male", "child"), rigs.bodies)
        for (case in ref.getJSONArray("bodies").objects()) {
            val name = case.getString("body")
            val rig = rigs.rig(name)
            error.near(case.getJSONArray("bind").numbers(), rig.bind.flatMap { it.t.asList() }.toDoubleArray(), "$name bind")
            error.near(case.getJSONArray("rest").numbers(), flat(rig.rest), "$name rest")
            val pose = rig.restPose()
            val body = PoseBody(rig)
            body.procedural = false
            body.set(PosePerson(name, rotations(case.getJSONObject("rotations")), case.getJSONArray("root").numbers(), false))
            val world = case.getJSONArray("world").numbers()
            rig.names.forEachIndexed { i, bone -> error.near(world.copyOfRange(i * 3, i * 3 + 3), body.worldPosition(bone), "$name $bone") }
            // 그림을 그리는 길(사원수 → 행렬)로 만든 스킨
            val scene = PoseScene(64, 64, PoseScene.default(64, 64).camera, listOf(body.get()))
            assertEquals(name, scene.people[0].body)
            for ((bone, q) in rotations(case.getJSONObject("rotations"))) {
                val (x, y, z, w) = q
                pose[rig.idx.getValue(bone)] = doubleArrayOf(
                    1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w),
                    2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w),
                    2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y),
                )
            }
            val g = rig.globals(pose, case.getJSONArray("root").numbers())
            val verts = rig.skin(g)
            val sampled = (0 until rig.vertexCount step 487).flatMap { verts.copyOfRange(it * 3, it * 3 + 3).asList() }.toDoubleArray()
            error.near(case.getJSONArray("vertices").numbers(), sampled, "$name vertices")
            error.near(case.getJSONArray("keypoints").numbers(), flat(rig.keypoints(g, verts)), "$name keypoints")
        }
        error.report()
    }

    @Test fun `비틀림 뼈와 손목 나누기와 좌우 뒤집기가 편집기와 같다`() {
        val error = Error("편집기", 1e-6)
        for (case in ref.getJSONArray("edits").objects()) {
            val name = case.getString("body")
            val rig = rigs.rig(name)
            val body = PoseBody(rig)
            body.set(PosePerson(name, rotations(case.getJSONObject("rotations")), case.getJSONArray("root").numbers()))
            fun pose(expected: DoubleArray, at: String) = rig.names.forEachIndexed { i, bone -> error.turn(expected.copyOfRange(i * 4, i * 4 + 4), body.pose[i], "$name $at $bone") }
            fun world(expected: DoubleArray, at: String) = rig.names.forEachIndexed { i, bone -> error.near(expected.copyOfRange(i * 3, i * 3 + 3), body.worldPosition(bone), "$name $at $bone 자리") }
            pose(case.getJSONArray("set").numbers(), "set")
            world(case.getJSONArray("world").numbers(), "set")
            val turns = case.getJSONArray("worldQ").numbers()
            rig.names.forEachIndexed { i, bone -> error.turn(turns.copyOfRange(i * 4, i * 4 + 4), body.worldRotation(bone), "$name $bone 세계 회전") }

            val state = case.getJSONObject("state")
            val got = body.get()
            val expected = rotations(state.getJSONObject("rotations"))
            assertEquals(expected.keys, got.rotations.keys)
            // 다섯째 자리에서 반올림한 값
            for ((bone, q) in expected) error.near(q, got.rotations.getValue(bone), "$name state $bone")
            error.near(state.getJSONArray("root_t").numbers(), got.root, "$name state root")

            case.getJSONArray("ops").objects().forEachIndexed { n, op ->
                val kind = op.getString("op")
                when (kind) {
                    "rotate" -> body.rotate(op.getString("bone"), op.getJSONArray("axis").numbers(), op.getDouble("angle"))
                    "rotateWorld" -> body.rotateWorld(op.getString("bone"), op.getJSONArray("axis").numbers(), op.getDouble("angle"))
                    "release" -> body.release(op.getString("bone"))
                    else -> body.mirror()
                }
                pose(op.getJSONArray("pose").numbers(), "$n $kind")
                error.near(op.getJSONArray("root").numbers(), body.root, "$name $n root")
                world(op.getJSONArray("world").numbers(), "$n $kind")
            }
        }
        error.report()
    }

    private fun keypoints(a: JSONArray): List<Keypoints> = List(a.length()) { i ->
        val person = a.getJSONArray(i)
        Array(18) { k -> person.optJSONArray(k)?.numbers() }
    }

    private fun same(error: Error, expected: List<Keypoints>, actual: List<Keypoints>, at: String) {
        assertEquals("$at 사람 수", expected.size, actual.size)
        for (i in expected.indices) for (k in 0 until 18) {
            val e = expected[i][k]
            val a = actual[i][k]
            assertEquals("$at 사람 $i 관절 $k", e == null, a == null)
            if (e != null) error.near(e, a!!, "$at 사람 $i 관절 $k")
        }
    }

    private fun rgb(argb: IntArray) = ByteArray(argb.size * 3) { (argb[it / 3] shr (16 - 8 * (it % 3))).toByte() }

    @Test fun `OpenPose 그림을 그리고 읽은 것이 원본과 같다`() {
        val error = Error("OpenPose 관절", 1e-6)
        val standard = PoseSkeleton.COLORS
        val alekpet = intArrayOf(0x0000ff, 0xff0000, 0xffaa00, 0xffff00, 0xff5500).map { it or (0xff shl 24) } +
            standard.copyOfRange(4, 12).asList() + standard.copyOfRange(13, 18).asList()
        for (case in ref.getJSONArray("openpose").objects()) {
            val name = case.getString("name")
            val picture = OpenPose.draw(keypoints(case.getJSONArray("people")), 832, 1216)
            val digest = MessageDigest.getInstance("SHA-256").digest(rgb(picture)).joinToString("") { "%02x".format(it) }
            assertEquals("$name 그림", case.getString("sha"), digest)
            same(error, keypoints(case.getJSONArray("decoded")), OpenPose.decode(picture, 832, 1216), name)
            val recolored = IntArray(picture.size) { i -> standard.indexOf(picture[i]).let { if (it >= 0) alekpet[it] else picture[i] } }
            same(error, keypoints(case.getJSONArray("alekpet")), OpenPose.decode(recolored, 832, 1216), "$name AlekPet")
        }
        error.report()
    }

    private fun camera(error: Error, expected: JSONObject, actual: PoseCamera, at: String) {
        error.near(expected.getJSONArray("pos").numbers(), actual.pos, "$at pos")
        error.near(expected.getJSONArray("target").numbers(), actual.target, "$at target")
        error.near(expected.getDouble("fov"), actual.fov, "$at fov")
    }

    @Test fun `2D 관절에서 세운 장면이 원본과 같다`() {
        val error = Error("2D에서 3D", 1e-4)
        for (case in ref.getJSONArray("scenes").objects()) {
            val name = case.getString("name")
            val expected = case.getJSONObject("scene")
            val scene = PoseLift.scene(keypoints(case.getJSONArray("people")), 832, 1216, rigs, case.getString("body"))
            camera(error, expected.getJSONObject("camera"), scene.camera, "$name camera")
            camera(error, expected.getJSONObject("home_camera"), scene.home!!, "$name home")
            error.near(expected.getDouble("floor_y"), scene.floor, "$name floor")
            val people = expected.getJSONArray("people").objects()
            assertEquals(people.size, scene.people.size)
            people.forEachIndexed { i, p ->
                val got = scene.people[i]
                assertEquals(p.getString("body"), got.body)
                assertEquals(false, got.procedural)
                error.near(p.getJSONArray("root_t").numbers(), got.root, "$name $i root")
                val turns = rotations(p.getJSONObject("rotations"))
                assertEquals(turns.keys, got.rotations.keys)
                for ((bone, q) in turns) error.turn(q, got.rotations.getValue(bone), "$name $i $bone")
            }
        }
        error.report()
    }

    @Test fun `목이 없거나 팔다리가 없으면 까닭을 알린다`() {
        fun reason(points: Map<Int, DoubleArray>) = try {
            PoseLift.scene(listOf(Array(18) { points[it] }), 832, 1216, rigs)
            null
        } catch (e: PoseLiftException) {
            e.reason
        }
        assertEquals(PoseLiftException.Reason.NO_NECK, reason(mapOf(0 to doubleArrayOf(1.0, 1.0))))
        assertEquals(PoseLiftException.Reason.NO_LIMBS, reason(mapOf(1 to doubleArrayOf(1.0, 1.0))))
    }

    @Test fun `장면은 JSON으로 옮겨도 같다`() {
        for (case in ref.getJSONArray("scenes").objects()) {
            val scene = PoseScene.fromJson(case.getJSONObject("scene"))
            val again = PoseScene.fromJson(JSONObject(scene.toJson().toString()))
            assertEquals(scene.toJson().toString(), again.toJson().toString())
            assertEquals(false, again.people[0].procedural)
            assertArrayEquals(scene.camera.target, again.camera.target, 0.0)
        }
        val default = PoseScene.fromJson(PoseScene.default(832, 1216).toJson())
        assertEquals(832, default.width)
        assertEquals("female", default.people.single().body)
        assertEquals(true, default.people[0].procedural)
        assertArrayEquals(doubleArrayOf(0.0, 0.95, 3.4), default.camera.pos, 0.0)
    }

    // 어느 색이든 2/255를 넘게 다른 화소의 비율
    private fun differing(expected: ByteArray, actual: ByteArray, limit: Int = 2): Double {
        assertEquals(expected.size, actual.size)
        var count = 0
        for (i in 0 until expected.size / 3) {
            if ((0..2).any { abs((expected[i * 3 + it].toInt() and 0xff) - (actual[i * 3 + it].toInt() and 0xff)) > limit }) count++
        }
        return count.toDouble() / (expected.size / 3)
    }

    @Test fun `렌더한 그림이 원본과 같다`() {
        for (case in ref.getJSONArray("renders").objects()) {
            val name = case.getString("name")
            val w = case.getInt("w")
            val h = case.getInt("h")
            val scene = PoseScene.fromJson(case.getJSONObject("scene"))
            val expected = resource("render_$name.rgb.gz")
            val actual = rgb(PoseRender.render(scene, w, h, rigs, case.getInt("outline")))
            val share = differing(expected, actual)
            var worst = 0
            var any = 0
            for (i in expected.indices) {
                val d = abs((expected[i].toInt() and 0xff) - (actual[i].toInt() and 0xff))
                worst = max(worst, d)
                if (d > 0) any++
            }
            println("렌더 $name: 2/255 넘게 다른 화소 ${share * 100}%, 다른 바이트 $any, 가장 큰 차이 $worst")
            assertTrue("$name: ${share * 100}%", share < 0.001)
        }
    }

    @Test fun `빠른 그림은 외곽선 말고는 색과 음영이 비슷하다`() {
        for (case in ref.getJSONArray("renders").objects()) {
            val scene = PoseScene.fromJson(case.getJSONObject("scene"))
            val w = case.getInt("w")
            val h = case.getInt("h")
            val full = rgb(PoseRender.render(scene, w, h, rigs, 0))
            val fast = rgb(PoseRender.preview(scene, w, h, rigs))
            val share = differing(full, fast, 3)
            println("preview ${case.getString("name")}: 외곽선 없는 render와 3/255 넘게 다른 화소 ${share * 100}%")
            assertTrue("${share * 100}%", share < 0.005)
        }
    }

    @Test fun `그리는 시간을 잰다`() {
        val scenes = ref.getJSONArray("renders").objects()
        val one = PoseScene.default(400, 600)
        val two = PoseScene.fromJson(scenes.first { it.getString("name") == "two" }.getJSONObject("scene"))
        for ((name, scene) in listOf("한 사람" to one, "두 사람" to two)) {
            fun time(draw: () -> Unit): Double {
                repeat(30) { draw() }
                val times = List(21) {
                    val start = System.nanoTime()
                    draw()
                    (System.nanoTime() - start) / 1e6
                }
                return times.sorted()[10]
            }
            println("400×600 $name preview ${time { PoseRender.preview(scene, 400, 600, rigs) }} ms, render ${time { PoseRender.render(scene, 400, 600, rigs) }} ms")
        }
    }
}
