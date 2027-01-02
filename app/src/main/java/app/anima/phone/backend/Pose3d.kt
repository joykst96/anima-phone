package app.anima.phone.backend

// 3D 몸(MHR, Meta, Apache-2.0): 뼈대·스킨, OpenPose 관절 → 3D 자세 추정, 포즈 LLLite용 렌더링(검은 바탕, 음영 있는 몸, 보색 외곽선 4px).
// anima-webgpu-next의 web/js/pose3d.js와 pose3d-editor.js의 Person·mirror를 옮긴 것이다(원래는 comfyui-kludge, MIT). 식과 상수를 바꾸지 않는다.
// 대조 시험은 Pose3dTest.kt(기준값은 work/b9/pose_ref.mjs가 원본 JS로 만든다).
// 좌표는 미터, Y가 위, +X가 몸의 왼쪽, +Z가 몸의 앞. 3×3 행렬은 행 우선 9개 배열, 사원수는 [x, y, z, w].

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import org.json.JSONArray
import org.json.JSONObject

private val KP = listOf("nose", "neck", "r_sho", "r_elb", "r_wri", "l_sho", "l_elb", "l_wri", "r_hip", "r_knee", "r_ank", "l_hip", "l_knee", "l_ank", "r_eye", "l_eye", "r_ear", "l_ear")
private val KP_BONE = mapOf(
    "neck" to "c_neck", "r_sho" to "r_uparm", "r_elb" to "r_lowarm", "r_wri" to "r_wrist", "l_sho" to "l_uparm", "l_elb" to "l_lowarm", "l_wri" to "l_wrist",
    "r_hip" to "r_upleg", "r_knee" to "r_lowleg", "r_ank" to "r_foot", "l_hip" to "l_upleg", "l_knee" to "l_lowleg", "l_ank" to "l_foot",
)
private val KP_FACE = listOf("nose" to "nose", "r_eye" to "right_eye", "l_eye" to "left_eye", "r_ear" to "right_ear", "l_ear" to "left_ear")

// 사람마다의 몸 색(포즈 LLLite가 학습한 색 순서)
private val BODY_RGB = intArrayOf(0xd6a85f, 0x4fd0e0, 0xd050d0, 0x70d060)
private fun defaultCamera() = PoseCamera(doubleArrayOf(0.0, 0.95, 3.4), doubleArrayOf(0.0, 0.88, 0.0), 36.0)

// ── 벡터 · 행렬 ──
private val I3 = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
private fun v3(x: Double, y: Double, z: Double) = doubleArrayOf(x, y, z)
private fun add(a: DoubleArray, b: DoubleArray) = v3(a[0] + b[0], a[1] + b[1], a[2] + b[2])
private fun sub(a: DoubleArray, b: DoubleArray) = v3(a[0] - b[0], a[1] - b[1], a[2] - b[2])
private fun mul(a: DoubleArray, s: Double) = v3(a[0] * s, a[1] * s, a[2] * s)
private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
private fun cross(a: DoubleArray, b: DoubleArray) = v3(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
private fun norm(a: DoubleArray) = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])
private fun hyp(x: Double, y: Double) = kotlin.math.hypot(x, y)
private fun unit(a: DoubleArray) = mul(a, 1 / norm(a))
private fun mid(a: DoubleArray, b: DoubleArray) = mul(add(a, b), 0.5)
private fun mm(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { n ->
    val i = n / 3
    val j = n % 3
    a[i * 3] * b[j] + a[i * 3 + 1] * b[3 + j] + a[i * 3 + 2] * b[6 + j]
}
private fun mv(m: DoubleArray, v: DoubleArray) =
    v3(m[0] * v[0] + m[1] * v[1] + m[2] * v[2], m[3] * v[0] + m[4] * v[1] + m[5] * v[2], m[6] * v[0] + m[7] * v[1] + m[8] * v[2])
private fun tr(m: DoubleArray) = doubleArrayOf(m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8])
private fun inv(m: DoubleArray): DoubleArray {
    val c0 = m[4] * m[8] - m[5] * m[7]
    val c1 = m[5] * m[6] - m[3] * m[8]
    val c2 = m[3] * m[7] - m[4] * m[6]
    val d = 1 / (m[0] * c0 + m[1] * c1 + m[2] * c2)
    return doubleArrayOf(
        c0 * d, (m[2] * m[7] - m[1] * m[8]) * d, (m[1] * m[5] - m[2] * m[4]) * d,
        c1 * d, (m[0] * m[8] - m[2] * m[6]) * d, (m[2] * m[3] - m[0] * m[5]) * d,
        c2 * d, (m[1] * m[6] - m[0] * m[7]) * d, (m[0] * m[4] - m[1] * m[3]) * d,
    )
}
private fun clamp(v: Double, lo: Double, hi: Double) = min(hi, max(lo, v))
private fun length4(q: DoubleArray) = sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3])

private fun quatMat(q: DoubleArray): DoubleArray {
    val (x, y, z, w) = q
    return doubleArrayOf(
        1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w),
        2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w),
        2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y),
    )
}
private fun matQuat(m: DoubleArray): DoubleArray {
    val t = m[0] + m[4] + m[8]
    val q: DoubleArray
    if (t > 0) {
        val s = sqrt(t + 1) * 2
        q = doubleArrayOf((m[7] - m[5]) / s, (m[2] - m[6]) / s, (m[3] - m[1]) / s, 0.25 * s)
    } else {
        val i = if (m[0] >= m[4] && m[0] >= m[8]) 0 else if (m[4] >= m[8]) 1 else 2
        val j = (i + 1) % 3
        val k = (i + 2) % 3
        fun at(r: Int, c: Int) = m[r * 3 + c]
        val s = sqrt(1 + at(i, i) - at(j, j) - at(k, k)) * 2
        q = doubleArrayOf(0.0, 0.0, 0.0, (at(k, j) - at(j, k)) / s)
        q[i] = 0.25 * s
        q[j] = (at(j, i) + at(i, j)) / s
        q[k] = (at(k, i) + at(i, k)) / s
    }
    val n = length4(q)
    return DoubleArray(4) { q[it] / n }
}
private fun quatPose(q: DoubleArray): DoubleArray {
    val n = length4(q)
    return quatMat(DoubleArray(4) { q[it] / n })
}
private fun axisAngle(axis: DoubleArray, ang: Double): DoubleArray {
    val (x, y, z) = unit(axis)
    val k = doubleArrayOf(0.0, -z, y, z, 0.0, -x, -y, x, 0.0)
    val k2 = mm(k, k)
    val s = sin(ang)
    val c = 1 - cos(ang)
    return DoubleArray(9) { I3[it] + s * k[it] + c * k2[it] }
}
// a를 b로 보내는 가장 작은 회전
private fun rotBetween(from: DoubleArray, to: DoubleArray): DoubleArray {
    val a = unit(from)
    val b = unit(to)
    val v = cross(a, b)
    val c = clamp(dot(a, b), -1.0, 1.0)
    if (c < -1 + 1e-9) {
        val m = DoubleArray(3) { abs(a[it]) }
        val e = DoubleArray(3)
        var least = 0
        for (i in 1..2) if (m[i] < m[least]) least = i
        e[least] = 1.0
        val x = unit(cross(a, e))
        return DoubleArray(9) { 2 * x[it / 3] * x[it % 3] - I3[it] }
    }
    val k = doubleArrayOf(0.0, -v[2], v[1], v[2], 0.0, -v[0], -v[1], v[0], 0.0)
    val k2 = mm(k, k)
    return DoubleArray(9) { I3[it] + k[it] + k2[it] / (1 + c) }
}
// r^t (회전의 일부)
private fun fracRot(r: DoubleArray, t: Double): DoubleArray {
    val ang = acos(clamp((r[0] + r[4] + r[8] - 1) / 2, -1.0, 1.0))
    if (ang < 1e-9) return I3.copyOf()
    var axis = v3(r[7] - r[5], r[2] - r[6], r[3] - r[1])
    if (norm(axis) < 1e-9) {
        // 180도: (r + I) / 2 = 축·축ᵀ
        val m = DoubleArray(9) { (r[it] + I3[it]) / 2 }
        var c = 0
        for (b in 1..2) if (m[b * 4] > m[c * 4]) c = b
        axis = v3(m[c], m[3 + c], m[6 + c])
    }
    return axisAngle(axis, ang * t)
}
// tr(Rᵀ M)이 가장 큰 회전 R. M의 극분해, 점 맞추기(Kabsch)의 답. 4×4 대칭 행렬의 가장 큰 고유벡터(사원수)로 구한다(Horn, Jacobi 회전).
private fun nearestRot(mat: DoubleArray): DoubleArray {
    val a = mat[0]; val b = mat[1]; val c = mat[2]; val d = mat[3]; val e = mat[4]; val f = mat[5]; val g = mat[6]; val h = mat[7]; val i = mat[8]
    val n = arrayOf(
        doubleArrayOf(a + e + i, h - f, c - g, d - b),
        doubleArrayOf(h - f, a - e - i, b + d, c + g),
        doubleArrayOf(c - g, b + d, e - a - i, f + h),
        doubleArrayOf(d - b, c + g, f + h, i - a - e),
    )
    val v = Array(4) { r -> DoubleArray(4) { s -> if (r == s) 1.0 else 0.0 } }
    for (sweep in 0 until 50) {
        var off = 0.0
        var all = 0.0
        for (p in 0 until 4) for (q in 0 until 4) if (p == q) all += n[p][q] * n[p][q] else off += n[p][q] * n[p][q]
        if (off <= 1e-32 * all) break
        for (p in 0 until 3) for (q in p + 1 until 4) {
            if (n[p][q] == 0.0) continue
            val th = (n[q][q] - n[p][p]) / (2 * n[p][q])
            val t = (if (th >= 0) 1 else -1) / (abs(th) + sqrt(th * th + 1))
            val cs = 1 / sqrt(t * t + 1)
            val sn = t * cs
            for (k in 0 until 4) {
                val x = n[k][p]
                val y = n[k][q]
                n[k][p] = cs * x - sn * y
                n[k][q] = sn * x + cs * y
            }
            for (k in 0 until 4) {
                val x = n[p][k]
                val y = n[q][k]
                n[p][k] = cs * x - sn * y
                n[q][k] = sn * x + cs * y
            }
            for (k in 0 until 4) {
                val x = v[k][p]
                val y = v[k][q]
                v[k][p] = cs * x - sn * y
                v[k][q] = sn * x + cs * y
            }
        }
    }
    var m = 0
    for (y in 1 until 4) if (n[y][y] > n[m][m]) m = y
    return quatPose(doubleArrayOf(v[1][m], v[2][m], v[3][m], v[0][m]))
}
// x축은 그대로, y는 가깝게 맞춘 직교 틀(열 = x, y, z)
private fun basis(xAxis: DoubleArray, yAxis: DoubleArray): DoubleArray {
    val x = unit(xAxis)
    val z = unit(cross(x, yAxis))
    val y = cross(z, x)
    return doubleArrayOf(x[0], y[0], z[0], x[1], y[1], z[1], x[2], y[2], z[2])
}

