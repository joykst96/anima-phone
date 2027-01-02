package app.anima.phone.ui

import android.util.Size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.anima.phone.backend.Keypoints
import app.anima.phone.backend.PoseBody
import app.anima.phone.backend.PoseCamera
import app.anima.phone.backend.PosePerson
import app.anima.phone.backend.PoseRigs
import app.anima.phone.backend.PoseScene
import app.anima.phone.backend.PoseSkeleton
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import org.json.JSONArray
import org.json.JSONObject

// 포즈 편집기의 상태. 화면은 PoseScreen.kt, 몸의 계산은 backend/Pose3d.kt에 있다.
// 2D는 웹 아니마(anima-webgpu-next)의 pose2d-editor.js, 3D는 pose3d-editor.js를 옮긴 것이고 둘 다 comfyui-kludge(MIT)에서 왔다.

private const val UNDO_LIMIT = 100

/** 2D 관절 하나. 좌표는 그림의 화소. 숨긴 관절([shown] = false)은 자리만 남고 3D로 바꿀 때 쓰지 않는다 */
data class Joint(val x: Double, val y: Double, val shown: Boolean = true)
/** OpenPose 순서의 관절 18개 */
typealias Figure = List<Joint?>
/** [person]번째 사람의 [joint]번 관절. joint = -1이면 뼈를 짚은 것이다 */
data class Spot(val person: Int, val joint: Int)

private class Box4(val x0: Double, val y0: Double, val x1: Double, val y1: Double) {
    fun gap(o: Box4) = hypot(maxOf(0.0, x0 - o.x1, o.x0 - x1), maxOf(0.0, y0 - o.y1, o.y0 - y1))
    fun overlap(o: Box4) = max(0.0, min(x1, o.x1) - max(x0, o.x0)) * max(0.0, min(y1, o.y1) - max(y0, o.y0))
    fun grown(by: Double) = Box4(x0 - by, y0 - by, x1 + by, y1 + by)
}
private fun Figure.box(): Box4? = filterNotNull().takeIf { it.isNotEmpty() }?.let { q -> Box4(q.minOf { it.x }, q.minOf { it.y }, q.maxOf { it.x }, q.maxOf { it.y }) }

/** 2D 관절 편집 */
class FlatPose(w: Int, h: Int, start: List<Figure>? = null) {
    var width by mutableIntStateOf(w)
        private set
    var height by mutableIntStateOf(h)
        private set
    private data class Saved(val people: List<Figure>, val selected: Int)

    var people by mutableStateOf(start ?: listOf(standing(width, height, "female")))
        private set
    /** 고른 사람. 없으면 -1 */
    var selected by mutableIntStateOf(if (people.isEmpty()) -1 else 0)
        private set
    /** 고른 관절들. 여럿이면 하나를 끌 때 함께 움직인다 */
    var picked by mutableStateOf(emptySet<Spot>())
        private set
    /** 방금 더한 사람이 놓일 빈 자리가 없었다 */
    var crowded by mutableStateOf(false)
        private set
    var body by mutableStateOf("female")
    private var past by mutableStateOf(emptyList<Saved>())
    private var future by mutableStateOf(emptyList<Saved>())
    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    private fun remember(now: List<Figure> = people) {
        crowded = false
        past = (past + Saved(now, selected)).takeLast(UNDO_LIMIT)
        future = emptyList()
    }
    /** 삭제할 사람. 여럿인데 고르지 않았으면 -1 */
    val target get() = if (selected >= 0) selected else if (people.size == 1) 0 else -1
    private fun select(i: Int) { selected = i; picked = emptySet() }
    private fun change(people: List<Figure>, select: Int = selected) {
        remember()
        this.people = people
        select(select)
    }
    fun undo() {
        val last = past.lastOrNull() ?: return
        future = future + Saved(people, selected)
        past = past.dropLast(1)
        restore(last)
    }
    fun redo() {
        val next = future.lastOrNull() ?: return
        past = past + Saved(people, selected)
        future = future.dropLast(1)
        restore(next)
    }
    private fun restore(s: Saved) {
        crowded = false
        people = s.people
        select(s.selected.coerceAtMost(people.size - 1))
    }

