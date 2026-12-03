package com.andrerinas.openheadunit.main.horizon

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.View

/** Shows [HorizonScene] for its size: rendered once per size and look, then only blitted. */
class HorizonSceneView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var night: Boolean = true
        set(value) { if (field != value) { field = value; scene = null; invalidate() } }

    private var scene: Bitmap? = null

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        scene = null
    }

    override fun onDraw(canvas: Canvas) {
        if (width == 0 || height == 0) return
        val bitmap = scene ?: HorizonScene.render(width, height, night).also { scene = it }
        canvas.drawBitmap(bitmap, 0f, 0f, null)
    }
}