// ── 사원수(three.js Quaternion과 같은 곱 순서) ──
private fun qmul(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
    a[0] * b[3] + a[3] * b[0] + a[1] * b[2] - a[2] * b[1],
    a[1] * b[3] + a[3] * b[1] + a[2] * b[0] - a[0] * b[2],
    a[2] * b[3] + a[3] * b[2] + a[0] * b[1] - a[1] * b[0],
    a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2],
)
private fun conj(q: DoubleArray) = doubleArrayOf(-q[0], -q[1], -q[2], q[3])
private fun qaxis(axis: DoubleArray, angle: Double): DoubleArray {
    val s = sin(angle / 2)
    return doubleArrayOf(axis[0] * s, axis[1] * s, axis[2] * s, cos(angle / 2))
}
private fun qidentity() = doubleArrayOf(0.0, 0.0, 0.0, 1.0)
private fun qnormalized(q: DoubleArray): DoubleArray {
    val n = length4(q)
    return if (n == 0.0) qidentity() else DoubleArray(4) { q[it] / n }
}

private fun JSONArray.doubles() = DoubleArray(length()) { getDouble(it) }
private fun JSONArray.ints() = IntArray(length()) { getInt(it) }
private fun array(v: DoubleArray) = JSONArray().also { a -> v.forEach { a.put(it) } }

// ── 몸 ──
private class Landmark(val v: IntArray, val w: DoubleArray)
private class Term(val source: Int, val axis: Int, val weight: Double)
private class Procedural(val bone: Int, val axes: List<List<Term>>)

// 뼈의 세계 변환
internal class Xf(val m: DoubleArray, val t: DoubleArray)

class Rig internal constructor(meta: JSONObject, bin: ByteBuffer, val body: String) {
    val names: List<String>
    val parents: IntArray
    val idx: Map<String, Int>
    internal val n: Int
    val vertexCount: Int = meta.getInt("vertices")
    private val influences = meta.getInt("influences")
    internal val localR: List<DoubleArray>
    private val localS: DoubleArray
    internal val localT: List<DoubleArray>
    internal val faces: IntArray
    private val skinIdx: IntArray
    private val skinW: DoubleArray
    internal val verts: DoubleArray
    private val landmarks: Map<String, Landmark>
    private val proc: List<Procedural>
    internal val bind: Array<Xf>
    private val bindInv: Array<Xf>
    internal val bindQ: Array<DoubleArray>

    init {
        val nameArray = meta.getJSONArray("names")
        names = List(nameArray.length()) { nameArray.getString(it) }
        n = names.size
        parents = meta.getJSONArray("parents").ints()
        idx = names.withIndex().associate { (i, v) -> v to i }
        val r = meta.getJSONArray("localR")
        localR = List(n) { r.getJSONArray(it).doubles() }
        localS = meta.getJSONArray("localS").doubles()
        val t = meta.getJSONObject("bodies").getJSONObject(body).getJSONArray("localT").doubles()
        localT = List(n) { t.copyOfRange(it * 3, it * 3 + 3) }
        val layout = meta.getJSONObject("layout")
        fun at(name: String) = layout.getInt(name)
        val faceAt = at("faces")
        faces = IntArray(meta.getInt("faces") * 3) { bin.getShort(faceAt + it * 2).toInt() and 0xffff }
        val idxAt = at("skinIdx")
        skinIdx = IntArray(vertexCount * influences) { bin.get(idxAt + it).toInt() and 0xff }
        val wAt = at("skinW")
        skinW = DoubleArray(vertexCount * influences) { bin.getFloat(wAt + it * 4).toDouble() }
        val vAt = at("verts_$body")
        verts = DoubleArray(vertexCount * 3) { bin.getFloat(vAt + it * 4).toDouble() }
        val lm = meta.getJSONObject("landmarks")
        landmarks = lm.keys().asSequence().associateWith { key ->
            val o = lm.getJSONObject(key)
            Landmark(o.getJSONArray("v").ints(), o.getJSONArray("w").doubles())
        }
        val pr = meta.getJSONArray("proceduralRotations")
        proc = List(pr.length()) { i ->
            val o = pr.getJSONObject(i)
            val axes = o.getJSONArray("axes")
            Procedural(o.getInt("bone"), List(axes.length()) { a ->
                val terms = axes.getJSONArray(a)
                List(terms.length()) { k -> terms.getJSONArray(k).let { Term(it.getInt(0), it.getInt(1), it.getDouble(2)) } }
            })
        }
        bind = globals(restPose())
        bindInv = Array(n) {
            val mi = inv(bind[it].m)
            Xf(mi, mul(mv(mi, bind[it].t), -1.0))
        }
        bindQ = Array(n) { matQuat(localR[it]) }
    }

    internal fun restPose(): Array<DoubleArray> = Array(n) { I3 }

    // pose: 뼈마다의 회전(결합 자세의 회전 다음에 적용) → 뼈마다의 { m, t }(세계 좌표)
    internal fun globals(pose: Array<DoubleArray>, root: DoubleArray = DoubleArray(3)): Array<Xf> {
        val g = arrayOfNulls<Xf>(n)
        for (i in 0 until n) {
            val s = localS[i]
            val m = mm(localR[i], pose[i])
            for (k in 0 until 9) m[k] *= s
            val p = parents[i]
            g[i] = if (p < 0) Xf(m, localT[i]) else Xf(mm(g[p]!!.m, m), add(mv(g[p]!!.m, localT[i]), g[p]!!.t))
        }
        return Array(n) { Xf(g[it]!!.m, add(g[it]!!.t, root)) }
    }

    // out: 꼭짓점 수 × 3, palette: 뼈 수 × 12. 둘 다 다시 써도 된다
    internal fun skin(g: Array<Xf>, out: DoubleArray = DoubleArray(vertexCount * 3), palette: DoubleArray = DoubleArray(n * 12)): DoubleArray {
        for (i in 0 until n) {
            val a = mm(g[i].m, bindInv[i].m)
            val b = add(mv(g[i].m, bindInv[i].t), g[i].t)
            for (r in 0 until 3) {
                val o = i * 12 + r * 4
                palette[o] = a[r * 3]
                palette[o + 1] = a[r * 3 + 1]
                palette[o + 2] = a[r * 3 + 2]
                palette[o + 3] = b[r]
            }
        }
        val k = influences
        for (v in 0 until vertexCount) {
            val x = verts[v * 3]
            val y = verts[v * 3 + 1]
            val z = verts[v * 3 + 2]
            var ox = 0.0
            var oy = 0.0
            var oz = 0.0
            for (j in v * k until (v + 1) * k) {
                val w = skinW[j]
                if (w == 0.0) continue
                val o = skinIdx[j] * 12
                ox += w * (palette[o] * x + palette[o + 1] * y + palette[o + 2] * z + palette[o + 3])
                oy += w * (palette[o + 4] * x + palette[o + 5] * y + palette[o + 6] * z + palette[o + 7])
                oz += w * (palette[o + 8] * x + palette[o + 9] * y + palette[o + 10] * z + palette[o + 11])
            }
            out[v * 3] = ox
            out[v * 3 + 1] = oy
            out[v * 3 + 2] = oz
        }
        return out
    }

    internal fun keypoints(g: Array<Xf>, skinned: DoubleArray): Array<DoubleArray?> {
        val out = Array(KP.size) { i -> KP_BONE[KP[i]]?.let { g[idx.getValue(it)].t } }
        for ((k, name) in KP_FACE) {
            val lm = landmarks[name] ?: continue
            val p = DoubleArray(3)
            lm.v.forEachIndexed { i, v -> for (c in 0 until 3) p[c] += skinned[v * 3 + c] * lm.w[i] }
            out[KP.indexOf(k)] = p
        }
        return out
    }