    /** 만들 그림의 크기가 바뀌면 가운데에 맞춰 옮긴다 */
    fun resize(w: Int, h: Int) {
        if (w == width && h == height) return
        val now = people
        val (w0, h0) = width to height
        width = w
        height = h
        people = fit(now, w0, h0)
        past = emptyList()
        future = emptyList()
    }
    private fun fit(people: List<Figure>, w0: Int, h0: Int): List<Figure> {
        val s = min(width.toDouble() / w0, height.toDouble() / h0)
        return people.map { p -> p.map { q -> q?.copy(x = (q.x - w0 / 2.0) * s + width / 2.0, y = (q.y - h0 / 2.0) * s + height / 2.0) } }
    }

    /** OpenPose 그림에서 읽은 사람들로 바꾼다. 좌표는 [w]×[h] 기준 */
    fun load(read: List<Keypoints>, w: Int, h: Int) =
        change(fit(read.map { p -> p.map { q -> q?.let { Joint(it[0], it[1]) } } }, w, h), if (read.isEmpty()) -1 else 0)

    /** 보이는 관절만 */
    fun keypoints(): List<Keypoints> = people.map { p -> Array(p.size) { k -> p[k]?.takeIf { it.shown }?.let { doubleArrayOf(it.x, it.y) } } }

    fun reset() = change(listOf(standing(width, height, body)), 0)
    fun addPerson() {
        val (person, overlaps) = place(people, width, height, body)
        change(people + listOf(person), people.size)
        crowded = overlaps
    }
    fun removePerson() {
        val i = target
        if (i < 0) return
        change(people.filterIndexed { k, _ -> k != i }, min(i, people.size - 2))
    }
    fun scale(by: Double) {
        val p = people.getOrNull(selected) ?: return
        val c = p[1] ?: p.firstOrNull { it != null } ?: return
        change(people.mapIndexed { i, f -> if (i != selected) f else p.map { q -> q?.copy(x = c.x + (q.x - c.x) * by, y = c.y + (q.y - c.y) * by) } })
    }
    /** 고른 관절을 숨기거나, 모두 숨겨져 있으면 다시 보인다 */
    fun toggleShown(spots: Set<Spot> = picked) {
        if (spots.isEmpty()) return
        val keep = picked
        val show = spots.none { people[it.person][it.joint]!!.shown }
        change(people.mapIndexed { i, p -> p.mapIndexed { k, q -> if (Spot(i, k) in spots) q?.copy(shown = show) else q } })
        picked = keep
    }

    // 짚기. 나중에 그린 사람부터, 고른 사람이 맨 앞
    private fun order() = people.indices.reversed().sortedByDescending { it == selected }
    fun jointAt(x: Double, y: Double, reach: Double): Spot? {
        for (i in order()) {
            val k = people[i].indices.filter { people[i][it] != null }.minByOrNull { k -> people[i][k]!!.let { hypot(it.x - x, it.y - y) } } ?: continue
            if (people[i][k]!!.let { hypot(it.x - x, it.y - y) } <= reach) return Spot(i, k)
        }
        return null
    }
    fun boneAt(x: Double, y: Double, reach: Double): Spot? {
        for (i in order()) for ((a, b) in PoseSkeleton.LIMBS) {
            val p = people[i][a] ?: continue
            val q = people[i][b] ?: continue
            val (vx, vy) = q.x - p.x to q.y - p.y
            val t = (((x - p.x) * vx + (y - p.y) * vy) / (vx * vx + vy * vy).coerceAtLeast(1e-9)).coerceIn(0.0, 1.0)
            if (hypot(p.x + t * vx - x, p.y + t * vy - y) <= reach) return Spot(i, -1)
        }
        return null
    }

