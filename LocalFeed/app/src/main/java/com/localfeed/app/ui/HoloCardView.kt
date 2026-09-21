package com.localfeed.app.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.TargetApi
import android.content.Context
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.FrameLayout
import com.localfeed.app.core.HoloGeometry
import com.localfeed.app.core.HoloMaterial
import com.localfeed.app.core.HoloMaterialRules
import com.localfeed.app.core.HoloMotion
import kotlin.math.hypot
import kotlin.math.sin

/** Native card surface. One content rectangle drives child clipping, touch and every foil layer. */
class HoloCardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {
    var dynamic = true
    var minimumEffectLevel = 0
        set(value) {
            field = value.coerceIn(0, 5)
            invalidate()
        }
    var material = HoloMaterial.AUTO
        set(value) {
            field = value
            invalidate()
        }
    var ambientMotion = false
        set(value) {
            field = value
            if (value && isAttachedToWindow) startAmbient() else stopAmbient()
        }

    private var tier = CardTier.forCount(0)
    private val density = resources.displayMetrics.density
    private val contentRect = RectF()
    private val contentClip = Path()
    private val shinePaint = screenPaint()
    private val texturePaint = screenPaint()
    private val glarePaint = screenPaint()
    private val starPaint = screenPaint()
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shaderMatrix = Matrix()
    private var px = 0f
    private var py = 0f
    private var motionPhase = 0f
    private var returnAnimator: ValueAnimator? = null
    private var ambientAnimator: ValueAnimator? = null
    private var touching = false
    private val agslRenderer: AgslRenderer? = if (Build.VERSION.SDK_INT >= 33) {
        runCatching { AgslRenderer() }.getOrNull()
    } else null

    init {
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
        isClickable = true
        cameraDistance = 8000f * density
    }