    internal val rest: Array<DoubleArray?> by lazy { keypoints(bind, verts) }

    // 비틀림 뼈가 따라갈 회전: 손목 비틀림 뼈는 손목과 합쳐서 센다
    private fun sourcePose(pose: Array<DoubleArray>, i: Int): DoubleArray {
        val name = names[i]
        if (name.endsWith("_wrist_twist")) {
            val w = idx[name.replace("_wrist_twist", "_wrist")]
            if (w != null) return qmul(pose[i], pose[w])
        }
        return pose[i]
    }

    // 비틀림 뼈는 원래 뼈의 비틀림을 일부만 따라간다(MHR의 proceduralRotations)
    internal fun updateProcedural(pose: Array<DoubleArray>) {
        for (pr in proc) {
            var q = qidentity()
            pr.axes.forEachIndexed { a, terms ->
                var ang = 0.0
                for (term in terms) ang += term.weight * twistAngle(sourcePose(pose, term.source), term.axis)
                if (ang != 0.0 && !ang.isNaN()) q = qmul(q, qaxis(DoubleArray(3).also { it[a] = 1.0 }, ang))
            }
            q.copyInto(pose[pr.bone])
        }
    }
}

internal fun twistAngle(q: DoubleArray, axis: Int): Double {
    var a = 2 * atan2(q[axis], q[3])
    if (a > PI) a -= 2 * PI
    if (a < -PI) a += 2 * PI
    return a
}

/** 몸 자산(mhr_bodies.json · .bin). [rig]는 체형마다 한 번 만들어 다시 쓴다 */
class PoseRigs(json: String, bin: ByteArray) {
    private val meta = JSONObject(json)
    private val data = ByteBuffer.wrap(bin).order(ByteOrder.LITTLE_ENDIAN)
    private val made = HashMap<String, Rig>()
    val bodies: List<String> = meta.getJSONObject("bodies").keys().asSequence().toList()

    // 없는 체형은 female
    @Synchronized
    fun rig(body: String): Rig {
        val b = if (body in bodies) body else "female"
        return made.getOrPut(b) { Rig(meta, data, b) }
    }
}

// ── 장면 ──
object PoseSkeleton {
    val LIMBS: List<IntArray> = listOf(1 to 2, 1 to 5, 2 to 3, 3 to 4, 5 to 6, 6 to 7, 1 to 8, 8 to 9, 9 to 10, 1 to 11, 11 to 12, 12 to 13, 1 to 0, 0 to 14, 14 to 16, 0 to 15, 15 to 17)
        .map { intArrayOf(it.first, it.second) }
    val COLORS: IntArray = intArrayOf(
        0xff0000, 0xff5500, 0xffaa00, 0xffff00, 0xaaff00, 0x55ff00, 0x00ff00, 0x00ff55, 0x00ffaa,
        0x00ffff, 0x00aaff, 0x0055ff, 0x0000ff, 0x5500ff, 0xaa00ff, 0xff00ff, 0xff00aa, 0xff0055,
    ).map { it or (0xff shl 24) }.toIntArray()
    val BODY_COLORS: IntArray = BODY_RGB.map { it or (0xff shl 24) }.toIntArray()
}

/** 관절 18개의 [x, y] 화소 좌표, 숨긴 것은 null */
typealias Keypoints = Array<DoubleArray?>

class PoseCamera(val pos: DoubleArray, val target: DoubleArray, val fov: Double) {
    internal fun toJson() = JSONObject().put("pos", array(pos)).put("target", array(target)).put("fov", fov)
}

private fun camera(o: JSONObject?): PoseCamera {
    val d = defaultCamera()
    if (o == null) return d
    return PoseCamera(o.optJSONArray("pos")?.doubles() ?: d.pos, o.optJSONArray("target")?.doubles() ?: d.target, o.optDouble("fov", d.fov))
}

class PosePerson(val body: String, val rotations: Map<String, DoubleArray>, val root: DoubleArray, val procedural: Boolean = true)

class PoseScene(val width: Int, val height: Int, val camera: PoseCamera, val people: List<PosePerson>, val home: PoseCamera? = null, val floor: Double = 0.0) {
    fun toJson(): JSONObject {
        val list = JSONArray()
        for (p in people) {
            val rotations = JSONObject()
            for ((name, q) in p.rotations) rotations.put(name, array(q))
            val o = JSONObject().put("body", p.body).put("rotations", rotations).put("root_t", array(p.root))
            if (!p.procedural) o.put("procedural", false)
            list.put(o)
        }
        val o = JSONObject().put("version", 1).put("width", width).put("height", height).put("camera", camera.toJson())
        if (home != null) o.put("home_camera", home.toJson())
        return o.put("floor_y", floor).put("people", list)
    }

    companion object {
        fun fromJson(o: JSONObject): PoseScene {
            val list = o.optJSONArray("people") ?: JSONArray()
            val people = List(list.length()) { i ->
                val p = list.getJSONObject(i)
                val rotations = LinkedHashMap<String, DoubleArray>()
                p.optJSONObject("rotations")?.let { r ->
                    for (name in r.keys()) r.optJSONArray(name)?.takeIf { it.length() == 4 }?.let { rotations[name] = it.doubles() }
                }
                PosePerson(p.optString("body", "female"), rotations, p.optJSONArray("root_t")?.doubles() ?: DoubleArray(3), p.optBoolean("procedural", true))
            }
            return PoseScene(
                o.optInt("width", 832), o.optInt("height", 1216), camera(o.optJSONObject("camera")), people,
                o.optJSONObject("home_camera")?.let(::camera), o.optDouble("floor_y", 0.0),
            )
        }

        fun default(w: Int, h: Int): PoseScene = PoseScene(w, h, defaultCamera(), listOf(PosePerson("female", emptyMap(), DoubleArray(3))))
    }
}

// ── 편집 중인 몸 ──
private val WRIST_TWIST = mapOf("l_wrist" to "l_wrist_twist", "r_wrist" to "r_wrist_twist")
private fun r5(v: Double) = floor(v * 1e5 + 0.5) / 1e5

/** 편집 중인 몸 하나(JS 편집기의 Person). [pose]는 뼈마다의 회전 사원수, 결합 자세 회전의 오른쪽에 곱한다 */
class PoseBody(val rig: Rig) {
    var root: DoubleArray = DoubleArray(3)
    // false = OpenPose에서 온 사람: 비틀림 뼈를 주어진 그대로 둔다(렌더러와 같게)
    var procedural: Boolean = true
    val pose: Array<DoubleArray> = Array(rig.n) { qidentity() }

    // 세계 변환은 값이 바뀐 때에만 다시 계산한다. pose와 root는 밖에서 고칠 수 있어 값 자체를 견준다
    private val seen = DoubleArray(rig.n * 4 + 3)
    private var cache: Array<Xf>? = null

    private fun globals(): Array<Xf> {
        var same = cache != null
        var o = 0
        for (q in pose) for (v in q) {
            if (seen[o] != v) {
                seen[o] = v
                same = false
            }
            o++
        }
        for (v in root) {
            if (seen[o] != v) {
                seen[o] = v
                same = false
            }
            o++
        }
        if (!same) cache = rig.globals(Array(rig.n) { quatPose(pose[it]) }, root)
        return cache!!
    }

    private fun update() {
        if (procedural) rig.updateProcedural(pose)
    }

    // 체형은 rig가 정한다(p.body는 보지 않는다)
    fun set(p: PosePerson) {
        procedural = p.procedural
        for (q in pose) qidentity().copyInto(q)
        for ((name, q) in p.rotations) {
            val i = rig.idx[name]
            if (i != null && q.size == 4) qnormalized(q).copyInto(pose[i])
        }
        update()
        root = p.root.copyOf()
    }

    fun get(): PosePerson {
        val rotations = LinkedHashMap<String, DoubleArray>()
        pose.forEachIndexed { i, q -> if (abs(q[3]) < 0.999999) rotations[rig.names[i]] = DoubleArray(4) { r5(q[it]) } }
        return PosePerson(rig.body, rotations, DoubleArray(3) { r5(root[it]) }, procedural)
    }

    fun worldPosition(bone: String): DoubleArray = globals()[rig.idx.getValue(bone)].t.copyOf()

    fun worldRotation(bone: String): DoubleArray = matQuat(globals()[rig.idx.getValue(bone)].m)

    fun rotate(bone: String, localAxis: DoubleArray, angle: Double) {
        val i = rig.idx.getValue(bone)
        qnormalized(qmul(pose[i], qaxis(unit(localAxis), angle))).copyInto(pose[i])
        update()
    }

    fun rotateWorld(bone: String, worldAxis: DoubleArray, angle: Double) {
        val i = rig.idx.getValue(bone)
        val p = rig.parents[i]
        val parent = if (p >= 0) matQuat(globals()[p].m) else qidentity()
        val a = qmul(parent, rig.bindQ[i])
        qnormalized(qmul(qmul(qmul(conj(a), qaxis(unit(worldAxis), angle)), a), pose[i])).copyInto(pose[i])
        update()
    }