    // 끌기
    private var moving = emptySet<Spot>()
    private var before: List<Figure>? = null

    /** [at]을 짚어 끌기 시작한다. 뼈나 [whole]이면 사람 전체가 움직인다 */
    fun grab(at: Spot, whole: Boolean) {
        val person = whole || at.joint < 0
        if (person || at !in picked) {
            selected = at.person
            picked = if (person) emptySet() else setOf(at)
        }
        moving = if (person) people[at.person].indices.filter { people[at.person][it] != null }.mapTo(HashSet()) { Spot(at.person, it) } else picked
        before = people
        keepInside = !person
    }
    private var keepInside = false
    /** 처음 짚은 곳에서 ([dx], [dy])만큼 */
    fun drag(dx: Double, dy: Double) {
        val from = before ?: return
        val own = moving.map { from[it.person][it.joint]!! }
        // 고른 관절이 그림 밖으로 나가지 않게
        fun keep(d: Double, lo: Double, hi: Double, side: Int) = if (!keepInside) d else d.coerceAtMost(side - hi).coerceAtLeast(-lo)
        val x = keep(dx, own.minOf { it.x }, own.maxOf { it.x }, width)
        val y = keep(dy, own.minOf { it.y }, own.maxOf { it.y }, height)
        people = from.mapIndexed { i, p -> p.mapIndexed { k, q -> if (q != null && Spot(i, k) in moving) q.copy(x = q.x + x, y = q.y + y) else q } }
    }
    /** [keep] = false면 끌기 전으로 되돌린다(두 손가락으로 바뀌었을 때) */
    fun drop(keep: Boolean = true) {
        val from = before ?: return
        before = null
        if (!keep) people = from else if (people != from) remember(from)
    }

    /** 상자 안의 관절을 고른다. [add]면 이미 고른 것에 더한다 */
    fun pickIn(x0: Double, y0: Double, x1: Double, y1: Double, add: Boolean) {
        val got = people.flatMapIndexed { i, p -> p.indices.filter { k -> p[k]?.let { it.x in min(x0, x1)..max(x0, x1) && it.y in min(y0, y1)..max(y0, y1) } == true }.map { Spot(i, it) } }.toSet()
        picked = if (add) picked + got else got
        selected = picked.map { it.person }.distinct().singleOrNull() ?: -1
    }
    fun pickNone() { picked = emptySet(); selected = -1 }

    fun toJson() = JSONArray(people.map { p -> JSONArray(p.map { q -> if (q == null) JSONObject.NULL else JSONArray(listOf(q.x, q.y, if (q.shown) 1 else 0)) }) })

