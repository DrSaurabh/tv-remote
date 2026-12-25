package app.tvremote

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button

/** Every screen is drawn on a sheet of this size, and the whole sheet is scaled to the space there is. */
const val WIDE = 800
const val HIGH = 1280

/** Colours of the agreed pictures. */
object Ink {
    val PAPER = Color.parseColor("#C7D1CE")
    val CARD = Color.parseColor("#EDF1EF")
    val BLACK = Color.parseColor("#111111")
    val WHITE = Color.WHITE
    val YELLOW = Color.parseColor("#FFD23F")
    val TEAL = Color.parseColor("#0E4A52")
    val GREEN = Color.parseColor("#1F6B3A")
    val RED = Color.parseColor("#C3161C")
    val WORDS = Color.parseColor("#0C4A1C")
    val EDGE = Color.parseColor("#4F5B58")
}

/** The two weights of the font. Loaded once. */
object Type {
    private var regular: Typeface? = null
    private var bold: Typeface? = null
    fun of(context: Context, heavy: Boolean): Typeface =
        if (heavy) bold ?: context.resources.getFont(R.font.atkinson_bold).also { bold = it }
        else regular ?: context.resources.getFont(R.font.atkinson_regular).also { regular = it }
}

/** Told when what stands under the finger has changed. */
interface Turning { fun turned() }

/**
 * A sheet of 800 by 1280 units, scaled as a whole to the largest size that fits, and centred.
 * One unit is one pixel inside, so the device's font size and display size change nothing.
 */
open class Sheet(context: Context) : ViewGroup(context) {
    private val inner = Inner(context)

    init { super.addView(inner) }

    fun <T : View> put(view: T, x: Double, y: Double, w: Double, h: Double): T {
        view.layoutParams = Place(x.toInt(), y.toInt(), (x + w).toInt() - x.toInt(), (y + h).toInt() - y.toInt())
        inner.addView(view)
        return view
    }
    fun <T : View> put(view: T, x: Int, y: Int, w: Int, h: Int): T = put(view, x.toDouble(), y.toDouble(), w.toDouble(), h.toDouble())
    /** Takes everything away, for the next page of the same screen. */
    fun clear() { inner.removeAllViews(); (context as? Turning)?.turned() }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec))
        inner.measure(MeasureSpec.makeMeasureSpec(WIDE, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(HIGH, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val scale = minOf((r - l) / WIDE.toFloat(), (b - t) / HIGH.toFloat())
        inner.pivotX = 0f
        inner.pivotY = 0f
        inner.scaleX = scale
        inner.scaleY = scale
        inner.layout(0, 0, WIDE, HIGH)
        inner.translationX = (r - l - WIDE * scale) / 2
        inner.translationY = (b - t - HIGH * scale) / 2
    }

    override fun shouldDelayChildPressedState() = false

    class Place(val x: Int, val y: Int, w: Int, h: Int) : LayoutParams(w, h)

    private class Inner(context: Context) : ViewGroup(context) {
        override fun shouldDelayChildPressedState() = false
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            for (i in 0 until childCount) getChildAt(i).run {
                measure(MeasureSpec.makeMeasureSpec(layoutParams.width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(layoutParams.height, MeasureSpec.EXACTLY))
            }
            setMeasuredDimension(WIDE, HIGH)
        }
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            for (i in 0 until childCount) getChildAt(i).run {
                val place = layoutParams as Place
                layout(place.x, place.y, place.x + place.width, place.y + place.height)
            }
        }
    }
}

/** A plain rounded panel behind other things. */
class Panel(context: Context, private val colour: Int, private val radius: Float) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colour }
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onDraw(canvas: Canvas) = canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, paint)
}