    // 손목을 돌린 것은 놓을 때 나눈다: 팔뚝 축의 비틀림은 *_wrist_twist(팔뚝의 비틀림 뼈가 따라가는 뼈)로, 나머지는 *_wrist에
    private fun rebalanceWrist(name: String) {
        val t = rig.idx[WRIST_TWIST[name] ?: return] ?: return
        val w = rig.idx.getValue(name)
        val total = qmul(pose[t], pose[w])
        qaxis(v3(1.0, 0.0, 0.0), twistAngle(total, 0)).copyInto(pose[t])
        qmul(conj(pose[t]), total).copyInto(pose[w])
    }

    fun release(bone: String) {
        rebalanceWrist(bone)
        update()
    }

    // 왼쪽 · 오른쪽 뼈의 회전을 맞바꾸고 몸의 YZ면에 비춘다(뼈대가 X로 대칭이다)
    fun mirror() {
        val old = Array(rig.n) { pose[it].copyOf() }
        val rest = arrayOfNulls<DoubleArray>(rig.n)
        for (i in 0 until rig.n) {
            val par = rig.parents[i]
            rest[i] = qmul(if (par >= 0) rest[par]!! else qidentity(), rig.bindQ[i])
        }
        rig.names.forEachIndexed { i, name ->
            val other = if (name.startsWith("l_")) "r_" + name.substring(2) else if (name.startsWith("r_")) "l_" + name.substring(2) else name
            val j = rig.idx[other] ?: return@forEachIndexed
            val d = qmul(qmul(rest[j]!!, old[j]), conj(rest[j]!!))
            qmul(qmul(conj(rest[i]!!), doubleArrayOf(d[0], -d[1], -d[2], d[3])), rest[i]!!).copyInto(pose[i])
        }
        update()
        root = v3(-root[0], root[1], root[2])
    }
}

// ── 3D 관절 위치 → 뼈 회전 ──
private class Poser(val rig: Rig) {
    val pose = rig.restPose()
    var root = DoubleArray(3)
    private val hinge = HashMap<String, DoubleArray>()

    init {
        for ((up, lo, bend) in listOf(Triple("l_uparm", "l_lowarm", 1.0), Triple("r_uparm", "r_lowarm", 1.0), Triple("l_upleg", "l_lowleg", -1.0), Triple("r_upleg", "r_lowleg", -1.0))) {
            val u = sub(rig.bind[rig.idx.getValue(lo)].t, rig.bind[rig.idx.getValue(up)].t)
            hinge[up] = mv(tr(rig.bind[rig.idx.getValue(up)].m), unit(cross(u, v3(0.0, 0.0, bend))))
        }
    }

    fun g() = rig.globals(pose, root)

    fun rotateWorld(bone: String, w: DoubleArray, g: Array<Xf> = g()) {
        val b = rig.idx.getValue(bone)
        val p = rig.parents[b]
        val m = mm(if (p >= 0) g[p].m else I3, rig.localR[b])
        pose[b] = nearestRot(mm(mm(mm(inv(m), w), m), pose[b]))
    }

    fun aim(bone: String, child: String, dir: DoubleArray) {
        val g = g()
        rotateWorld(bone, rotBetween(sub(g[rig.idx.getValue(child)].t, g[rig.idx.getValue(bone)].t), dir), g)
    }

    // target: { 관절 이름: 3D 위치 }. 없는 관절은 기본 자세
    fun fit(target: Map<String, DoubleArray>): Array<Xf> {
        fun has(vararg k: String) = k.all { it in target }
        fun t(k: String) = target.getValue(k)
        fun at(g: Array<Xf>, n: String) = g[rig.idx.getValue(n)].t
        if (has("l_hip", "r_hip", "neck")) {
            val g = g()
            val cur = basis(sub(at(g, "l_upleg"), at(g, "r_upleg")), sub(at(g, "c_neck"), mid(at(g, "l_upleg"), at(g, "r_upleg"))))
            val want = basis(sub(t("l_hip"), t("r_hip")), sub(t("neck"), mid(t("l_hip"), t("r_hip"))))
            rotateWorld("root", mm(want, tr(cur)), g)
        }
        val spine = listOf("c_spine0", "c_spine1", "c_spine2", "c_spine3")
        if (has("l_sho", "r_sho", "neck", "l_hip", "r_hip")) spine.forEachIndexed { k, bone ->
            val g = g()
            val cur = basis(sub(at(g, "l_uparm"), at(g, "r_uparm")), sub(at(g, "c_neck"), at(g, "c_spine1")))
            val want = basis(sub(t("l_sho"), t("r_sho")), sub(t("neck"), add(mul(mid(t("l_hip"), t("r_hip")), 0.75), mul(t("neck"), 0.25))))
            rotateWorld(bone, fracRot(mm(want, tr(cur)), 1.0 / (4 - k)), g)
        }
        if (has("l_hip", "r_hip")) {
            val g = g()
            root = add(root, sub(mid(t("l_hip"), t("r_hip")), mid(at(g, "l_upleg"), at(g, "r_upleg"))))
        }
        // 목과 어깨가 목표에 닿도록 척추를 조금씩 돌린다
        if (has("l_sho", "r_sho", "neck", "l_hip", "r_hip")) for (it in 0 until 12) for (bone in spine) {
            val g = g()
            val pivot = at(g, bone)
            val m = DoubleArray(9)
            for ((b, k) in listOf("c_neck" to "neck", "l_uparm" to "l_sho", "r_uparm" to "r_sho")) {
                val p = sub(at(g, b), pivot)
                val q = sub(t(k), pivot)
                for (r in 0 until 3) for (c in 0 until 3) m[r * 3 + c] += q[r] * p[c]
            }
            rotateWorld(bone, fracRot(nearestRot(m), 0.5), g)
        }
        // 머리: 좌우는 귀(없으면 눈), 앞은 코
        val lat = listOf("l_ear" to "r_ear", "l_eye" to "r_eye").firstOrNull { has(it.first, it.second) }
        if (lat != null && has("nose", "neck")) {
            val ka = KP.indexOf(lat.first)
            val kb = KP.indexOf(lat.second)
            val wantX = sub(t(lat.first), t(lat.second))
            val want = basis(wantX, cross(sub(t("nose"), mid(t(lat.first), t(lat.second))), wantX))
            fun turn(): DoubleArray {
                val g = g()
                val kp = rig.keypoints(g, rig.skin(g))
                val x = sub(kp[ka]!!, kp[kb]!!)
                return mm(want, tr(basis(x, cross(sub(kp[0]!!, mid(kp[ka]!!, kp[kb]!!)), x))))
            }
            rotateWorld("c_neck", fracRot(turn(), 0.5))
            rotateWorld("c_head", turn())
        }
        val limbs = listOf(listOf("uparm", "lowarm", "wrist", "sho", "elb", "wri"), listOf("upleg", "lowleg", "foot", "hip", "knee", "ank"))
        for (s in listOf("l_", "r_")) for (limb in limbs) {
            val (up, lo, end) = limb
            val a = s + limb[3]
            val b = s + limb[4]
            val c = s + limb[5]
            val upper = s + up
            val lower = s + lo
            val tip = s + end
            if (!has(a, b)) continue
            val u = sub(t(b), t(a))
            aim(upper, lower, u)
            if (!has(c)) continue
            val f = sub(t(c), t(b))
            val hw = cross(u, f)
            if (norm(hw) > 1e-3 * norm(u) * norm(f) * 50) {
                val g = g()
                val h = mv(g[rig.idx.getValue(upper)].m, hinge.getValue(upper))
                val un = unit(u)
                val ch = sub(h, mul(un, dot(h, un)))
                val wh = sub(hw, mul(un, dot(hw, un)))
                if (norm(ch) > 1e-6 && norm(wh) > 1e-6) rotateWorld(upper, axisAngle(un, atan2(dot(cross(ch, wh), un), dot(ch, wh))), g)
            }
            aim(lower, tip, f)
        }
        return g()
    }

    fun rotations(): Map<String, DoubleArray> {
        val out = LinkedHashMap<String, DoubleArray>()
        pose.forEachIndexed { i, m -> if (m !== I3) out[rig.names[i]] = matQuat(m) }
        return out
    }
}

// ── 2D 관절 → 3D 목표 (카메라 기준: x 오른쪽, y 위, z 카메라 쪽) ──
private val PAIRS = listOf(
    "sho" to listOf(1 to 5, 1 to 2), "uarm" to listOf(5 to 6, 2 to 3), "farm" to listOf(6 to 7, 3 to 4),
    "torso" to listOf(1 to 11, 1 to 8), "thigh" to listOf(11 to 12, 8 to 9), "shin" to listOf(12 to 13, 9 to 10),
)

/** 2D 관절로 3D 자세를 세우지 못한 까닭 */
class PoseLiftException(val reason: Reason) : Exception(reason.text) {
    enum class Reason(val text: String) {
        NO_NECK("목 관절이 없습니다"),
        NO_LIMBS("목에 이어진 팔다리가 하나도 없습니다"),
        NO_PERSON("사람을 찾지 못했습니다"),
    }
}

private class Lifted(val target: Map<String, DoubleArray>, val scale: Double)
private class Pick(val pen: Double, val pb: DoubleArray, val pc: DoubleArray?)