    companion object {
        fun fromJson(a: JSONArray): List<Figure> = List(a.length()) { i ->
            a.getJSONArray(i).let { p -> List(p.length()) { k -> p.optJSONArray(k)?.let { Joint(it.getDouble(0), it.getDouble(1), it.getInt(2) != 0) } } }
        }

        // 체형별 기본 자세: x는 몸의 중심선에서, y는 머리 꼭대기에서. 단위는 키
        private val BODIES = mapOf(
            "female" to doubleArrayOf(0.0, 0.079, 0.0, 0.165, -0.093, 0.179, -0.139, 0.32, -0.161, 0.475, 0.093, 0.179, 0.139, 0.32, 0.161, 0.475, -0.047, 0.475, -0.077, 0.716, -0.106, 0.958, 0.047, 0.475, 0.077, 0.716, 0.106, 0.958, -0.018, 0.06, 0.018, 0.06, -0.045, 0.075, 0.045, 0.075),
            "male" to doubleArrayOf(0.0, 0.079, 0.0, 0.159, -0.125, 0.173, -0.168, 0.322, -0.187, 0.478, 0.125, 0.173, 0.168, 0.322, 0.187, 0.478, -0.046, 0.471, -0.075, 0.715, -0.105, 0.958, 0.046, 0.471, 0.075, 0.715, 0.105, 0.958, -0.017, 0.061, 0.017, 0.061, -0.041, 0.075, 0.041, 0.075),
            "child" to doubleArrayOf(0.0, 0.13, 0.0, 0.215, -0.08, 0.227, -0.116, 0.352, -0.133, 0.471, 0.08, 0.227, 0.116, 0.352, 0.133, 0.471, -0.044, 0.502, -0.07, 0.715, -0.096, 0.936, 0.044, 0.502, 0.07, 0.715, 0.096, 0.936, -0.028, 0.11, 0.028, 0.11, -0.065, 0.125, 0.065, 0.125),
        )
        private fun make(body: String, h: Double, x0: Double, y0: Double): Figure = (BODIES[body] ?: BODIES.getValue("female")).let { b -> List(18) { Joint(x0 + b[it * 2] * h, y0 + b[it * 2 + 1] * h) } }
        private fun fullHeight(w: Int, h: Int) = min(0.85 * h, 2.2 * w)
        private fun standing(w: Int, h: Int, body: String) = fullHeight(w, h).let { make(body, it, w / 2.0, (h - it) / 2) }

        /** 새 사람을 놓을 자리: 원래 크기로 들어갈 빈 곳을 찾고, 없으면 조금씩 줄여 본다. 있는 사람은 옮기지 않는다. 둘째 값 = 끝내 겹침 */
        private fun place(people: List<Figure>, w: Int, h: Int, body: String): Pair<Figure, Boolean> {
            val pad = 6.0
            val tb = make(body, 1.0, 0.0, 0.0).box()!!
            val full = fullHeight(w, h)
            val floor = (h + full) / 2
            val gap = max(12.0, 0.03 * min(w, h))
            val others = people.mapNotNull { it.box() }
            val least = min(full, max(160.0, 0.25 * full))
            var size = full
            while (true) {
                val bw = (tb.x1 - tb.x0) * size
                val bh = (tb.y1 - tb.y0) * size
                val xMax = w - pad - bw
                val yMax = h - pad - bh
                if (xMax >= pad && yMax >= pad) {
                    val ny = max(1, ceil((yMax - pad) / max(4.0, bh / 8)).toInt())
                    val nx = max(1, ceil((xMax - pad) / max(2.0, w / 256.0)).toInt())
                    // 발이 바닥선에 닿는 높이부터
                    val ys = listOf((floor - size + tb.y0 * size).coerceIn(pad, yMax)) + (0..ny).map { pad + (yMax - pad) * it / ny }
                    var best: DoubleArray? = null // 빈 거리, 가운데에서 떨어진 정도(음수), x, y
                    var worst: DoubleArray? = null // 겹친 넓이, x, y
                    for ((yi, y0) in ys.withIndex()) {
                        for (i in 0..nx) {
                            val x0 = pad + (xMax - pad) * i / nx
                            val box = Box4(x0, y0, x0 + bw, y0 + bh)
                            val clear = min(others.minOfOrNull { it.gap(box) } ?: Double.MAX_VALUE, (w + h).toDouble())
                            if (clear >= gap) {
                                val off = -abs(x0 + bw / 2 - w / 2.0) - abs(y0 + bh / 2 - h / 2.0)
                                if (best == null || clear > best[0] || clear == best[0] && off > best[1]) best = doubleArrayOf(clear, off, x0, y0)
                            } else if (size == least) {
                                val over = others.sumOf { box.overlap(it.grown(gap)) }
                                if (worst == null || over < worst[0]) worst = doubleArrayOf(over, x0, y0)
                            }
                        }
                        if (best != null && yi == 0) break // 바닥선에 자리가 있으면 그곳으로
                    }
                    if (best != null) return make(body, size, best[2] - tb.x0 * size, best[3] - tb.y0 * size) to false
                    if (worst != null) return make(body, size, worst[1] - tb.x0 * size, worst[2] - tb.y0 * size) to true
                }
                if (size == least) return standing(w, h, body) to true
                size = max(least, size * 0.9)
            }
        }
    }
}