/** Words on the sheet. They wrap to the width given and never change size with the device's settings. */
class Words(
    context: Context, text: String, size: Float, heavy: Boolean = false, colour: Int = Ink.BLACK,
    private val centred: Boolean = false, private val spacing: Float = 1.35f, private val middle: Boolean = false,
) : View(context) {
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = size; color = colour; typeface = Type.of(context, heavy)
    }
    private var laid: StaticLayout? = null
    var text: String = text
        set(new) { if (new != field) { field = new; contentDescription = new; laid = null; invalidate() } }

    init { contentDescription = text }

    fun lay(width: Int): StaticLayout {
        val natural = paint.fontMetrics.run { descent - ascent }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(if (centred) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false).setLineSpacing(paint.textSize * spacing - natural, 1f).build()
    }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) { laid = null }

    override fun onDraw(canvas: Canvas) {
        val layout = laid ?: lay(width).also { laid = it }
        val natural = paint.fontMetrics.run { descent - ascent }
        val half = (paint.textSize * spacing - natural) / 2         // a web page puts half of the spacing above each line
        val high = paint.textSize * spacing * layout.lineCount
        canvas.translate(0f, half + if (middle) (height - high) / 2 else 0f)
        layout.draw(canvas)
    }
}

/** What stands on a button beside or instead of its word. Drawn in the units of the pictures. */
enum class Sign(val box: Float) {
    POWER(24f), PLUS(24f), MINUS(24f), UP(24f), DOWN(24f), LEFT(24f), RIGHT(24f), PAUSE(26f), PLAY(26f);

    fun draw(canvas: Canvas, paint: Paint) {
        fun stroke(width: Float) { paint.style = Paint.Style.STROKE; paint.strokeWidth = width; paint.strokeCap = Paint.Cap.ROUND }
        fun shape(vararg at: Float) {
            paint.style = Paint.Style.FILL
            canvas.drawPath(Path().apply { moveTo(at[0], at[1]); for (i in 2 until at.size step 2) lineTo(at[i], at[i + 1]); close() }, paint)
        }
        when (this) {
            POWER -> {
                stroke(2.6f)
                canvas.drawLine(12f, 3f, 12f, 12f, paint)
                canvas.drawArc(RectF(4f, 4.413f, 20f, 20.413f), 224.6f, -269.2f, false, paint)
            }
            PLUS -> { stroke(4f); canvas.drawLine(12f, 4f, 12f, 20f, paint); canvas.drawLine(4f, 12f, 20f, 12f, paint) }
            MINUS -> { stroke(4f); canvas.drawLine(4f, 12f, 20f, 12f, paint) }
            UP -> shape(12f, 5f, 21f, 18f, 3f, 18f)
            LEFT -> shape(5f, 12f, 18f, 3f, 18f, 21f)
            RIGHT -> shape(19f, 12f, 6f, 3f, 6f, 21f)
            DOWN -> shape(12f, 19f, 3f, 6f, 21f, 6f)
            PLAY -> shape(5f, 2f, 24f, 13f, 5f, 24f)
            PAUSE -> { shape(4f, 2f, 11f, 2f, 11f, 24f, 4f, 24f); shape(15f, 2f, 22f, 2f, 22f, 24f, 15f, 24f) }
        }
    }
}

/** How a button looks. [edge] is a border drawn inside, [signSize] the size of its sign. */
class Look(
    val fill: Int, val ink: Int, val size: Float = 38f, val radius: Float = 24f, val edge: Int = 0, val edgeWidth: Float = 0f,
    val signSize: Float = 0f, val signAbove: Boolean = false, val gap: Float = 0f,
)

/**
 * A real button for Android and TalkBack, drawn by us so that it looks the same everywhere.
 * It answers the finger at the touch, and acts when the finger lifts inside it. Holding does nothing more.
 */
