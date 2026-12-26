package com.example.pdfreader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * New text drawn over old text on a page; the PDF itself is left as it was.
 * [covers] hide the old text and [areas] hold the new. [size] and [pitch], the height of the letters and of a line,
 * are fractions of the page's width, and [aspect] is the page's height divided by its width.
 */
data class Patch(val covers: List<Box>, val areas: List<Box>, val text: String, val size: Float, val pitch: Float,
    val style: Int, val center: Boolean, val paper: Int, val ink: Int, val aspect: Float) {

    fun encode(): JSONObject = JSONObject().put("covers", boxes(covers)).put("areas", boxes(areas)).put("text", text).put("size", size.toDouble())
        .put("pitch", pitch.toDouble()).put("style", style).put("center", center).put("paper", paper).put("ink", ink).put("aspect", aspect.toDouble())

    companion object {
        private fun boxes(l: List<Box>) = JSONArray().apply { l.forEach { b -> put(JSONArray().put(b.left.toDouble()).put(b.top.toDouble()).put(b.right.toDouble()).put(b.bottom.toDouble())) } }
        private fun boxes(a: JSONArray) = List(a.length()) { i -> a.getJSONArray(i).let { b -> List(4) { b.getDouble(it).toFloat() } }.let { (l, t, r, b) -> Box(l, t, r, b) } }
        fun decode(o: JSONObject): Patch {
            fun f(name: String) = o.getDouble(name).toFloat()
            return Patch(boxes(o.getJSONArray("covers")), boxes(o.getJSONArray("areas")), o.getString("text"), f("size"), f("pitch"),
                o.getInt("style"), o.getBoolean("center"), o.getInt("paper"), o.getInt("ink"), f("aspect"))
        }
    }
}

/** Lays out and paints [Patch]es. */
object PageInk {
    const val SANS = 1
    const val BOLD = 2
    const val ITALIC = 4
    /** Text is laid out on a page this many units wide, so that lines break alike in a thumbnail and in print. */
    private const val WIDTH = 1000f
    private const val BASELINE = 0.78f