// kp0: 관절 18개의 [x, y] 화소 좌표 또는 null
private fun lift(kp0: Keypoints, rig: Rig, tolerance: Double): Lifted {
    val kp: Keypoints = Array(18) { i -> kp0.getOrNull(i)?.let { doubleArrayOf(it[0], it[1]) } }
    val rest = rig.rest
    fun ok(i: Int) = kp[i] != null
    fun ok(a: Int, b: Int) = ok(a) && ok(b)
    fun ok(a: Int, b: Int, c: Int) = ok(a) && ok(b) && ok(c)
    fun at(i: Int) = kp[i]!!
    fun r(i: Int) = rest[i]!!
    fun len(a: Int, b: Int) = norm(sub(r(a), r(b)))
    fun d2(a: Int, b: Int) = hyp(at(a)[0] - at(b)[0], at(a)[1] - at(b)[1])
    if (!ok(1)) throw PoseLiftException(PoseLiftException.Reason.NO_NECK)
    val synthHips = !ok(8) && !ok(11)
    val ratios = HashMap<String, Double>()
    for ((t, pairs) in PAIRS) {
        val found = pairs.filter { ok(it.first, it.second) }.map { d2(it.first, it.second) / len(it.first, it.second) }
        if (found.isNotEmpty()) ratios[t] = found.max()
    }
    val rs = ratios.values.sorted()
    if (rs.isEmpty()) throw PoseLiftException(PoseLiftException.Reason.NO_LIMBS)
    // 그린 비율이 몸과 다를 때가 많아 가운데값을 배율로 쓴다
    val sg = (rs[(rs.size - 1) shr 1] + rs[rs.size shr 1]) / 2
    if (synthHips) {
        // 상반신 그림: 골반을 목 아래에 놓는다
        var down = doubleArrayOf(0.0, 1.0)
        var lat = doubleArrayOf(1.0, 0.0)
        if (ok(2, 5)) {
            val vx = at(5)[0] - at(2)[0]
            val vy = at(5)[1] - at(2)[1]
            val n = hyp(vx, vy)
            lat = doubleArrayOf(vx / n, vy / n)
            down = doubleArrayOf(-lat[1], lat[0])
            if (down[1] < 0) down = doubleArrayOf(-down[0], -down[1])
        }
        val m = len(1, 11) * sg * 0.98
        for ((k, s) in listOf(11 to 1.0, 8 to -1.0)) kp[k] = DoubleArray(2) { c -> at(1)[c] + down[c] * m + s * lat[c] * abs(r(k)[0]) * sg }
    }
    fun eff(t: String) = ratios[t]?.let { max(it, tolerance * sg) } ?: sg
    fun dz(a: Int, b: Int, t: String): Double {
        val full = eff(t) * len(a, b)
        val seen = d2(a, b)
        return sqrt(max(0.0, full * full - seen * seen)) / eff(t)
    }
    var p3 = arrayOfNulls<DoubleArray>(18)
    fun x(k: Int) = v3(at(k)[0] / sg, -at(k)[1] / sg, 0.0)
    p3[1] = x(1)
    // 몸의 왼쪽 어깨가 그림 오른쪽이면 카메라를 본다
    var facing = 1.0
    if (ok(2, 5)) facing = if (at(5)[0] > at(2)[0]) 1.0 else -1.0
    else if (ok(8, 11)) facing = if (at(11)[0] > at(8)[0]) 1.0 else -1.0
    var yaw = 0.0
    for ((a, b) in listOf(17 to 16, 15 to 14)) if (ok(0, a, b)) {
        yaw = sign(at(0)[0] - (at(a)[0] + at(b)[0]) / 2)
        break
    }
    if (yaw == 0.0 && ok(0) && ok(16) != ok(17)) yaw = if (ok(16)) 1.0 else -1.0
    val latZ = -(if (yaw == 0.0) 1.0 else yaw) * facing
    for (b in listOf(5, 2)) if (ok(1, b)) {
        p3[b] = x(b).also { it[2] = (if (b == 5) 1 else -1) * latZ * dz(1, b, "sho") }
    }
    for (k in listOf(11, 8)) if (ok(k)) p3[k] = x(k)
    // 골반 깊이: 목이 골반보다 앞에 오는 쪽
    var bestLean = 0.0
    var best: Array<DoubleArray?>? = null
    for (sgn in listOf(1.0, -1.0)) {
        val q = Array(18) { p3[it]?.copyOf() }
        for (k in listOf(11, 8)) if (ok(k)) q[k]!![2] = p3[1]!![2] + sgn * dz(1, k, "torso")
        if (ok(8, 11)) {
            val mz = (q[8]!![2] + q[11]!![2]) / 2
            val wide = eff("torso") * 2 * abs(r(11)[0])
            val seen = d2(8, 11)
            val hz = (0.5 * sqrt(max(0.0, wide * wide - seen * seen))) / sg
            q[11]!![2] = mz + latZ * hz
            q[8]!![2] = mz - latZ * hz
        }
        val mh = if (ok(8, 11)) mid(q[8]!!, q[11]!!) else q[if (ok(11)) 11 else 8]!!
        val up = sub(q[1]!!, mh)
        val f = cross(if (ok(2, 5)) sub(q[5]!!, q[2]!!) else sub(q[11] ?: mh, q[8] ?: mh), up)
        val lean = dot(up, mul(f, 1 / (norm(f) + 1e-12)))
        if (best == null || lean > bestLean + 1e-9) {
            best = q
            bestLean = lean
        }
    }
    p3 = best!!
    val mh = if (ok(8, 11)) mid(p3[8]!!, p3[11]!!) else p3[if (ok(11)) 11 else 8]!!
    val up = unit(sub(p3[1]!!, mh))
    var latv = if (ok(2, 5)) sub(p3[5]!!, p3[2]!!) else if (ok(8, 11)) sub(p3[11]!!, p3[8]!!) else v3(facing, 0.0, 0.0)
    latv = unit(sub(latv, mul(up, dot(latv, up))))
    val fwd = cross(latv, up)
    // 팔다리: 깊이의 앞뒤 네 가지 중 가장 그럴듯한 것
    val chains = listOf(listOf(5, 6, 7), listOf(2, 3, 4), listOf(11, 12, 13), listOf(8, 9, 10))
    chains.forEachIndexed { index, (a, b, c) ->
        val arm = index < 2
        val tu = if (arm) "uarm" else "thigh"
        val tl = if (arm) "farm" else "shin"
        if (!ok(a, b)) return@forEachIndexed
        var pick: Pick? = null
        for (s1 in listOf(1.0, -1.0)) for (s2 in if (ok(c)) listOf(1.0, -1.0) else listOf(1.0)) {
            val pb = x(b)
            pb[2] = p3[a]!![2] + s1 * dz(a, b, tu)
            val u = sub(pb, p3[a]!!)
            if (norm(u) < 1e-9) continue
            val un = unit(u)
            var pen = 0.0
            var pc: DoubleArray? = null
            if (ok(c)) {
                val end = x(c)
                end[2] = pb[2] + s2 * dz(b, c, tl)
                pc = end
                val f = sub(end, pb)
                val h = cross(un, mul(f, 1 / (norm(f) + 1e-12)))
                val nat = cross(un, if (arm) fwd else mul(fwd, -1.0))
                if (norm(h) > 0.15 && norm(nat) > 0.15) pen += max(0.0, -0.2 - dot(unit(h), unit(nat))) * 2
            }
            pen += max(0.0, (if (arm) -0.5 else -0.4) - dot(un, fwd)) * 3 - 0.05 * dot(un, fwd)
            if (pick == null || pen < pick.pen) pick = Pick(pen, pb, pc)
        }
        pick?.let {
            p3[b] = it.pb
            if (it.pc != null) p3[c] = it.pc
        }
    }
    // 머리: 좌우 돌림은 코와 귀(눈) 가운데의 차이, 끄덕임은 코 높이, 기울임은 귀(눈) 선
    for ((ri, li) in listOf(16 to 17, 14 to 15)) {
        if (!ok(0, ri, li)) continue
        val half = abs(r(li)[0] - r(ri)[0]) / 2
        val nose = sub(r(0), mid(r(ri), r(li)))
        val w = d2(li, ri) / 2
        val p = if (facing > 0) li else ri
        val q = if (facing > 0) ri else li
        val roll = atan2(-(at(p)[1] - at(q)[1]), at(p)[0] - at(q)[0])
        val cr = cos(-roll)
        val sr = sin(-roll)
        val ox = at(0)[0] - (at(li)[0] + at(ri)[0]) / 2
        val oy = at(0)[1] - (at(li)[1] + at(ri)[1]) / 2
        val yw = atan((((cr * ox + sr * oy) / max(w, 1e-6)) * half) / nose[2])
        val scale = w / (half * max(cos(yw), 0.2))
        val cv = -(-sr * ox + cr * oy) / scale
        val bb = nose[2] * cos(yw)
        val phi = atan2(bb, nose[1])
        val ac = acos(clamp(cv / hyp(nose[1], bb), -1.0, 1.0))
        val pitch = if (abs(ac - phi) < abs(-ac - phi)) ac - phi else -ac - phi
        val rot = mm(mm(axisAngle(v3(0.0, 0.0, 1.0), roll), axisAngle(v3(0.0, 1.0, 0.0), yw)), axisAngle(v3(1.0, 0.0, 0.0), pitch))
        val base = mv(rot, sub(r(0), r(1)))[2]
        for (k in listOf(0, 14, 15, 16, 17)) {
            val v = mv(rot, sub(r(k), r(0)))
            p3[k] = add(x(0), v).also { it[2] = p3[1]!![2] + base + v[2] }
        }
        break
    }
    val target = LinkedHashMap<String, DoubleArray>()
    p3.forEachIndexed { k, point -> if (point != null) target[KP[k]] = point }
    return Lifted(target, sg)
}