internal operator fun DoubleArray.plus(o: DoubleArray) = DoubleArray(3) { this[it] + o[it] }
internal operator fun DoubleArray.minus(o: DoubleArray) = DoubleArray(3) { this[it] - o[it] }
internal operator fun DoubleArray.times(s: Double) = DoubleArray(3) { this[it] * s }
internal infix fun DoubleArray.dot(o: DoubleArray) = this[0] * o[0] + this[1] * o[1] + this[2] * o[2]
internal infix fun DoubleArray.cross(o: DoubleArray) = doubleArrayOf(this[1] * o[2] - this[2] * o[1], this[2] * o[0] - this[0] * o[2], this[0] * o[1] - this[1] * o[0])
internal fun DoubleArray.unit() = this * (1 / sqrt(this dot this).coerceAtLeast(1e-12))
/** 사원수 [q]로 돌린 벡터 */
internal fun DoubleArray.turned(q: DoubleArray): DoubleArray {
    val u = doubleArrayOf(q[0], q[1], q[2])
    val t = (u cross this) * 2.0
    return this + t * q[3] + (u cross t)
}

/** 화면에 놓인 카메라. ([cx], [cy]) = 그림 가운데, [f] = 1m 앞의 1m가 차지하는 화소 */
class Lens(camera: PoseCamera, private val cx: Double, private val cy: Double, height: Double) {
    val f = height / 2 / tan(camera.fov * PI / 360)
    private val eye = camera.pos
    val forward = (camera.target - camera.pos).unit()
    val right = (forward cross doubleArrayOf(0.0, 1.0, 0.0)).unit()
    val up = right cross forward
    fun depth(p: DoubleArray) = (p - eye) dot forward
    /** 화면의 x, y. 카메라 뒤에 있으면 null */
    fun project(p: DoubleArray): DoubleArray? {
        val d = depth(p)
        if (d < 0.02) return null
        val v = p - eye
        return doubleArrayOf(cx + (v dot right) * f / d, cy - (v dot up) * f / d)
    }
}

/** 3D 몸 편집. 바꿀 때마다 [drawn]이 늘어 화면을 다시 그리게 한다 */
class BodyPose(w: Int, h: Int, scene: PoseScene, val rigs: PoseRigs) {
    var width = w
        private set
    var height = h
        private set
    data class Picked(val person: Int, val bone: String)

    val bodies = rigs.bodies.sortedBy { listOf("female", "male", "child").indexOf(it).let { i -> if (i < 0) 9 else i } }
    var people = emptyList<PoseBody>()
        private set
    var camera by mutableStateOf(scene.camera)
        private set
    private var home = scene.home ?: scene.camera
    var floor = scene.floor
        private set
    var picked by mutableStateOf<Picked?>(null)
        private set
    /** 관절을 돌리는 대신 사람을 옮긴다 */
    var moving by mutableStateOf(false)
        private set
    var drawn by mutableIntStateOf(0)
        private set
    private var past by mutableStateOf(emptyList<PoseScene>())
    private var future by mutableStateOf(emptyList<PoseScene>())
    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    init { show(scene) }

    fun resize(w: Int, h: Int) {
        if (w == width && h == height) return
        width = w
        height = h
        drawn++
    }

