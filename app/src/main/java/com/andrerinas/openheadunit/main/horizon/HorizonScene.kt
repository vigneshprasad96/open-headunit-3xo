package com.andrerinas.openheadunit.main.horizon

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/**
 * The Horizon home's painted sunset (design A, approved 2026-12-03): stepped gouache sky bands, a pale
 * sun on the horizon with its glints on the sea, low hills, two coconut palms on the right, a few
 * birds and a faint paper grain. Port of the mockup's generator (design/home-v3-2026-12-02).
 *
 * Drawn once per size and look into a bitmap ([render]); the home only blits it, so the scene costs
 * nothing per frame. Day while the headlights are off, dusk when they are on ([HorizonLook]).
 */
object HorizonScene {

    data class Palette(
        val sky: IntArray, val sun: Int, val glow: Int, val far: Int, val near: Int,
        val sea: IntArray, val glint: Int, val palm: Int, val land: Int, val birds: Int,
    )

    val DUSK = Palette(
        sky = colors("#1d1636", "#2c1d48", "#46275a", "#6b3263", "#9a4466", "#cf6a63", "#ee9a6e", "#f7c48f"),
        sun = c("#fff0cf"), glow = Color.argb(77, 255, 214, 160), far = c("#5a2f5c"), near = c("#3c2148"),
        sea = colors("#3a2450", "#2a1a3d", "#1c1229"), glint = c("#ffd9a8"), palm = c("#150d1d"),
        land = c("#1a1022"), birds = c("#2a1730"),
    )

    val DAY = Palette(
        sky = colors("#f6d9c2", "#f8dcc0", "#f9ddb8", "#fadfb2", "#fbe2ad", "#fbd9a0", "#f8c891", "#f3b383"),
        sun = c("#fff6e4"), glow = Color.argb(115, 255, 240, 210), far = c("#e0a58f"), near = c("#c98877"),
        sea = colors("#a9bccb", "#94abbd", "#7f98ad"), glint = c("#fff1d8"), palm = c("#3b2a33"),
        land = c("#4a333b"), birds = c("#7a5560"),
    )

    /** The scene at [width] x [height] pixels; the layout is the 1280x480 mock's, scaled. */
    fun render(width: Int, height: Int, night: Boolean): Bitmap {
        val bitmap = Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val sx = width / 1280f
        val sy = height / 480f
        canvas.scale(sx, sy)
        draw(canvas, if (night) DUSK else DAY)
        return bitmap
    }

    // ---- the mock's scene, in its 1280x480 coordinates ----
    private const val W = 1280f
    private const val H = 480f
    private const val HORIZON = 352f
    private const val SUN_X = 905f
    private const val SUN_R = 74f