object PoseLift {
    // 2D 관절(사람마다 18개) → 장면. 카메라는 원점에서 -z를 본다. 그린 자리에 그대로 겹치게
    fun scene(people: List<Keypoints>, w: Int, h: Int, rigs: PoseRigs, body: String = "female"): PoseScene {
        val fov = 36.0
        val tolerance = 0.8
        val f = h / 2.0 / tan((fov * PI) / 360)
        val rig = rigs.rig(body)
        val out = ArrayList<PosePerson>()
        val errors = ArrayList<PoseLiftException>()
        var depth = 0.0
        var floorY = Double.POSITIVE_INFINITY
        for (kp in people) {
            val l = try {
                lift(kp, rig, tolerance)
            } catch (e: PoseLiftException) {
                errors.add(e)
                continue
            }
            val s = l.scale
            val d = f / s
            val target = LinkedHashMap<String, DoubleArray>()
            for ((k, p) in l.target) target[k] = v3(((p[0] - w / 2.0 / s) * (d - p[2])) / d, ((p[1] + h / 2.0 / s) * (d - p[2])) / d, -d + p[2])
            val poser = Poser(rig)
            val g = poser.fit(target)
            out.add(PosePerson(rig.body, poser.rotations(), poser.root, false))
            depth += -g[rig.idx.getValue("root")].t[2]
            floorY = min(floorY, min(g[rig.idx.getValue("l_foot")].t[1], g[rig.idx.getValue("r_foot")].t[1]) - rig.bind[rig.idx.getValue("l_foot")].t[1])
        }
        if (out.isEmpty()) throw errors.firstOrNull() ?: PoseLiftException(PoseLiftException.Reason.NO_PERSON)
        val camera = PoseCamera(DoubleArray(3), v3(0.0, 0.0, -max(0.5, depth / out.size)), fov)
        return PoseScene(w, h, camera, out, camera, floorY)
    }
}

// ── OpenPose 그림 ──
private class Blob(val size: Int, val x: Double, val y: Double)

private val PARENT = intArrayOf(1, -1, 1, 2, 3, 1, 5, 6, 1, 8, 9, 1, 11, 12, 0, 0, 14, 15) // 관절마다의 부모, 목은 없음
private val ORDER = intArrayOf(2, 5, 8, 11, 0, 3, 6, 9, 12, 14, 15, 4, 7, 10, 13, 16, 17)

object OpenPose {
    private val standard = IntArray(18) { PoseSkeleton.COLORS[it] and 0xffffff }
    // AlekPet 노드의 색 순서
    private val alekpet = intArrayOf(0x0000ff, 0xff0000, 0xffaa00, 0xffff00, 0xff5500) + standard.copyOfRange(4, 12) + standard.copyOfRange(13, 18)

    // 같은 색(허용 오차 안)으로 이어진 덩어리들
    private fun blobs(argb: IntArray, w: Int, h: Int, color: Int, tol: Int, minPx: Int, m: BooleanArray, stack: IntArray): List<Blob> {
        val r = color shr 16 and 0xff
        val g = color shr 8 and 0xff
        val b = color and 0xff
        var any = false
        for (i in 0 until w * h) {
            val c = argb[i]
            m[i] = abs((c shr 16 and 0xff) - r) <= tol && abs((c shr 8 and 0xff) - g) <= tol && abs((c and 0xff) - b) <= tol
            if (m[i]) any = true
        }
        val out = ArrayList<Blob>()
        if (!any) return out
        for (i in 0 until w * h) {
            if (!m[i]) continue
            var top = 0
            stack[top++] = i
            var n = 0
            var sx = 0.0
            var sy = 0.0
            m[i] = false
            fun push(p: Int) {
                if (m[p]) {
                    m[p] = false
                    stack[top++] = p
                }
            }
            while (top > 0) {
                val p = stack[--top]
                val x = p % w
                val y = p / w
                n++
                sx += x
                sy += y
                if (x > 0) push(p - 1)
                if (x < w - 1) push(p + 1)
                if (y > 0) push(p - w)
                if (y < h - 1) push(p + w)
            }
            if (n >= minPx) out.add(Blob(n, sx / n + 0.5, sy / n + 0.5))
        }
        return out
    }

    private class Pair3(val d: Double, val person: Int, val blob: Int)

    // 덩어리 → 사람: 목 하나에 한 사람, 나머지 관절은 가장 가까운 부모 관절에
    private fun group(comps: List<List<Blob>>): List<Keypoints> {
        val people = comps[1]
            .sortedWith { a, b -> if (a.size != b.size) b.size - a.size else if (a.x != b.x) b.x.compareTo(a.x) else b.y.compareTo(a.y) }
            .map { blob -> arrayOfNulls<DoubleArray>(18).also { it[1] = doubleArrayOf(blob.x, blob.y) } }
        for (k in ORDER) {
            val pairs = ArrayList<Pair3>()
            people.forEachIndexed { j, p ->
                val par = p[PARENT[k]]
                if (par != null) comps[k].forEachIndexed { c, blob -> pairs.add(Pair3(hyp(blob.x - par[0], blob.y - par[1]), j, c)) }
            }
            pairs.sortWith { a, b -> if (a.d != b.d) a.d.compareTo(b.d) else if (a.person != b.person) a.person - b.person else a.blob - b.blob }
            val usedPeople = HashSet<Int>()
            val usedBlobs = HashSet<Int>()
            for (pair in pairs) {
                if (pair.person in usedPeople || pair.blob in usedBlobs) continue
                people[pair.person][k] = doubleArrayOf(comps[k][pair.blob].x, comps[k][pair.blob].y)
                usedPeople.add(pair.person)
                usedBlobs.add(pair.blob)
            }
        }
        return people.sortedBy { it[1]!![0] }
    }

    // OpenPose 색 그림(검은 바탕) → 사람마다의 관절 18개. 표준 색 순서와 AlekPet 노드의 순서 가운데 맞는 쪽. 알파는 보지 않는다
    fun decode(argb: IntArray, w: Int, h: Int): List<Keypoints> {
        val tol = 12
        val minPx = 4
        val mask = BooleanArray(w * h)
        val stack = IntArray(w * h)
        var bestScore = 0
        var best: List<Keypoints>? = null
        for (pal in listOf(standard, alekpet)) {
            val comps = pal.map { blobs(argb, w, h, it, tol, minPx, mask, stack) }
            val people = group(comps)
            var score = comps.count { it.isNotEmpty() }
            val p = people.firstOrNull()
            val neck = p?.get(1)
            val rs = p?.get(2)
            val ls = p?.get(5)
            if (neck != null && rs != null && ls != null) {
                val off = hyp(neck[0] - (rs[0] + ls[0]) / 2, neck[1] - (rs[1] + ls[1]) / 2)
                score += if (off < 0.5 * hyp(rs[0] - ls[0], rs[1] - ls[1]) + 1) 2 else -2
            }
            if (best == null || score > bestScore) {
                best = people
                bestScore = score
            }
        }
        return best!!
    }

    // 사람마다의 관절([x, y] 또는 null) → OpenPose 그림(ARGB). 계단 없이 매끈하게 하지 않는다. 관절 색을 그대로 읽을 수 있게
    fun draw(people: List<Keypoints>, w: Int, h: Int): IntArray {
        val stick = 4.0
        val radius = 4.0
        val out = IntArray(w * h) { 0xff shl 24 }
        fun paint(x0: Double, x1: Double, y0: Double, y1: Double, color: Int, inside: (Double, Double) -> Boolean) {
            val left = max(floor(x0).toInt(), 0)
            val top = max(floor(y0).toInt(), 0)
            val right = min(ceil(x1).toInt() + 1, w)
            val bottom = min(ceil(y1).toInt() + 1, h)
            for (y in top until bottom) for (x in left until right) if (inside(x + 0.5, y + 0.5)) out[y * w + x] = color
        }
        for (kp in people) PoseSkeleton.LIMBS.forEachIndexed { li, limb ->
            val a = kp.getOrNull(limb[0]) ?: return@forEachIndexed
            val b = kp.getOrNull(limb[1]) ?: return@forEachIndexed
            val (xa, ya) = a
            val (xb, yb) = b
            val mx = (xa + xb) / 2
            val my = (ya + yb) / 2
            val half = max(hyp(xb - xa, yb - ya) / 2, 1e-6)
            val c = (xb - xa) / (2 * half)
            val s = (yb - ya) / (2 * half)
            val r = half + stick
            val full = PoseSkeleton.COLORS[li]
            fun dim(shift: Int) = ((full shr shift and 0xff) * 0.6).toInt() shl shift
            paint(mx - r, mx + r, my - r, my + r, (0xff shl 24) or dim(16) or dim(8) or dim(0)) { x, y ->
                val along = ((x - mx) * c + (y - my) * s) / half
                val across = (-(x - mx) * s + (y - my) * c) / stick
                along * along + across * across <= 1
            }
        }
        for (kp in people) kp.forEachIndexed { k, p ->
            if (p != null) paint(p[0] - radius, p[0] + radius, p[1] - radius, p[1] + radius, PoseSkeleton.COLORS[k]) { x, y ->
                (x - p[0]) * (x - p[0]) + (y - p[1]) * (y - p[1]) <= radius * radius
            }
        }
        return out
    }
}

