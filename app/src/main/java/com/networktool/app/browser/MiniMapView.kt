package com.networktool.app.browser

import com.networktool.app.R

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.min

/**
 * 右下角缩略图（小地图/雷达）：显示整块画布 + 当前视口框，拖动它可快速平移页面。
 * 只有画布比可视区大时才显示（由 MainActivity 控制 visibility）。
 */
class MiniMapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /** 拖动时回调画布坐标中心 */
    var onPanTo: ((Int, Int) -> Unit)? = null

    /** 拖动灵敏度：0.1~1.0，越小越稳；由「缩放与字体」里的滑块控制 */
    var sensitivity: Float = 0.5f

    private var canvasW = 0
    private var canvasH = 0
    private var viewW = 0
    private var viewH = 0
    private var scrollX = 0
    private var scrollY = 0

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 32, 33, 36)
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = Color.argb(140, 255, 255, 255)
    }
    private val viewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.db_brand_primary)
    }
    private val viewStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = Color.WHITE
    }

    private val content = RectF()
    private val viewport = RectF()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var moved = false

    /** 画布比例变化时，把缩略图本身调成同样的长方形（16:9 / 21:9 / 32:9…） */
    private fun applyAspect(cw: Int, ch: Int) {
        if (cw <= 0 || ch <= 0) return
        val maxW = dp(132f).toInt()
        val maxH = dp(92f).toInt()
        val minSide = dp(40f).toInt()
        val ratio = cw.toFloat() / ch
        var w: Int
        var h: Int
        if (ratio >= 1f) {
            w = maxW
            h = (w / ratio).toInt().coerceAtLeast(minSide)
            if (h > maxH) {
                h = maxH
                w = (h * ratio).toInt()
            }
        } else {
            h = maxH
            w = (h * ratio).toInt().coerceAtLeast(minSide)
            if (w > maxW) {
                w = maxW
                h = (w / ratio).toInt()
            }
        }
        val lp = layoutParams ?: return
        if (lp.width != w || lp.height != h) {
            lp.width = w
            lp.height = h
            layoutParams = lp
        }
    }

    fun update(
        canvasWidth: Int,
        canvasHeight: Int,
        viewportWidth: Int,
        viewportHeight: Int,
        scrollLeft: Int,
        scrollTop: Int
    ) {
        val aspectChanged = canvasW != canvasWidth || canvasH != canvasHeight
        canvasW = canvasWidth
        canvasH = canvasHeight
        viewW = viewportWidth
        viewH = viewportHeight
        scrollX = scrollLeft
        scrollY = scrollTop
        if (aspectChanged) applyAspect(canvasWidth, canvasHeight)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (canvasW <= 0 || canvasH <= 0 || viewW <= 0 || viewH <= 0) return
        val pad = dp(1.5f)
        val availW = width - pad * 2
        val availH = height - pad * 2
        if (availW <= 0 || availH <= 0) return

        // 控件本身已按画布比例调成长方形，这里直接铺满（只留描边）
        val scale = min(availW / canvasW.toFloat(), availH / canvasH.toFloat())
        val mapW = canvasW * scale
        val mapH = canvasH * scale
        val left = pad + (availW - mapW) / 2f
        val top = pad + (availH - mapH) / 2f

        content.set(left, top, left + mapW, top + mapH)
        canvas.drawRoundRect(content, dp(4f), dp(4f), bgPaint)
        canvas.drawRoundRect(content, dp(4f), dp(4f), borderPaint)

        // 视口框
        val vx = left + scrollX * scale
        val vy = top + scrollY * scale
        val vw = viewW * scale
        val vh = viewH * scale
        viewport.set(vx, vy, vx + vw, vy + vh)
        viewPaint.alpha = 70
        canvas.drawRoundRect(viewport, dp(2f), dp(2f), viewPaint)
        viewPaint.alpha = 255
        canvas.drawRoundRect(viewport, dp(2f), dp(2f), viewStroke)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (canvasW <= 0 || canvasH <= 0 || content.width() <= 0f || content.height() <= 0f) {
            return false
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                lastTouchX = event.x
                lastTouchY = event.y
                moved = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!moved && (abs(event.x - lastTouchX) > touchSlop ||
                        abs(event.y - lastTouchY) > touchSlop)) {
                    moved = true
                }
                if (moved) {
                    val dx = event.x - lastTouchX
                    val dy = event.y - lastTouchY
                    val scaleX = canvasW / content.width()
                    val scaleY = canvasH / content.height()
                    val centerX = scrollX + viewW / 2f
                    val centerY = scrollY + viewH / 2f
                    val s = sensitivity.coerceIn(0.05f, 1f)
                    val cx = (centerX + dx * scaleX * s).toInt().coerceIn(0, canvasW)
                    val cy = (centerY + dy * scaleY * s).toInt().coerceIn(0, canvasH)
                    onPanTo?.invoke(cx, cy)
                    lastTouchX = event.x
                    lastTouchY = event.y
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                // 没有拖动 = 点按缩略图，仍然跳到对应位置
                if (!moved) {
                    val scaleX = canvasW / content.width()
                    val scaleY = canvasH / content.height()
                    val cx = ((event.x - content.left) * scaleX).toInt().coerceIn(0, canvasW)
                    val cy = ((event.y - content.top) * scaleY).toInt().coerceIn(0, canvasH)
                    onPanTo?.invoke(cx, cy)
                }
                parent?.requestDisallowInterceptTouchEvent(false)
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return false
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
}