    private fun layout(p: Patch): StaticLayout {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
            color = p.ink
            textSize = p.size * WIDTH
            typeface = Typeface.create(if (p.style and SANS != 0) Typeface.SANS_SERIF else Typeface.SERIF,
                (if (p.style and BOLD != 0) Typeface.BOLD else 0) or (if (p.style and ITALIC != 0) Typeface.ITALIC else 0))
        }
        val m = paint.fontMetricsInt
        return StaticLayout.Builder.obtain(p.text, 0, p.text.length, paint, maxOf(1, (p.areas.minOf { it.right - it.left } * WIDTH).toInt()))
            .setIncludePad(false).setUseLineSpacingFromFallbacks(false).setLineSpacing(p.pitch * WIDTH - (m.descent - m.ascent), 1f)
            .setAlignment(if (p.center) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL).build()
    }

    private fun capacity(p: Patch, a: Box) = (((a.bottom - a.top) * p.aspect - p.size) / p.pitch + 1.02f).toInt().coerceAtLeast(1)

    /** Shares the lines out over the areas: calls [use] with the lines, and how far right and down they go. */
    private inline fun flow(p: Patch, l: StaticLayout, use: (IntRange, Float, Float) -> Unit) {
        var line = 0
        p.areas.forEachIndexed { i, a ->
            if (line >= l.lineCount) return
            val end = if (i == p.areas.size - 1) l.lineCount else minOf(l.lineCount, line + capacity(p, a))
            use(line until end, a.left * WIDTH, (a.top * p.aspect + p.size * BASELINE) * WIDTH - l.getLineBaseline(line))
            line = end
        }
    }

    /** Makes the letters smaller, if need be, until the text fits its areas. */
    fun fit(p: Patch): Patch {
        if (p.text.isEmpty() || p.areas.isEmpty()) return p
        var q = p
        while (layout(q).lineCount > q.areas.sumOf { capacity(q, it) } && q.size > p.size * 0.35f) q = q.copy(size = q.size * 0.96f, pitch = q.pitch * 0.96f)
        return q
    }

    fun draw(b: Bitmap, patches: List<Patch>) {
        val canvas = Canvas(b)
        for (p in patches) {
            val paper = Paint().apply { color = p.paper }
            for (c in p.covers) canvas.drawRect(c.left * b.width, c.top * b.height, c.right * b.width, c.bottom * b.height, paper)
            if (p.text.isEmpty() || p.areas.isEmpty()) continue
            val l = layout(p)
            canvas.save()
            canvas.scale(b.width / WIDTH, b.height / (WIDTH * p.aspect))
            flow(p, l) { lines, x, y ->
                canvas.save()
                canvas.translate(x, y)
                canvas.clipRect(-WIDTH, l.getLineTop(lines.first).toFloat(), WIDTH * 2, l.getLineTop(lines.last + 1) + p.size * WIDTH * 0.3f)
                l.draw(canvas)
                canvas.restore()
            }
            canvas.restore()
        }
    }

    /** The page's letters once the patches are on it. */
    fun apply(base: PageText, patches: List<Patch>) = patches.fold(base) { t, p ->
        fun gone(b: Box): Boolean { val x = (b.left + b.right) / 2; val y = (b.top + b.bottom) / 2; return p.covers.any { x in it.left..it.right && y in it.top..it.bottom } }
        val hidden = BooleanArray(t.letters.length) { t.boxes[it].let { b -> b.right > b.left && gone(b) } }
        val at = hidden.indexOfFirst { it }.let { if (it < 0) hidden.size else it }
        val new = letters(p)
        val letters = StringBuilder(); val boxes = ArrayList<Box>(); val styles = ArrayList<Int>(); val others = ArrayList<Pair<Int, Box>>()
        val moved = IntArray(hidden.size + 1)
        for (i in 0..hidden.size) {
            if (i == at) {
                new.others.forEach { (n, b) -> others += (letters.length + n) to b }
                letters.append(new.letters); boxes += new.boxes; repeat(new.boxes.size) { styles += p.style }
            }
            moved[i] = letters.length
            if (i < hidden.size && !hidden[i]) { letters.append(t.letters[i]); boxes += t.boxes[i]; styles += t.styles.getOrElse(i) { 0 } }
        }
        t.others.forEach { (n, b) -> if (!gone(b)) others += moved[n.coerceIn(moved.indices)] to b }
        PageText(letters.toString(), boxes, others.sortedBy { it.first }, styles)
    }

    private fun letters(p: Patch): PageText {
        if (p.text.isEmpty() || p.areas.isEmpty()) return PageText("", emptyList())
        val l = layout(p)
        val letters = StringBuilder(); val boxes = ArrayList<Box>(); val others = ArrayList<Pair<Int, Box>>()
        flow(p, l) { lines, x, y ->
            for (line in lines) {
                val end = l.getLineVisibleEnd(line)
                val base = (l.getLineBaseline(line) + y) / WIDTH
                var i = l.getLineStart(line)
                while (i < end) {
                    val n = Character.charCount(p.text.codePointAt(i))
                    val a = l.getPrimaryHorizontal(i)
                    val b = if (i + n < end) l.getPrimaryHorizontal(i + n) else if (l.getParagraphDirection(line) < 0) l.getLineLeft(line) else l.getLineRight(line)
                    val box = Box((minOf(a, b) + x) / WIDTH, (base - p.size * BASELINE) / p.aspect, (maxOf(a, b) + x) / WIDTH, (base + p.size * (1 - BASELINE)) / p.aspect)
                    val plain = PageMatcher.plain(p.text.substring(i, i + n))
                    if (plain.isNotEmpty()) { letters.append(plain); repeat(plain.length) { boxes += box } }
                    else if (!p.text[i].isWhitespace()) others += letters.length to box
                    i += n
                }
            }
        }
        return PageText(letters.toString(), boxes, others)
    }

    /** A patch that writes [text] where [pieces] of the page's text are now; [page] is a picture of it. Null if there is no such place. */
    fun patch(t: PageText, pieces: List<PageMatcher.Piece>, text: String, page: Bitmap): Patch? {
        val aspect = page.height.toFloat() / page.width
        val own = pieces.flatMapTo(HashSet()) { it.at until it.at + it.length }
        fun level(a: Box, b: Box) = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top) > 0.4f * minOf(a.bottom - a.top, b.bottom - b.top)
        val boxes = pieces.flatMap { t.boxes.subList(it.at, it.at + it.length) }.filter { it.right > it.left && it.bottom > it.top }
        if (boxes.isEmpty()) {
            if (t.letters.isNotEmpty()) return null
            // An empty page: write at the top, in the size of a usual book.
            val (paper, ink) = colors(page, listOf(Box(0f, 0f, 1f, 1f)))
            return fit(Patch(emptyList(), listOf(Box(0.1f, 0.08f, 0.9f, 0.95f)), text, 0.021f, 0.031f, 0, false, paper, ink, aspect))
        }
        val lines = PageMatcher.lines(boxes)
        // Punctuation at either end belongs to the text when it is on the same line.
        val signs = t.others.filter { (n, b) ->
            pieces.any { p ->
                n > p.at && n < p.at + p.length || n == p.at && t.boxes[p.at].let { level(it, b) && b.left < it.left } ||
                    n == p.at + p.length && t.boxes[n - 1].let { level(it, b) && b.right > it.right }
            }
        }.map { it.second }
        fun median(l: List<Float>) = l.sorted()[l.size / 2]
        val size = median(lines.map { it.bottom - it.top }) * aspect
        val rest = PageMatcher.lines(t.boxes.filterIndexed { i, _ -> i !in own })
        fun over(a: Box, b: Box) = a.left < b.right && b.left < a.right
        // Recognised letters are measured roughly and small signs missed, so cover a little more where no other text is.
        val covers = (lines + signs).map { b ->
            val near = rest.filter { it.top < b.bottom && it.bottom > b.top }
            val high = size * 0.15f / aspect
            Box(maxOf(b.left - size * 0.4f, minOf(b.left, near.filter { it.right <= b.left + size * 0.2f }.maxOfOrNull { it.right } ?: 0f)),
                maxOf(b.top - high, minOf(b.top, rest.filter { over(it, b) && it.bottom <= b.top + high }.maxOfOrNull { it.bottom } ?: 0f)),
                minOf(b.right + size * 0.4f, maxOf(b.right, near.filter { it.left >= b.right - size * 0.2f }.minOfOrNull { it.left } ?: 1f)),
                minOf(b.bottom + high, maxOf(b.bottom, rest.filter { over(it, b) && it.top >= b.bottom - high }.minOfOrNull { it.top } ?: 1f)))
        }

        // A line above the last one starts a new column.
        val areas = ArrayList<Box>(); val steps = ArrayList<Float>()
        var last: Box? = null
        for (b in lines) {
            val before = last
            if (before == null || b.top < before.top && !level(before, b)) areas += b
            else {
                areas[areas.size - 1] = areas.last().with(b)
                if (!level(before, b)) steps += (b.top - before.top) * aspect
            }
            last = b
        }
        val pitch = (if (steps.isEmpty()) size * 1.25f else median(steps)).coerceIn(size, size * 2.2f)

        // Room beside and below that no other text uses.
        val all = rest + lines
        val left = all.minOf { it.left }; val right = all.maxOf { it.right }
        val only = areas.singleOrNull()?.takeIf { steps.size < 2 }
        val center = only != null && only.left - left > 0.04f && abs(only.left - left - (right - only.right)) < 0.03f
        val rtl = text.any { Character.getDirectionality(it) in listOf(Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC) }
        if (only != null && !rtl) {
            val beside = rest.filter { it.top < only.bottom && it.bottom > only.top }
            if (!center) {
                val limit = beside.filter { it.left >= only.right }.minOfOrNull { it.left - size } ?: 1f
                // With one column, text may run up to a margin like the one on the left.
                val columns = rest.any { it.left >= only.right || it.right <= only.left }
                val column = maxOf(rest.filter { over(it, only) }.maxOfOrNull { it.right } ?: right, if (columns) 0f else 1 - left)
                areas[0] = only.copy(right = maxOf(only.right, minOf(column, limit)))
            } else if (beside.isEmpty()) areas[0] = only.copy(left = left, right = right)
        }
        val end = areas.last()
        val floor = rest.filter { over(it, end) && it.top > end.top && it.bottom > end.bottom }.minOfOrNull { it.top - size * 0.2f / aspect } ?: 0.96f
        areas[areas.size - 1] = end.copy(bottom = maxOf(end.bottom, floor))
        // A hair of slack, so that a full line isn't broken for a rounding error.
        for (i in areas.indices) areas[i] = areas[i].copy(right = areas[i].right + size * 0.3f)

        val style = pieces.flatMap { p -> (p.at until p.at + p.length).map { t.styles.getOrElse(it) { 0 } } }.groupingBy { it }.eachCount().maxBy { it.value }.key
        val (paper, ink) = colors(page, covers)
        return fit(Patch(covers, areas, text, size, pitch, style, center, paper, ink, aspect))
    }

    /** The colour of the paper, which is the most common one around the letters, and of the ink, which differs most from it. */
    private fun colors(b: Bitmap, boxes: List<Box>): Pair<Int, Int> {
        val seen = HashMap<Int, IntArray>()
        val row = IntArray(b.width)
        fun key(c: Int) = (Color.red(c) shr 3 shl 10) or (Color.green(c) shr 3 shl 5) or (Color.blue(c) shr 3)
        for (r in boxes) {
            val x0 = (r.left * b.width).toInt().coerceIn(0, b.width - 1); val x1 = (r.right * b.width).toInt().coerceIn(x0 + 1, b.width)
            for (y in (r.top * b.height).toInt().coerceIn(0, b.height - 1) until (r.bottom * b.height).toInt().coerceIn(0, b.height)) {
                b.getPixels(row, 0, b.width, x0, y, x1 - x0, 1)
                for (i in 0 until x1 - x0) seen.getOrPut(key(row[i])) { intArrayOf(0, row[i]) }[0]++
            }
        }
        val paper = seen.values.maxByOrNull { it[0] }?.get(1) ?: Color.WHITE
        fun far(c: Int) = abs(Color.red(c) - Color.red(paper)) + abs(Color.green(c) - Color.green(paper)) + abs(Color.blue(c) - Color.blue(paper))
        val ink = seen.values.maxOfOrNull { far(it[1]) }?.let { d -> seen.values.first { far(it[1]) == d }[1] }
        return paper to (ink?.takeIf { far(it) > 120 } ?: if (Color.luminance(paper) > 0.4f) Color.BLACK else Color.WHITE)
    }
}