// ── 렌더링 ──
private fun toLinear(c: Double) = if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
private fun toSrgb(c: Double) = if (c <= 0.0031308) c * 12.92 else 1.055 * max(c, 1e-12).pow(1 / 2.4) - 0.055
private fun channels(rgb: Int) = v3((rgb shr 16 and 0xff) / 255.0, (rgb shr 8 and 0xff) / 255.0, (rgb and 0xff) / 255.0)
private fun byte(v: Double) = floor(v * 255 + 0.5).toInt()
private fun argb(r: Int, g: Int, b: Int) = (0xff shl 24) or (r shl 16) or (g shl 8) or b
// 끄는 동안의 빠른 길에서 쓰는 sRGB 표(선형 0..1을 16384칸으로)
private const val LUT = 16384
private val SRGB_LUT = IntArray(LUT + 1) { byte(clamp(toSrgb(it.toDouble() / LUT), 0.0, 1.0)) }

// 외곽선 색 = 몸 색의 보색(색상 반대, 명도 0.5, 채도 1)
private fun outlineColor(rgb: DoubleArray): DoubleArray {
    val mx = maxOf(rgb[0], rgb[1], rgb[2])
    val mn = minOf(rgb[0], rgb[1], rgb[2])
    val l = (mx + mn) / 2
    val d = mx - mn
    if (d == 0.0 || (if (l <= 0.5) d / (mx + mn) else d / (2 - mx - mn)) < 0.08) return if (l > 0.5) v3(1.0, 0.0, 0.8) else v3(0.0, 1.0, 1.0)
    val (r, g, b) = rgb
    val h = (if (r == mx) (g - b) / d else if (g == mx) 2 + (b - r) / d else 4 + (r - g) / d) / 6 + 0.5
    return doubleArrayOf(1.0 / 3, 0.0, -1.0 / 3).map { o ->
        val t = (((h + o) % 1) + 1) % 1
        if (t < 1.0 / 6) 6 * t else if (t < 1.0 / 2) 1.0 else if (t < 2.0 / 3) (2.0 / 3 - t) * 6 else 0.0
    }.toDoubleArray()
}

private const val Z_SCALE = 68719476736.0 // 2^36
private const val Z_MAX = 1099511627775.0 // 2^40 - 1

// 몸 하나를 그리는 데 쓰는 자리. 다시 쓴다
private class Mesh {
    var verts = DoubleArray(0)
    var xy = DoubleArray(0)
    var z = DoubleArray(0)
    var vn = DoubleArray(0)
    var hxy = DoubleArray(0)
    var palette = DoubleArray(0)
    var faces = IntArray(0)
    var front = 0.0
    var albedo = DoubleArray(3)
    var line = 0

    fun size(vertices: Int, bones: Int) {
        if (verts.size != vertices * 3) {
            verts = DoubleArray(vertices * 3)
            xy = DoubleArray(vertices * 2)
            z = DoubleArray(vertices)
            vn = DoubleArray(vertices * 3)
            hxy = DoubleArray(vertices * 2)
        }
        if (palette.size != bones * 12) palette = DoubleArray(bones * 12)
    }
}

private class Canvas3 {
    var zbuf = DoubleArray(0)
    var who = IntArray(0) // 몸 번호 × 2 + (외곽선 1)
    var face = IntArray(0)
    val meshes = ArrayList<Mesh>()

    fun clear(pixels: Int) {
        if (zbuf.size < pixels) {
            zbuf = DoubleArray(pixels)
            who = IntArray(pixels)
            face = IntArray(pixels)
        }
        zbuf.fill(-1.0, 0, pixels)
        who.fill(-1, 0, pixels)
    }

    // use: 그릴 면을 고른다(0 = 모두, 1 = 뒷면만, 2 = 앞면만). frontSign은 앞면의 화면 넓이 부호
    fun raster(xy: DoubleArray, z: DoubleArray, faces: IntArray, use: Int, frontSign: Double, id: Int, w: Int, h: Int) {
        for (t in 0 until faces.size / 3) {
            val a = faces[t * 3]
            val b = faces[t * 3 + 1]
            val c = faces[t * 3 + 2]
            if (!(z[a] > 0 && z[b] > 0 && z[c] > 0)) continue
            val ax = xy[a * 2]
            val ay = xy[a * 2 + 1]
            val bx = xy[b * 2]
            val by = xy[b * 2 + 1]
            val cx = xy[c * 2]
            val cy = xy[c * 2 + 1]
            val area = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)
            if (!(abs(area) > 1e-12)) continue
            if (use == 1 && sign(area) == frontSign) continue
            if (use == 2 && sign(area) == -frontSign && frontSign != 0.0) continue
            val x0 = max(0, floor(minOf(ax, bx, cx)).toInt())
            val x1 = min(w - 1, ceil(maxOf(ax, bx, cx)).toInt())
            val y0 = max(0, floor(minOf(ay, by, cy)).toInt())
            val y1 = min(h - 1, ceil(maxOf(ay, by, cy)).toInt())
            val ia = 1 / z[a]
            val ib = 1 / z[b]
            val ic = 1 / z[c]
            for (y in y0..y1) for (x in x0..x1) {
                val px = x + 0.5
                val py = y + 0.5
                val w0 = ((bx - px) * (cy - py) - (by - py) * (cx - px)) / area
                val w1 = ((cx - px) * (ay - py) - (cy - py) * (ax - px)) / area
                val w2 = 1 - w0 - w1
                if (w0 < 0 || w1 < 0 || w2 < 0) continue
                val key = clamp(floor((w0 * ia + w1 * ib + w2 * ic) * Z_SCALE), 0.0, Z_MAX)
                val i = y * w + x
                if (key < zbuf[i]) continue
                zbuf[i] = key
                who[i] = id
                face[i] = t
            }
        }
    }
}

object PoseRender {
    private val spare = AtomicReference<Canvas3?>()

    /** 조건 그림(ARGB). 세로 화각이 기준이라 w·h의 비율이 장면과 달라도 세로 구도는 같다 */
    fun render(scene: PoseScene, w: Int, h: Int, rigs: PoseRigs, outline: Int = 4): IntArray = draw(scene, w, h, rigs, outline, false)

    /** 편집 화면에서 끄는 동안 쓰는 빠른 길: 외곽선이 없고 뒷면을 그리지 않으며 sRGB는 표로 바꾼다 */
    fun preview(scene: PoseScene, w: Int, h: Int, rigs: PoseRigs): IntArray = draw(scene, w, h, rigs, 0, true)

    private fun draw(scene: PoseScene, w: Int, h: Int, rigs: PoseRigs, outline: Int, fast: Boolean): IntArray {
        val canvas = spare.getAndSet(null) ?: Canvas3()
        try {
            val cam = scene.camera
            val fwd = unit(sub(cam.target, cam.pos))
            val right = unit(cross(fwd, v3(0.0, 1.0, 0.0)))
            val up = cross(right, fwd)
            val f = h / 2.0 / tan((cam.fov * PI) / 360)
            canvas.clear(w * h)
            while (canvas.meshes.size < scene.people.size) canvas.meshes.add(Mesh())
            val count = scene.people.size
            for (i in 0 until count) {
                val person = scene.people[i]
                val rig = rigs.rig(person.body)
                val pose = rig.restPose()
                for ((name, q) in person.rotations) {
                    val bone = rig.idx[name]
                    if (bone != null && q.size == 4 && length4(q) > 1e-9) pose[bone] = quatPose(q)
                }
                val mesh = canvas.meshes[i]
                mesh.size(rig.vertexCount, rig.n)
                rig.skin(rig.globals(pose, person.root), mesh.verts, mesh.palette)
                mesh.faces = rig.faces
                project(mesh, cam.pos, fwd, right, up, f, w, h, outline)
                val rgb = channels(BODY_RGB[i % BODY_RGB.size])
                mesh.albedo = DoubleArray(3) { toLinear(rgb[it]) }
                val line = outlineColor(rgb)
                mesh.line = argb(byte(line[0]), byte(line[1]), byte(line[2]))
            }
            var total = 0.0
            for (i in 0 until count) total += canvas.meshes[i].front
            val frontSign = sign(total)
            for (i in 0 until count) canvas.meshes[i].let { canvas.raster(it.xy, it.z, it.faces, if (fast) 2 else 0, frontSign, i * 2, w, h) }
            // 외곽선: 법선 쪽으로 outline화소 밀어낸 몸의 뒷면만 그린다
            if (outline > 0) for (i in 0 until count) canvas.meshes[i].let { canvas.raster(it.hxy, it.z, it.faces, 1, frontSign, i * 2 + 1, w, h) }
            return shade(canvas, cam.pos, w, h, fast)
        } finally {
            spare.set(canvas)
        }
    }

