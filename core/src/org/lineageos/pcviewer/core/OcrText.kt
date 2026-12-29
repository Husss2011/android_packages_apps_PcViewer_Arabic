package org.lineageos.pcviewer.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** A word's box in the picture's pixels: left, top, right, bottom. */
data class WordBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun contains(x: Float, y: Float) = x in left..right && y in top..bottom

    fun spansRow(y: Float) = y in top..bottom

    /** 0 inside, else how far the point is from the nearest edge. */
    fun distanceTo(x: Float, y: Float): Float = hypot(gap(x, left, right), gap(y, top, bottom))

    fun horizontalDistanceTo(x: Float): Float = gap(x, left, right)

    private fun gap(value: Float, low: Float, high: Float): Float = max(0f, max(low - value, value - high))
}

/**
 * A word the text recognition found, in the page's reading order: its text, its box, and the block, paragraph
 * and line it belongs to (numbers that only grow along the page).
 */
data class OcrWord(val text: String, val box: WordBox, val block: Int, val paragraph: Int, val line: Int)

/** The words of one picture of [width] x [height] pixels (the bitmap that was read). */
data class OcrPage(val words: List<OcrWord>, val width: Int, val height: Int) {
    val isEmpty: Boolean get() = words.isEmpty()

    val allText: String get() = textOf(WordRange(0, words.lastIndex))

    /** The word under the point, if any. */
    fun wordAt(x: Float, y: Float): Int? = words.indexOfFirst { it.box.contains(x, y) }.takeIf { it >= 0 }

    /**
     * The word a drag reaches at the point: the closest one on the row under it, else the closest one on the page,
     * so dragging past a line's end or into a margin keeps selecting.
     */
    fun nearestWord(x: Float, y: Float): Int? {
        if (words.isEmpty()) return null
        val row = words.indices.filter { words[it].box.spansRow(y) }
        if (row.isNotEmpty()) return row.minBy { words[it].box.horizontalDistanceTo(x) }
        return words.indices.minBy { words[it].box.distanceTo(x, y) }
    }

    /** The words of [range] as text: spaces within a line, a new line between lines, a blank line between paragraphs. */
    fun textOf(range: WordRange): String {
        if (words.isEmpty()) return ""
        val first = range.first.coerceIn(0, words.lastIndex)
        val last = range.last.coerceIn(0, words.lastIndex)
        return buildString {
            (first..last).forEach { index ->
                if (index > first) append(separatorBetween(words[index - 1], words[index]))
                append(words[index].text)
            }
        }
    }

    private fun separatorBetween(before: OcrWord, after: OcrWord): String = SEPARATORS.first { (isMatch, _) -> isMatch(before, after) }.second

    companion object {
        /** Checked in order: the first rule that matches gives the separator. */
        private val SEPARATORS: List<Pair<(OcrWord, OcrWord) -> Boolean, String>> = listOf(
            { a: OcrWord, b: OcrWord -> a.block != b.block || a.paragraph != b.paragraph } to "\n\n",
            { a: OcrWord, b: OcrWord -> a.line != b.line } to "\n",
            { _: OcrWord, _: OcrWord -> true } to " ",
        )
    }
}

/** Selected words, from the one the drag started on ([anchor]) to the one it reached ([focus]), in reading order. */
data class WordRange(val anchor: Int, val focus: Int) {
    val first: Int get() = min(anchor, focus)
    val last: Int get() = max(anchor, focus)

    operator fun contains(index: Int) = index in first..last
}

/**
 * The text recognition's answer, one word per line: block, paragraph, line, left, top, right, bottom (pixels of the
 * bitmap it read) and the word, separated by tabs. [scale] is how much the bitmap was enlarged before reading:
 * boxes are divided by it so they fit the picture's own bitmap.
 */
object OcrResults {
    private const val FIELDS = 8

    fun parse(text: String, scale: Float, width: Int, height: Int): OcrPage {
        val words = text.lineSequence().mapNotNull { parseLine(it, scale) }.toList()
        return OcrPage(words, width, height)
    }