    private fun screenPaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        if (Build.VERSION.SDK_INT >= 29) blendMode = BlendMode.SCREEN
        else {
            @Suppress("DEPRECATION")
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
        }
    }

    fun setLikeCount(count: Int) {
        tier = CardTier.forCount(count)
        background = CardTier.frame(count, density)
        invalidate()
    }

    fun resolvedMaterial(): HoloMaterial = HoloMaterialRules.resolve(material, tier.level)

    fun cycleMaterial(): HoloMaterial {
        material = material.nextManual()
        return material
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (dynamic) when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching = true
                stopAmbient()
                returnAnimator?.cancel()
                animate().cancel()
                updatePose(event.x, event.y)
            }
            MotionEvent.ACTION_MOVE -> updatePose(event.x, event.y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touching = false
                returnToRest()
            }
        }
        return super.dispatchTouchEvent(event)
    }

    private fun updatePose(x: Float, y: Float) {
        updateContentRect()
        val pose = HoloMotion.pose(
            contentRect.width().toInt(), contentRect.height().toInt(),
            x - contentRect.left, y - contentRect.top
        )
        px = pose.x
        py = pose.y
        rotationX = pose.rotationX
        rotationY = pose.rotationY
        motionPhase = ((px + 1f) * .5f).coerceIn(0f, 1f)
        invalidate()
    }

    private fun returnToRest() {
        val sx = px
        val sy = py
        returnAnimator?.cancel()
        returnAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 360L
            interpolator = android.view.animation.DecelerateInterpolator(1.8f)
            addUpdateListener {
                val remain = 1f - it.animatedFraction
                px = sx * remain
                py = sy * remain
                rotationX = -py * 5.5f
                rotationY = px * 5.5f
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (!touching && ambientMotion) startAmbient()
                }
            })
            start()
        }
    }

    private fun startAmbient() {
        if (!ambientMotion || !isAttachedToWindow || touching || ambientAnimator?.isRunning == true) return
        ambientAnimator = ValueAnimator.ofFloat(0f, 0f, 1f, 1f).apply {
            duration = 5200L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                motionPhase = it.animatedValue as Float
                val pose = HoloMotion.ambient(motionPhase)
                px = pose.x
                py = pose.y
                rotationX = pose.rotationX
                rotationY = pose.rotationY
                invalidate()
            }
            start()
        }
    }

    private fun stopAmbient() {
        ambientAnimator?.cancel()
        ambientAnimator = null
    }

    private fun updateContentRect() {
        val g = HoloGeometry.content(width, height, paddingLeft, paddingTop, paddingRight, paddingBottom)
        contentRect.set(g.left, g.top, g.right, g.bottom)
    }

    override fun dispatchDraw(canvas: Canvas) {
        updateContentRect()
        if (contentRect.width() <= 0f || contentRect.height() <= 0f) {
            super.dispatchDraw(canvas)
            return
        }
        val radius = 6f * density
        contentClip.reset()
        contentClip.addRoundRect(contentRect, radius, radius, Path.Direction.CW)
        val checkpoint = canvas.save()
        canvas.clipPath(contentClip)
        super.dispatchDraw(canvas)

        val effectLevel = maxOf(tier.level, minimumEffectLevel, if (dynamic) 1 else 0)
        if (effectLevel > 0) {
            val style = resolvedMaterial()
            val activity = hypot(px.toDouble(), py.toDouble()).toFloat().coerceIn(0f, 1f)
            val usedAgsl = if (Build.VERSION.SDK_INT >= 33) {
                agslRenderer?.draw(
                    canvas, contentRect, radius, px, py, motionPhase, style,
                    strength(effectLevel, activity)
                ) == true
            } else false
            if (!usedAgsl) drawCanvasMaterial(canvas, style, effectLevel, activity, radius)
        }
        canvas.restoreToCount(checkpoint)
        drawInnerEdge(canvas, radius, effectLevel)
    }

    private fun strength(level: Int, activity: Float): Float = when (level) {
        1 -> .10f + activity * .03f
        2 -> .14f + activity * .04f
        3 -> .18f + activity * .05f
        4 -> .23f + activity * .06f
        else -> .28f + activity * .07f
    }

    private fun drawCanvasMaterial(canvas: Canvas, style: HoloMaterial, level: Int, activity: Float, radius: Float) {
        when (style) {
            HoloMaterial.AUTO, HoloMaterial.AURORA -> drawAurora(canvas, level, activity, radius)
            HoloMaterial.GALAXY -> drawGalaxy(canvas, level, activity, radius)
        }
        drawGlare(canvas, level, activity, radius)
    }

    private fun drawAurora(canvas: Canvas, level: Int, activity: Float, radius: Float) {
        val w = contentRect.width()
        val h = contentRect.height()
        shinePaint.shader = LinearGradient(
            contentRect.left - w * .35f, contentRect.top + h * .08f,
            contentRect.right + w * .35f, contentRect.bottom - h * .08f,
            intArrayOf(
                0x00FFFFFF, 0x001AD9D0, 0x426FE8DC, 0x66FFFFFF,
                0x385D82D8, 0x001F9D95, 0x00FFFFFF
            ), floatArrayOf(0f, .34f, .43f, .50f, .57f, .66f, 1f), Shader.TileMode.CLAMP
        )
        shaderMatrix.reset()
        shaderMatrix.setTranslate(px * w * .82f, py * h * .28f)
        shinePaint.shader?.setLocalMatrix(shaderMatrix)
        shinePaint.alpha = (25 + level * 5 + activity * 16).toInt().coerceAtMost(64)
        canvas.drawRoundRect(contentRect, radius, radius, shinePaint)

        texturePaint.shader = LinearGradient(
            0f, 0f, 0f, 22f * density,
            intArrayOf(0x00FFFFFF, 0x12FFFFFF, 0x00FFFFFF, 0x0AFFFFFF, 0x00FFFFFF),
            null, Shader.TileMode.REPEAT
        )
        shaderMatrix.reset()
        shaderMatrix.setRotate(-18f, contentRect.centerX(), contentRect.centerY())
        shaderMatrix.postTranslate(px * 16f * density, py * 12f * density)
        texturePaint.shader?.setLocalMatrix(shaderMatrix)
        texturePaint.alpha = 22 + level * 2
        canvas.drawRoundRect(contentRect, radius, radius, texturePaint)
    }

    private fun drawGalaxy(canvas: Canvas, level: Int, activity: Float, radius: Float) {
        val w = contentRect.width()
        shinePaint.shader = LinearGradient(
            contentRect.left - w * .45f, contentRect.bottom,
            contentRect.right + w * .45f, contentRect.top,
            intArrayOf(0x001E2440, 0x002A335E, 0x465E729F, 0x58FFFFFF, 0x343C496E, 0x00151A31),
            floatArrayOf(0f, .35f, .44f, .50f, .57f, 1f), Shader.TileMode.CLAMP
        )
        shaderMatrix.reset()
        shaderMatrix.setTranslate(px * w * .72f, py * contentRect.height() * .22f)
        shinePaint.shader?.setLocalMatrix(shaderMatrix)
        shinePaint.alpha = (24 + level * 5 + activity * 15).toInt().coerceAtMost(62)
        canvas.drawRoundRect(contentRect, radius, radius, shinePaint)

        val lightX = .5f + px * .38f
        val lightY = .5f + py * .38f
        starPaint.shader = null
        starPaint.color = Color.WHITE
        for (i in 0 until 18) {
            val nx = ((i * 37 + 11) % 101) / 100f
            val ny = ((i * 61 + 23) % 103) / 102f
            val nearLight = (1f - hypot((nx - lightX).toDouble(), (ny - lightY).toDouble()).toFloat() * 1.55f).coerceIn(0f, 1f)
            val twinkle = (sin(motionPhase * 7.4f + i * 1.73f) + 1f) * .5f
            val alpha = ((nearLight * .78f + twinkle * .22f) * (34 + level * 8)).toInt().coerceIn(0, 92)
            if (alpha < 16) continue
            starPaint.alpha = alpha
            val x = contentRect.left + nx * contentRect.width()
            val y = contentRect.top + ny * contentRect.height()
            val size = (.34f + (i % 4) * .13f) * density
            canvas.drawCircle(x, y, size, starPaint)
            if (i % 8 == 0 && nearLight > .56f) {
                starPaint.strokeWidth = .42f * density
                canvas.drawLine(x - size * 2.5f, y, x + size * 2.5f, y, starPaint)
                canvas.drawLine(x, y - size * 2.5f, x, y + size * 2.5f, starPaint)
            }
        }
    }

    private fun drawGlare(canvas: Canvas, level: Int, activity: Float, radius: Float) {
        val gx = contentRect.left + contentRect.width() * (.5f + px * .42f)
        val gy = contentRect.top + contentRect.height() * (.5f + py * .42f)
        glarePaint.shader = RadialGradient(
            gx, gy, maxOf(contentRect.width(), contentRect.height()) * .62f,
            intArrayOf(0x78FFFFFF, 0x18FFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, .18f, 1f), Shader.TileMode.CLAMP
        )
        glarePaint.alpha = (18 + level * 4 + activity * 18).toInt().coerceAtMost(58)
        canvas.drawRoundRect(contentRect, radius, radius, glarePaint)
    }

    private fun drawInnerEdge(canvas: Canvas, radius: Float, level: Int) {
        if (level <= 0 || contentRect.width() <= 0f) return
        edgePaint.shader = LinearGradient(
            contentRect.left, contentRect.top, contentRect.right, contentRect.bottom,
            when (resolvedMaterial()) {
                HoloMaterial.GALAXY -> intArrayOf(0xFF60697D.toInt(), 0xFFE8ECF6.toInt(), 0xFF77849B.toInt(), 0xFF535D73.toInt())
                else -> intArrayOf(0x887D9695.toInt(), 0xCCEEF8F5.toInt(), 0xB88CA8B8.toInt(), 0x887D9695.toInt())
            }, null, Shader.TileMode.CLAMP
        )
        edgePaint.strokeWidth = if (level >= 4) 1.05f * density else .7f * density
        edgePaint.alpha = if (level >= 4) 185 else 128
        val inner = RectF(contentRect).apply { inset(edgePaint.strokeWidth * .5f, edgePaint.strokeWidth * .5f) }
        canvas.drawRoundRect(inner, radius, radius, edgePaint)
    }

    override fun onDetachedFromWindow() {
        stopAmbient()
        returnAnimator?.cancel()
        animate().cancel()
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (ambientMotion) startAmbient()
    }

    @TargetApi(33)
    private class AgslRenderer {
        private val shader = RuntimeShader(SOURCE)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { blendMode = BlendMode.SCREEN }

        fun draw(
            canvas: Canvas, rect: RectF, radius: Float, px: Float, py: Float, phase: Float,
            material: HoloMaterial, strength: Float
        ): Boolean = runCatching {
            shader.setFloatUniform("origin", rect.left, rect.top)
            shader.setFloatUniform("size", rect.width().coerceAtLeast(1f), rect.height().coerceAtLeast(1f))
            shader.setFloatUniform("pointer", px, py)
            shader.setFloatUniform("phase", phase)
            shader.setFloatUniform("style", when (material) {
                HoloMaterial.AUTO, HoloMaterial.AURORA -> 0f
                HoloMaterial.GALAXY -> 1f
            })
            shader.setFloatUniform("strength", strength.coerceIn(0f, 1f))
            paint.shader = shader
            canvas.drawRoundRect(rect, radius, radius, paint)
            true
        }.getOrDefault(false)

        companion object {
            private const val SOURCE = """
                uniform float2 origin;
                uniform float2 size;
                uniform float2 pointer;
                uniform float phase;
                uniform float style;
                uniform float strength;

                float hash21(float2 p) {
                    return fract(sin(dot(p, float2(127.1, 311.7))) * 43758.5453);
                }

                half4 main(float2 fragCoord) {
                    float2 uv = clamp((fragCoord - origin) / size, 0.0, 1.0);
                    float spectral = dot(uv, float2(0.72, 0.48)) + pointer.x * 0.30 - pointer.y * 0.16 + phase * 0.06;
                    float2 lightPos = float2(0.5, 0.5) + pointer * 0.38;
                    float glare = 1.0 - smoothstep(0.02, 0.48, distance(uv, lightPos));
                    float band = exp(-pow((fract(spectral) - 0.5) * 10.5, 2.0));
                    float3 pearl = mix(float3(0.30, 0.48, 0.50), float3(0.66, 0.72, 0.86), smoothstep(0.35, 0.65, uv.y));
                    float3 color = pearl * band * 0.62 + float3(glare * 0.34);
                    float alpha = 0.10 + band * 0.24 + glare * 0.16;

                    if (style > 0.5) {
                        float2 cells = uv * float2(22.0, 30.0);
                        float2 cell = floor(cells);
                        float2 local = fract(cells);
                        float n = hash21(cell);
                        float2 starPos = float2(n, hash21(cell + float2(19.0, 7.0)));
                        float star = (1.0 - smoothstep(0.01, 0.10, distance(local, starPos))) * step(0.82, n);
                        float twinkle = 0.55 + 0.45 * sin(phase * 8.0 + n * 20.0);
                        star *= twinkle * (0.18 + glare * 0.62);
                        color += float3(star * 0.72, star * 0.78, star * 0.92);
                        color = mix(color, color * float3(0.88, 0.94, 1.06), 0.14);
                        alpha += star * 0.18;
                    }

                    alpha = clamp(alpha * strength, 0.0, 0.22);
                    return half4(clamp(color, 0.0, 1.0), alpha);
                }
            """
        }
    }
}