    private fun project(mesh: Mesh, eye: DoubleArray, fwd: DoubleArray, right: DoubleArray, up: DoubleArray, f: Double, w: Int, h: Int, outline: Int) {
        val verts = mesh.verts
        val xy = mesh.xy
        val z = mesh.z
        val vn = mesh.vn
        val faces = mesh.faces
        val n = verts.size / 3
        for (v in 0 until n) {
            val rx = verts[v * 3] - eye[0]
            val ry = verts[v * 3 + 1] - eye[1]
            val rz = verts[v * 3 + 2] - eye[2]
            z[v] = rx * fwd[0] + ry * fwd[1] + rz * fwd[2]
            xy[v * 2] = w / 2.0 + (f * (rx * right[0] + ry * right[1] + rz * right[2])) / z[v]
            xy[v * 2 + 1] = h / 2.0 - (f * (rx * up[0] + ry * up[1] + rz * up[2])) / z[v]
        }
        vn.fill(0.0)
        var front = 0.0
        for (t in 0 until faces.size / 3) {
            val a = faces[t * 3]
            val b = faces[t * 3 + 1]
            val c = faces[t * 3 + 2]
            val ux = verts[b * 3] - verts[a * 3]
            val uy = verts[b * 3 + 1] - verts[a * 3 + 1]
            val uz = verts[b * 3 + 2] - verts[a * 3 + 2]
            val wx = verts[c * 3] - verts[a * 3]
            val wy = verts[c * 3 + 1] - verts[a * 3 + 1]
            val wz = verts[c * 3 + 2] - verts[a * 3 + 2]
            val nx = uy * wz - uz * wy
            val ny = uz * wx - ux * wz
            val nz = ux * wy - uy * wx
            vn[a * 3] += nx; vn[a * 3 + 1] += ny; vn[a * 3 + 2] += nz
            vn[b * 3] += nx; vn[b * 3 + 1] += ny; vn[b * 3 + 2] += nz
            vn[c * 3] += nx; vn[c * 3 + 1] += ny; vn[c * 3 + 2] += nz
            if (nx * fwd[0] + ny * fwd[1] + nz * fwd[2] < 0) front += (xy[b * 2] - xy[a * 2]) * (xy[c * 2 + 1] - xy[a * 2 + 1]) - (xy[b * 2 + 1] - xy[a * 2 + 1]) * (xy[c * 2] - xy[a * 2])
        }
        mesh.front = front
        val hxy = mesh.hxy
        for (v in 0 until n) {
            val l = max(sqrt(vn[v * 3] * vn[v * 3] + vn[v * 3 + 1] * vn[v * 3 + 1] + vn[v * 3 + 2] * vn[v * 3 + 2]), 1e-12)
            val x = vn[v * 3] / l
            val y = vn[v * 3 + 1] / l
            val s = vn[v * 3 + 2] / l
            vn[v * 3] = x
            vn[v * 3 + 1] = y
            vn[v * 3 + 2] = s
            if (outline <= 0) continue
            val px = x * right[0] + y * right[1] + s * right[2]
            val py = -(x * up[0] + y * up[1] + s * up[2])
            val pl = max(sqrt(px * px + py * py), 1e-9)
            hxy[v * 2] = xy[v * 2] + (px / pl) * outline
            hxy[v * 2 + 1] = xy[v * 2 + 1] + (py / pl) * outline
        }
    }

    // 음영: 반구광 + 주광, GGX 반사(거칠기 0.38), ACES 톤매핑. three.js의 MeshStandardMaterial에 가깝게
    private fun shade(canvas: Canvas3, eye: DoubleArray, w: Int, h: Int, fast: Boolean): IntArray {
        val out = IntArray(w * h)
        val light = unit(v3(-2.0, 3.05, 3.0))
        val skyRgb = channels(0xc9dcff)
        val groundRgb = channels(0x253044)
        val sky = DoubleArray(3) { toLinear(skyRgb[it]) }
        val ground = DoubleArray(3) { toLinear(groundRgb[it]) }
        val a2 = 0.38.pow(4)
        val k = 0.38.pow(2) / 2
        for (i in 0 until w * h) {
            val id = canvas.who[i]
            if (id < 0) {
                out[i] = 0xff shl 24
                continue
            }
            val b = canvas.meshes[id shr 1]
            if (id and 1 == 1) {
                out[i] = b.line
                continue
            }
            val t = canvas.face[i] * 3
            val v0 = b.faces[t]
            val v1 = b.faces[t + 1]
            val v2 = b.faces[t + 2]
            val xy = b.xy
            val p0 = xy[v0 * 2]
            val p1 = xy[v0 * 2 + 1]
            val q0 = xy[v1 * 2]
            val q1 = xy[v1 * 2 + 1]
            val r0 = xy[v2 * 2]
            val r1 = xy[v2 * 2 + 1]
            val px = (i % w) + 0.5
            val py = (i / w) + 0.5
            val area = (q0 - p0) * (r1 - p1) - (q1 - p1) * (r0 - p0)
            val b0 = ((q0 - px) * (r1 - py) - (q1 - py) * (r0 - px)) / area
            val b1 = ((r0 - px) * (p1 - py) - (r1 - py) * (p0 - px)) / area
            val g0 = b0 / b.z[v0]
            val g1 = b1 / b.z[v1]
            val g2 = (1 - b0 - b1) / b.z[v2]
            val ws = g0 + g1 + g2
            val vn = b.vn
            val vs = b.verts
            var nx = vn[v0 * 3] * g0 / ws + vn[v1 * 3] * g1 / ws + vn[v2 * 3] * g2 / ws
            var ny = vn[v0 * 3 + 1] * g0 / ws + vn[v1 * 3 + 1] * g1 / ws + vn[v2 * 3 + 1] * g2 / ws
            var nz = vn[v0 * 3 + 2] * g0 / ws + vn[v1 * 3 + 2] * g1 / ws + vn[v2 * 3 + 2] * g2 / ws
            val nl = 1 / sqrt(nx * nx + ny * ny + nz * nz)
            nx *= nl
            ny *= nl
            nz *= nl
            var ex = eye[0] - (vs[v0 * 3] * g0 / ws + vs[v1 * 3] * g1 / ws + vs[v2 * 3] * g2 / ws)
            var ey = eye[1] - (vs[v0 * 3 + 1] * g0 / ws + vs[v1 * 3 + 1] * g1 / ws + vs[v2 * 3 + 1] * g2 / ws)
            var ez = eye[2] - (vs[v0 * 3 + 2] * g0 / ws + vs[v1 * 3 + 2] * g1 / ws + vs[v2 * 3 + 2] * g2 / ws)
            val el = 1 / sqrt(ex * ex + ey * ey + ez * ez)
            ex *= el
            ey *= el
            ez *= el
            if (nx * ex + ny * ey + nz * ez < 0) {
                nx = -nx
                ny = -ny
                nz = -nz
            }
            val ndl = max(nx * light[0] + ny * light[1] + nz * light[2], 0.0)
            var hx = light[0] + ex
            var hy = light[1] + ey
            var hz = light[2] + ez
            val hl = 1 / sqrt(hx * hx + hy * hy + hz * hz)
            hx *= hl
            hy *= hl
            hz *= hl
            val ndh = max(nx * hx + ny * hy + nz * hz, 0.0)
            val ndv = max(nx * ex + ny * ey + nz * ez, 1e-4)
            val den = ndh * ndh * (a2 - 1) + 1
            val d = a2 / (PI * (den * den))
            val g = (ndl / (ndl * (1 - k) + k)) * (ndv / (ndv * (1 - k) + k))
            val spec = ((d * g * 0.04) / (4 * max(ndl, 1e-4) * ndv)) * 3.2 * ndl
            val hemi = 0.5 * ny + 0.5
            val al = b.albedo
            val c0 = ((al[0] / PI) * (1.7 * (ground[0] + (sky[0] - ground[0]) * hemi) + 3.2 * ndl) + spec) / 0.6
            val c1 = ((al[1] / PI) * (1.7 * (ground[1] + (sky[1] - ground[1]) * hemi) + 3.2 * ndl) + spec) / 0.6
            val c2 = ((al[2] / PI) * (1.7 * (ground[2] + (sky[2] - ground[2]) * hemi) + 3.2 * ndl) + spec) / 0.6
            val m0 = rrt(0.59719 * c0 + 0.35458 * c1 + 0.04823 * c2)
            val m1 = rrt(0.076 * c0 + 0.90834 * c1 + 0.01566 * c2)
            val m2 = rrt(0.0284 * c0 + 0.13383 * c1 + 0.83777 * c2)
            val t0 = clamp(1.60475 * m0 - 0.53108 * m1 - 0.07367 * m2, 0.0, 1.0)
            val t1 = clamp(-0.10208 * m0 + 1.10813 * m1 - 0.00605 * m2, 0.0, 1.0)
            val t2 = clamp(-0.00327 * m0 - 0.07276 * m1 + 1.07602 * m2, 0.0, 1.0)
            out[i] = if (fast) {
                argb(SRGB_LUT[(t0 * LUT).toInt()], SRGB_LUT[(t1 * LUT).toInt()], SRGB_LUT[(t2 * LUT).toInt()])
            } else {
                argb(byte(toSrgb(t0)), byte(toSrgb(t1)), byte(toSrgb(t2)))
            }
        }
        return out
    }

    private fun rrt(x: Double) = (x * (x + 0.0245786) - 0.000090537) / (x * (0.983729 * x + 0.432951) + 0.238081)
}