    private fun draw(canvas: Canvas, p: Palette) {
        val rnd = Rnd(7)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        // sky: stepped bands with soft wavy lower edges
        canvas.drawColor(p.sky[0])
        for (i in 1 until p.sky.size) {
            val y = lerp(-10f, HORIZON, (i.toFloat() / p.sky.size).pow(0.8f))
            fill.color = p.sky[i]
            canvas.drawPath(wave(y, 3f + i * .6f, 2.2f + i * .3f, i * 1.7f).apply {
                lineTo(W + 20, HORIZON + 5); lineTo(0f, HORIZON + 5); close()
            }, fill)
        }
        // glow around the sun
        val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(SUN_X, HORIZON - SUN_R * .2f, SUN_R * 3.2f,
                p.glow, p.glow and 0x00FFFFFF, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, W, HORIZON + 5, glow)
        // the sun, sitting on the horizon
        fill.color = p.sun
        canvas.drawCircle(SUN_X, HORIZON - SUN_R * .35f, SUN_R, fill)
        // hills
        fill.color = p.far
        canvas.drawPath(ridge(listOf(0f to 6f, 140f to 16f, 260f to 9f, 420f to 4f, 560f to 2f, 980f to 2f,
            1060f to 10f, 1160f to 24f, 1280f to 30f)), fill)
        fill.color = p.near
        canvas.drawPath(ridge(listOf(0f to 0f, 1120f to 0f, 1180f to 8f, 1280f to 14f)), fill)
        // sea in three painted bands
        val seaH = H - HORIZON
        p.sea.forEachIndexed { i, color ->
            fill.color = color
            canvas.drawPath(wave(HORIZON + seaH * i / 3, if (i == 0) 0f else 2f, 3f, i.toFloat()).apply {
                lineTo(W + 20, H); lineTo(0f, H); close()
            }, fill)
        }
        // glints under the sun
        for (i in 0 until 16) {
            val y = HORIZON + 6 + i * (seaH * 0.62f / 16) + rnd.next() * 3
            val w = SUN_R * 1.25f * (1 - i / 22f) * (0.4f + rnd.next() * 0.7f)
            val x = SUN_X - w / 2 + (rnd.next() - .5f) * SUN_R * .5f
            fill.color = p.glint
            fill.alpha = ((0.85f - i * 0.04f) * 255).toInt()
            canvas.drawRoundRect(RectF(x, y, x + w, y + 2 + rnd.next() * 1.6f), 1.5f, 1.5f, fill)
        }
        fill.alpha = 255
        // land under the palms
        fill.color = p.land
        canvas.drawPath(Path().apply {
            moveTo(1010f, 480f); quadTo(1090f, 455f, 1170f, 452f); quadTo(1230f, 449f, 1290f, 446f)
            lineTo(1290f, 480f); close()
        }, fill)
        palm(canvas, rnd, 1150f, 474f, 300f, .12f, 1.12f, p.palm)
        palm(canvas, rnd, 1238f, 474f, 220f, -.10f, .9f, p.palm)
        // birds
        val bird = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = p.birds }
        for ((x, y, k) in listOf(Triple(700f, 128f, 1f), Triple(728f, 116f, .8f), Triple(746f, 134f, .7f))) {
            bird.strokeWidth = 1.6f * k
            canvas.drawPath(Path().apply {
                moveTo(x - 7 * k, y - 3 * k); quadTo(x - 3 * k, y - 4 * k, x, y); quadTo(x + 3 * k, y - 4 * k, x + 7 * k, y - 3 * k)
            }, bird)
        }
        grain(canvas)
    }

    /** A gentle wavy horizontal edge at [y], as the mock draws band boundaries. */
    private fun wave(y: Float, amp: Float, freq: Float, phase: Float): Path = Path().apply {
        var x = 0f
        while (x <= W + 16) {
            val yy = y + sin(x / W * PI.toFloat() * freq + phase) * amp + sin(x / 37f + phase * 3) * amp * .35f
            if (x == 0f) moveTo(x, yy) else lineTo(x, yy)
            x += 16f
        }
    }

    private fun ridge(points: List<Pair<Float, Float>>): Path = Path().apply {
        moveTo(0f, HORIZON)
        points.forEach { (x, h) -> lineTo(x, HORIZON - h) }
        lineTo(W, HORIZON); close()
    }

    /** A coconut palm: tapered curved trunk; arching fronds that rise then droop, leaflets below. */
    private fun palm(canvas: Canvas, rnd: Rnd, bx: Float, by: Float, h: Float, lean: Float, s: Float, color: Int) {
        val tx = bx + lean * h
        val ty = by - h
        val cx = bx + lean * h * 0.1f
        val cy = by - h * 0.6f
        fun q(t: Float) = Pair((1 - t) * (1 - t) * bx + 2 * (1 - t) * t * cx + t * t * tx,
            (1 - t) * (1 - t) * by + 2 * (1 - t) * t * cy + t * t * ty)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }
        val trunk = Path()
        val right = ArrayList<Pair<Float, Float>>()
        for (i in 0..24) {
            val t = i / 24f
            val (px, py) = q(t)
            val (qx, qy) = q((t + 0.01f).coerceAtMost(1f))
            val len = hypot(qx - px, qy - py).takeIf { it > 0 } ?: 1f
            val nx = -(qy - py) / len
            val ny = (qx - px) / len
            val w = lerp(8.5f, 4f, t) * s * (if (i % 3 == 0) 1.06f else 1f)
            if (i == 0) trunk.moveTo(px + nx * w, py + ny * w) else trunk.lineTo(px + nx * w, py + ny * w)
            right.add(Pair(px - nx * w, py - ny * w))
        }
        right.asReversed().forEach { (x, y) -> trunk.lineTo(x, y) }
        trunk.close()
        canvas.drawPath(trunk, fill)

        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        for (deg in floatArrayOf(-176f, -152f, -128f, -106f, -84f, -62f, -40f, -18f, -2f, 178f, 160f, 18f)) {
            val a = (deg + (rnd.next() - .5f) * 10) * PI.toFloat() / 180
            val len = (84 + rnd.next() * 26) * s
            val ca = cos(a)
            val sa = sin(a)
            val horiz = abs(ca)
            val ex = tx + ca * len
            val ey = ty + sa * len * 0.5f + len * 0.5f * horiz.pow(1.6f)
            val mx = tx + ca * len * 0.55f
            val my = ty + sa * len * 0.6f - len * 0.24f
            fun sp(t: Float) = Pair((1 - t) * (1 - t) * tx + 2 * (1 - t) * t * mx + t * t * ex,
                (1 - t) * (1 - t) * ty + 2 * (1 - t) * t * my + t * t * ey)
            stroke.strokeWidth = 2.4f * s
            canvas.drawPath(Path().apply { moveTo(tx, ty); quadTo(mx, my, ex, ey) }, stroke)
            val leaflets = Path()
            for (k in 0 until 16) {
                val t = 0.1f + k / 17f
                val (px, py) = sp(t)
                val (qx, qy) = sp((t + 0.02f).coerceAtMost(1f))
                val d = hypot(qx - px, qy - py).takeIf { it > 0 } ?: 1f
                val ux = (qx - px) / d
                val uy = (qy - py) / d
                val ll = (13 * sin(PI.toFloat() * (0.12f + t * 0.85f)) + 3) * s
                var hx = ux * 0.75f
                var hy = uy * 0.75f + 0.55f
                var hl = hypot(hx, hy); hx /= hl; hy /= hl
                leaflets.moveTo(px, py)
                leaflets.quadTo(px + hx * ll * 0.5f + ux * 2 * s, py + hy * ll * 0.35f, px + hx * ll, py + hy * ll)
                var fx = ux * 0.8f
                var fy = uy * 0.8f - 0.5f
                hl = hypot(fx, fy); fx /= hl; fy /= hl
                leaflets.moveTo(px, py)
                leaflets.lineTo(px + fx * ll * 0.8f, py + fy * ll * 0.8f)
            }
            stroke.strokeWidth = 1.5f * s
            canvas.drawPath(leaflets, stroke)
        }
        canvas.drawCircle(tx, ty + 4 * s, 6 * s, fill)
        canvas.drawCircle(tx - 5 * s, ty + 8 * s, 4 * s, fill)
        canvas.drawCircle(tx + 5 * s, ty + 8 * s, 4 * s, fill)
    }

    /** Faint paper grain: sparse light specks, fixed seed so the scene never shimmers. */
    private fun grain(canvas: Canvas) {
        val rnd = Rnd(3)
        val speck = Paint().apply { color = Color.WHITE }
        for (i in 0 until 9000) {
            speck.alpha = (4 + rnd.next() * 12).toInt()
            val x = rnd.next() * W
            val y = rnd.next() * H
            canvas.drawRect(x, y, x + 1f, y + 1f, speck)
        }
    }

    /** The same Park-Miller generator as the mock, so the palms come out alike. */
    private class Rnd(private var seed: Long) {
        fun next(): Float {
            seed = (seed * 16807) % 2147483647
            return ((seed - 1).toDouble() / 2147483646.0).toFloat()
        }
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun c(hex: String) = Color.parseColor(hex)
    private fun colors(vararg hex: String) = hex.map(::c).toIntArray()
}
