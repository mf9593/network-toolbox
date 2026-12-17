package com.networktool.app.browser

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.OverScroller
import kotlin.math.abs

/**
 * 网页区域容器（id = content）。
 *
 * 画布放大后比可视区大，用 **双指轻扫** 平移画布：
 *  - 单指手势全部留给网页（上下滚动、横向滚动条、滑块、验证码拖动都不受影响）；
 *  - 双指按下后移动超过 slop → 父容器接管，按两指中心点平移；
 *  - 抬起一根手指可继续用剩下的那根平移；松手按速度 fling；
 *  - 偏移量始终夹在 [0, 画布-视口] 内，并通过 [onPanChanged] 通知缩略图。
 */
class PanLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val minFling = ViewConfiguration.get(context).scaledMinimumFlingVelocity
    private val scroller = OverScroller(context)
    private var velocity: VelocityTracker? = null

    /** 双指手势进行中 */
    private var tracking = false
    /** 已经超过 slop，由本容器平移 */
    private var dragging = false
    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f

    /** 平移位置变化（含 fling / 复位）：给右下角缩略图同步视口框 */
    var onPanChanged: (() -> Unit)? = null

    private fun viewportWidth(): Int = width - paddingLeft - paddingRight
    private fun viewportHeight(): Int = height - paddingTop - paddingBottom
    fun canvasWidth(): Int = getChildAt(0)?.width ?: 0
    fun canvasHeight(): Int = getChildAt(0)?.height ?: 0
    private fun maxScrollX(): Int = (canvasWidth() - viewportWidth()).coerceAtLeast(0)
    private fun maxScrollY(): Int = (canvasHeight() - viewportHeight()).coerceAtLeast(0)

    /** 画布是否超出可视区（超出才需要平移/缩略图） */
    fun canPan(): Boolean = maxScrollX() > 0 || maxScrollY() > 0

    private fun centroidX(ev: MotionEvent): Float {
        var sum = 0f
        for (i in 0 until ev.pointerCount) sum += ev.getX(i)
        return sum / ev.pointerCount
    }

    private fun centroidY(ev: MotionEvent): Float {
        var sum = 0f
        for (i in 0 until ev.pointerCount) sum += ev.getY(i)
        return sum / ev.pointerCount
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!canPan()) {
            dragging = false
            tracking = false
            return false
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = false
                tracking = false
                scroller.forceFinished(true)
                velocity?.recycle()
                velocity = VelocityTracker.obtain().also { it.addMovement(ev) }
                return false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (ev.pointerCount == 2) {
                    tracking = true
                    downX = centroidX(ev)
                    downY = centroidY(ev)
                    lastX = downX
                    lastY = downY
                    scroller.forceFinished(true)
                    velocity?.recycle()
                    velocity = VelocityTracker.obtain().also { it.addMovement(ev) }
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!tracking) return false
                velocity?.addMovement(ev)
                if (dragging) return true
                val x = centroidX(ev)
                val y = centroidY(ev)
                if (abs(x - downX) > slop || abs(y - downY) > slop) {
                    dragging = true
                    lastX = x
                    lastY = y
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                return false
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // 抬起一根手指：用剩下的那根重置基准，避免下一次 MOVE 跳一下
                if (dragging) {
                    val keep = if (ev.actionIndex == 0) 1 else 0
                    if (keep < ev.pointerCount) {
                        lastX = ev.getX(keep)
                        lastY = ev.getY(keep)
                    }
                }
                return dragging
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                tracking = false
                velocity?.recycle()
                velocity = null
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        velocity?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val x = centroidX(ev)
                val y = centroidY(ev)
                scrollTo(
                    clamp(scrollX + (lastX - x).toInt(), 0, maxScrollX()),
                    clamp(scrollY + (lastY - y).toInt(), 0, maxScrollY())
                )
                lastX = x
                lastY = y
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val keep = if (ev.actionIndex == 0) 1 else 0
                if (keep < ev.pointerCount) {
                    lastX = ev.getX(keep)
                    lastY = ev.getY(keep)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    velocity?.let {
                        it.computeCurrentVelocity(1000)
                        val vx = it.xVelocity
                        val vy = it.yVelocity
                        if (abs(vx) > minFling || abs(vy) > minFling) {
                            scroller.fling(
                                scrollX, scrollY, -vx.toInt(), -vy.toInt(),
                                0, maxScrollX(), 0, maxScrollY()
                            )
                            postInvalidateOnAnimation()
                        }
                    }
                }
                // 没拖动就是一次「点按」：补 performClick，读屏软件/TalkBack 才认这个控件
                if (!dragging) performClick()
                dragging = false
                tracking = false
                velocity?.recycle()
                velocity = null
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                tracking = false
                velocity?.recycle()
                velocity = null
                return true
            }
        }
        return true
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollTo(
                clamp(scroller.currX, 0, maxScrollX()),
                clamp(scroller.currY, 0, maxScrollY())
            )
            postInvalidateOnAnimation()
        }
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        onPanChanged?.invoke()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        // 画布尺寸变了（放大 / 缩回 / 旋转 / 全屏）：偏移量夹回合法范围
        val x = clamp(scrollX, 0, maxScrollX())
        val y = clamp(scrollY, 0, maxScrollY())
        if (x != scrollX || y != scrollY) scrollTo(x, y)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    /** 切回默认画布 / 切标签时回到左上角 */
    fun resetPan() {
        scroller.forceFinished(true)
        scrollTo(0, 0)
    }

    /**
     * 定位视口：**水平居中、垂直回到顶部**（放大后每次加载网页 / 放大时用）。
     *
     * 不能垂直居中：页面按虚拟宽度排版时，短页面（首页、示例页）只有一屏高，
     * 画布放大到 3~4 屏后居中就落在内容下方的一片空白里，看起来像白屏。
     * 水平居中是因为电脑版页面普遍把内容放在中间（两边留白），
     * 左对齐只会看到顶部一条空白边。
     */
    fun focusTop() {
        if (!canPan()) {
            scroller.forceFinished(true)
            scrollTo(0, 0)
            return
        }
        scroller.forceFinished(true)
        scrollTo(maxScrollX() / 2, 0)
    }

    /** 缩略图拖动：把视口中心移到画布坐标 (cx, cy) */
    fun panCenterTo(cx: Int, cy: Int) {
        scroller.forceFinished(true)
        scrollTo(
            clamp(cx - viewportWidth() / 2, 0, maxScrollX()),
            clamp(cy - viewportHeight() / 2, 0, maxScrollY())
        )
    }

    private fun clamp(v: Int, min: Int, max: Int): Int =
        if (v < min) min else if (v > max) max else v
}