    private fun show(s: PoseScene) {
        people = s.people.map { p -> PoseBody(rigs.rig(p.body)).apply { set(p) } }
        camera = s.camera
        s.home?.let { home = it }
        floor = s.floor
        picked = picked?.takeIf { it.person < people.size }
        drawn++
    }
    fun scene() = PoseScene(width, height, camera, people.map { it.get() }, home, floor)
    private fun remember(now: PoseScene = scene()) {
        past = (past + now).takeLast(UNDO_LIMIT)
        future = emptyList()
    }
    fun undo() {
        val last = past.lastOrNull() ?: return
        future = future + scene()
        past = past.dropLast(1)
        show(last)
    }
    fun redo() {
        val next = future.lastOrNull() ?: return
        past = past + scene()
        future = future.dropLast(1)
        show(next)
    }
    /** 2D에서 세운 장면으로 바꾼다. 되돌릴 수 있다 */
    fun load(s: PoseScene) {
        remember()
        picked = null
        moving = false
        show(s)
    }

    /** 고른 곳에 다른 관절도 몰려 있다 */
    var crowded by mutableStateOf(false)
        private set
    fun pick(p: Picked?, crowded: Boolean = false) { picked = p; this.crowded = crowded }
    fun choose(moving: Boolean) {
        this.moving = moving
        if (moving && picked == null && people.size == 1) picked = Picked(0, "root")
    }
    /** 단추가 바꿀 사람. 여럿인데 고르지 않았으면 없다 */
    private val target get() = picked?.person ?: if (people.size == 1) 0 else null
    /** 체형 칸에 보일 것. 바꿀 사람이 없으면 null */
    val body get() = target?.let { drawn; people[it].get().body }

    fun resetPose() {
        val i = target ?: return
        remember()
        people[i].set(PosePerson(people[i].get().body, emptyMap(), people[i].root))
        drawn++
    }
    fun mirror() {
        val i = target ?: return
        remember()
        people[i].mirror()
        drawn++
    }
    fun resetView() {
        remember()
        camera = home
        drawn++
    }
    fun setBody(body: String) {
        val i = target ?: return
        val now = scene()
        if (now.people[i].body == body) return
        remember(now)
        show(now.with(now.people.mapIndexed { k, p -> if (k == i) PosePerson(body, p.rotations, p.root, p.procedural) else p }))
    }
    fun addPerson() {
        val now = scene()
        remember(now)
        val n = now.people.size
        val off = if (n == 0) 0.0 else (if (n % 2 == 1) 1 else -1) * 0.75 * ceil(n / 2.0)
        // 카메라가 보는 자리의 바닥에 세운다. 앞을 보는 기본 장면이면 원점이다
        show(now.with(now.people + PosePerson(body ?: "female", emptyMap(), doubleArrayOf(camera.target[0] + off, floor, camera.target[2]))))
        picked = Picked(n, "root")
        if (n > 0) moving = true // 더한 사람은 먼저 자리를 잡는다
    }
    fun removePerson() {
        val i = target ?: return
        val now = scene()
        remember(now)
        picked = null
        show(now.with(now.people.filterIndexed { k, _ -> k != i }))
    }
    private fun PoseScene.with(people: List<PosePerson>) = PoseScene(width, height, camera, people, home, floor)
    fun setFov(fov: Double) {
        if (fov == camera.fov) return
        remember()
        camera = PoseCamera(camera.pos, camera.target, fov)
        drawn++
    }

    // 끌기: begin으로 지금을 적어 두고, 움직일 때마다 아래 함수를 부르고, end에서 되돌리기에 남긴다
    private var before: PoseScene? = null
    private var changed = false
    fun begin() { before = scene(); changed = false }
    private fun touched() { changed = true; drawn++ }
    fun end() {
        val from = before ?: return
        before = null
        if (!changed) return
        picked?.takeIf { !moving }?.let { people[it.person].release(it.bone) }
        remember(from)
        drawn++
    }
    fun turn(axis: DoubleArray, angle: Double, world: Boolean) {
        val p = picked ?: return
        people[p.person].run { if (world) rotateWorld(p.bone, axis, angle) else rotate(p.bone, axis, angle) }
        touched()
    }
    fun move(to: DoubleArray) {
        val p = picked ?: return
        people[p.person].root = to
        touched()
    }
    /** 보는 곳을 가운데 두고 시점을 돌린다(라디안) */
    fun orbit(yaw: Double, pitch: Double) {
        val v = camera.pos - camera.target
        val r = sqrt(v dot v)
        val theta = atan2(v[0], v[2]) - yaw
        val phi = (acos((v[1] / r).coerceIn(-1.0, 1.0)) - pitch).coerceIn(0.02, PI - 0.02)
        camera = PoseCamera(camera.target + doubleArrayOf(sin(phi) * sin(theta), cos(phi), sin(phi) * cos(theta)) * r, camera.target, camera.fov)
        touched()
    }
    fun pan(by: DoubleArray) {
        camera = PoseCamera(camera.pos + by, camera.target + by, camera.fov)
        touched()
    }
    fun zoom(by: Double) {
        val v = camera.pos - camera.target
        val r = sqrt(v dot v)
        camera = PoseCamera(camera.target + v * ((r / by).coerceIn(0.3, 30.0) / r), camera.target, camera.fov)
        touched()
    }