    private fun parseLine(line: String, scale: Float): OcrWord? {
        val fields = line.split('\t', limit = FIELDS)
        if (fields.size != FIELDS) return null
        val numbers = fields.take(FIELDS - 1).map { it.toIntOrNull() ?: return null }
        val word = fields.last().trim().takeIf { it.isNotEmpty() } ?: return null
        val box = WordBox(numbers[3] / scale, numbers[4] / scale, numbers[5] / scale, numbers[6] / scale)
        return OcrWord(word, box, numbers[0], numbers[1], numbers[2])
    }
}

/**
 * How much to enlarge a picture before reading it: screenshots have small letters, which the recognition reads
 * better twice as large; very large pictures are shrunk so reading stays quick and memory stays low.
 */
object OcrScale {
    private const val SMALL_SIDE = 2000
    private const val MAX_SIDE = 5000

    fun factorFor(width: Int, height: Int): Float {
        val longer = max(width, height).coerceAtLeast(1)
        val wanted = 2f.takeIf { longer < SMALL_SIDE } ?: 1f
        return min(wanted, MAX_SIDE.toFloat() / longer)
    }
}

/** One language file of tessdata_fast (Apache-2.0), pinned to a commit and checked by size and SHA-256. */
data class OcrLanguage(val code: String, val bytes: Long, val sha256: String) {
    val fileName: String get() = "$code.traineddata"
    val url: String get() = "${OcrLanguages.BASE_URL}/$fileName"
}

object OcrLanguages {
    const val COMMIT = "87416418657359cb625c412a48b6e1d6d41c29bd"
    const val BASE_URL = "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/$COMMIT"

    val ALL = listOf(
        OcrLanguage("eng", 4_113_088, "7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2"),
        OcrLanguage("por", 1_982_756, "c4932b937207a9514b7514d518b931a99938c02a28a5a5a553f8599ed58b7deb"),
    )

    val totalBytes: Long get() = ALL.sumOf { it.bytes }

    /** The language list Tesseract takes: "eng+por". */
    fun codesOf(languages: List<OcrLanguage>): String = languages.joinToString("+") { it.code }

    /** Megabytes for the download question, rounded to the nearest (at least 1). */
    fun megabytes(bytes: Long): Int = ((bytes + MEGABYTE / 2) / MEGABYTE).toInt().coerceAtLeast(1)

    private const val MEGABYTE = 1_000_000L
}

/**
 * Maps between the picture's pixels and the viewport (points measured from its centre), the same way the picture
 * pane draws: translate by the offset, turn by the rotation, scale, and centre the picture.
 */
object ImageMapping {
    private val TURNS = mapOf(0 to (1f to 0f), 90 to (0f to 1f), 180 to (-1f to 0f), 270 to (0f to -1f))

    fun toViewport(transform: ImageTransform, x: Float, y: Float): Point2 {
        val (cos, sin) = TURNS.getValue(transform.rotation)
        val px = (x - transform.content.width / 2) * transform.scale
        val py = (y - transform.content.height / 2) * transform.scale
        return Point2(px * cos - py * sin + transform.offset.x, px * sin + py * cos + transform.offset.y)
    }

    fun toImage(transform: ImageTransform, point: Point2): Point2 {
        val (cos, sin) = TURNS.getValue(transform.rotation)
        val dx = (point.x - transform.offset.x) / transform.scale
        val dy = (point.y - transform.offset.y) / transform.scale
        return Point2(dx * cos + dy * sin + transform.content.width / 2, -dx * sin + dy * cos + transform.content.height / 2)
    }

    /** A box of the picture as the axis-aligned rectangle it covers in the viewport (rotations are quarter turns). */
    fun boxToViewport(transform: ImageTransform, box: WordBox): WordBox {
        val a = toViewport(transform, box.left, box.top)
        val b = toViewport(transform, box.right, box.bottom)
        return WordBox(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y))
    }

    /** True when [a] and [b] are within [slop] pixels: a press that did not move is a click. */
    fun isClick(a: Point2, b: Point2, slop: Float): Boolean = abs(a.x - b.x) <= slop && abs(a.y - b.y) <= slop
}