@SuppressLint("ViewConstructor", "AppCompatCustomView")
class Knob(context: Context, words: String, private val look: Look, sign: Sign? = null, spoken: String = words, act: () -> Unit) : Button(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private var litUntil = 0L

    var words = words
        set(new) { if (new != field) { field = new; contentDescription = new; invalidate() } }
    var sign = sign
        set(new) { if (new != field) { field = new; invalidate() } }
    /** The button's work is going on: it looks faded until that has ended. */
    var resting = false
        set(new) { if (new != field) { field = new; stateDescriptionIs(if (new) "Please wait" else null); invalidate() } }

    init {
        background = null
        stateListAnimator = null
        contentDescription = spoken
        isLongClickable = false
        isHapticFeedbackEnabled = false
        setPadding(0, 0, 0, 0)
        minWidth = 0; minHeight = 0; minimumWidth = 0; minimumHeight = 0
        setOnClickListener {
            if (SystemClock.uptimeMillis() >= litUntil) lightUp()       // TalkBack or a keyboard, without a touch
            act()
        }
    }

    private fun stateDescriptionIs(what: String?) { if (android.os.Build.VERSION.SDK_INT >= 30) stateDescription = what }

    private fun lightUp() {
        litUntil = SystemClock.uptimeMillis() + LIT
        Buzz.short(context)
        invalidate()
        postDelayed({ invalidate() }, LIT + 1)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && isEnabled) lightUp()
        return super.onTouchEvent(event)
    }

    override fun drawableStateChanged() { super.drawableStateChanged(); invalidate() }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val lit = isPressed || SystemClock.uptimeMillis() < litUntil
        if (lit) canvas.scale(0.95f, 0.93f, w / 2, h / 2)
        val faded = resting || !isEnabled
        fill.style = Paint.Style.FILL
        fill.color = shade(look.fill, lit, faded)
        canvas.drawRoundRect(0f, 0f, w, h, look.radius, look.radius, fill)
        if (look.edgeWidth > 0) {
            val half = look.edgeWidth / 2
            fill.style = Paint.Style.STROKE; fill.strokeWidth = look.edgeWidth; fill.color = look.edge
            canvas.drawRoundRect(half, half, w - half, h - half, look.radius - half, look.radius - half, fill)
        }
        ink.color = if (faded) mix(look.ink, look.fill, 0.45f) else look.ink
        ink.typeface = Type.of(context, true)
        ink.textSize = look.size
        ink.style = Paint.Style.FILL
        val words = fitting(w - 16)
        val textWide = if (words.isEmpty() || (sign != null && look.gap == 0f)) 0f else ink.measureText(words)
        val metrics = ink.fontMetrics
        val textMiddle = -(metrics.ascent + metrics.descent) / 2
        val sign = sign
        if (sign == null) canvas.drawText(words, (w - textWide) / 2, h / 2 + textMiddle, ink)
        else if (textWide == 0f) sign(canvas, sign, (w - look.signSize) / 2, (h - look.signSize) / 2)
        else if (look.signAbove) {
            val line = look.size * 1.1f
            val top = (h - look.signSize - look.gap - line) / 2
            sign(canvas, sign, (w - look.signSize) / 2, top)
            canvas.drawText(words, (w - textWide) / 2, top + look.signSize + look.gap + line / 2 + textMiddle, ink)
        } else {
            val left = (w - look.signSize - look.gap - textWide) / 2
            sign(canvas, sign, left, (h - look.signSize) / 2)
            canvas.drawText(words, left + look.signSize + look.gap, h / 2 + textMiddle, ink)
        }
    }

    /** For the tests. */
    val fits: Boolean get() { ink.typeface = Type.of(context, true); ink.textSize = look.size; return sign != null || ink.measureText(words) <= width - 16 }

    /** Our own words always fit. A TV's name may not: then it is cut short, never drawn over the edge. */
    private fun fitting(room: Float): String {
        if (ink.measureText(words) <= room) return words
        return words.take(ink.breakText(words, true, room - ink.measureText("..."), null)).trimEnd() + "..."
    }

    private fun sign(canvas: Canvas, sign: Sign, x: Float, y: Float) {
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(look.signSize / sign.box, look.signSize / sign.box)
        sign.draw(canvas, ink)
        canvas.restore()
        ink.style = Paint.Style.FILL
    }

    /** Pressed: clearly lighter on a dark button, clearly darker on a light one. */
    private fun shade(colour: Int, lit: Boolean, faded: Boolean): Int {
        val base = if (faded) mix(colour, Ink.PAPER, 0.45f) else colour
        if (!lit) return base
        val light = Color.red(base) * 0.3 + Color.green(base) * 0.59 + Color.blue(base) * 0.11 > 140
        return if (light) mix(base, Color.BLACK, 0.3f) else mix(base, Color.WHITE, 0.4f)
    }

    private fun mix(from: Int, to: Int, part: Float) = Color.rgb(
        (Color.red(from) + (Color.red(to) - Color.red(from)) * part).toInt(),
        (Color.green(from) + (Color.green(to) - Color.green(from)) * part).toInt(),
        (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * part).toInt())

    private companion object { const val LIT = 150L }
}