    companion object {
        /** 잡을 수 있는 관절. root(골반)는 몸 전체를 돌린다. 이름은 pose_bones와 같은 순서 */
        val BONES = listOf(
            "root", "c_spine1", "c_spine3", "c_neck", "c_head", "l_clavicle", "r_clavicle", "l_uparm", "r_uparm", "l_lowarm", "r_lowarm",
            "l_wrist", "r_wrist", "l_upleg", "r_upleg", "l_lowleg", "r_lowleg", "l_foot", "r_foot",
        )
    }
}

/** 포즈 편집 화면 하나. 화면을 돌려도 남게 뷰모델이 들고 있는다 */
class PoseEditor(size: Size, val rigs: PoseRigs, saved: JSONObject?) {
    val body: BodyPose
    val flat: FlatPose
    /** 2D 관절을 보고 있다 */
    var onFlat by mutableStateOf(false)
    /** 2D에서 따라 그릴 밑그림. 이 화면에만 보인다 */
    var under by mutableStateOf<android.graphics.Bitmap?>(null)
    var underAlpha by mutableFloatStateOf(0.5f)
    /** 3D로 바꾸는 중 */
    var busy by mutableStateOf(false)
    /** 2D에서 고친 것을 두고 3D를 보려 한다: 반영할지 묻는 중 */
    var asking by mutableStateOf(false)
    /** 마지막으로 마우스를 썼다: 안내 글이 달라진다 */
    var mouse by mutableStateOf(false)
    /** 마지막으로 3D로 바꾼 관절. 그 뒤로 고쳤으면 [flatChanged] */
    private var lifted: List<Figure>
    private val opened: String

    init {
        val scene = saved?.let(PoseScene::fromJson) ?: PoseScene.default(size.width, size.height)
        body = BodyPose(scene.width, scene.height, scene, rigs)
        flat = FlatPose(scene.width, scene.height, saved?.optJSONArray("flat")?.let(FlatPose::fromJson))
        lifted = flat.people
        resize(size)
        lifted = flat.people
        opened = toJson().toString()
    }

    val flatChanged get() = flat.people != lifted
    val changed get() = flatChanged || toJson().toString() != opened
    fun show(onFlat: Boolean) {
        if (!onFlat && this.onFlat && flatChanged) asking = true else this.onFlat = onFlat
    }
    fun undo() = if (onFlat) flat.undo() else body.undo()
    fun redo() = if (onFlat) flat.redo() else body.redo()
    fun lifted(scene: PoseScene, from: List<Figure>) {
        body.load(scene)
        lifted = from
        onFlat = false
    }
    fun resize(size: Size) {
        val same = !flatChanged
        flat.resize(size.width, size.height)
        if (same) lifted = flat.people
        body.resize(size.width, size.height)
    }
    /** 장면과 2D 관절. 그림을 만들 때는 장면만 읽는다 */
    fun toJson(): JSONObject = body.scene().toJson().put("flat", flat.toJson())
}
