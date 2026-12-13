package app.yomu.core

/**
 * Finds the panels on a comic page by cutting along the empty gutters between them
 * (recursive XY-cut). Works on a small greyscale copy of the page; returns the panels in
 * reading order as fractions of the page (0..1), or an empty list when the page has no
 * clear panels (splash pages, webtoon strips).
 */
object Panels {

    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width get() = right - left
        val height get() = bottom - top
    }

    private class Area(val x0: Int, val y0: Int, val x1: Int, val y1: Int) {
        val w get() = x1 - x0
        val h get() = y1 - y0
    }

    /**
     * [lum] = brightness 0..255 per pixel, row by row ([w] × [h]).
     * [rtl] = Japanese order: panels side by side are read right to left.
     */
    fun detect(lum: IntArray, w: Int, h: Int, rtl: Boolean): List<Box> {
        if (w < 16 || h < 16) return emptyList()
        val bg = background(lum, w, h)
        val gutter = BooleanArray(lum.size) { kotlin.math.abs(lum[it] - bg) < 40 }
        val out = mutableListOf<Area>()
        cut(gutter, w, trim(gutter, w, Area(0, 0, w, h)) ?: return emptyList(), rtl, 0, out)
        val minArea = w * h * 0.025
        val panels = out.filter { it.w * it.h >= minArea && it.w >= w * 0.08 && it.h >= h * 0.05 }
        if (panels.size < 2) return emptyList()
        return panels.map { Box(it.x0.toFloat() / w, it.y0.toFloat() / h, it.x1.toFloat() / w, it.y1.toFloat() / h) }
    }

    /** The page colour: what most border pixels are (white pages, sometimes black). */
    private fun background(lum: IntArray, w: Int, h: Int): Int {
        val border = ArrayList<Int>()
        for (x in 0 until w) {
            border += lum[x]
            border += lum[(h - 1) * w + x]
        }
        for (y in 0 until h) {
            border += lum[y * w]
            border += lum[y * w + w - 1]
        }
        border.sort()
        return border[border.size / 2]
    }

    private fun rowEmpty(g: BooleanArray, w: Int, a: Area, y: Int): Boolean {
        var hits = 0
        for (x in a.x0 until a.x1) if (!g[y * w + x]) hits++
        return hits <= a.w * 0.02
    }

    private fun colEmpty(g: BooleanArray, w: Int, a: Area, x: Int): Boolean {
        var hits = 0
        for (y in a.y0 until a.y1) if (!g[y * w + x]) hits++
        return hits <= a.h * 0.02
    }

    /** Shrinks an area to its content; null if it is empty. */
    private fun trim(g: BooleanArray, w: Int, a: Area): Area? {
        var y0 = a.y0
        var y1 = a.y1
        var x0 = a.x0
        var x1 = a.x1
        while (y0 < y1 && rowEmpty(g, w, Area(x0, y0, x1, y1), y0)) y0++
        while (y1 > y0 && rowEmpty(g, w, Area(x0, y0, x1, y1), y1 - 1)) y1--
        while (x0 < x1 && colEmpty(g, w, Area(x0, y0, x1, y1), x0)) x0++
        while (x1 > x0 && colEmpty(g, w, Area(x0, y0, x1, y1), x1 - 1)) x1--
        return if (x1 - x0 < 2 || y1 - y0 < 2) null else Area(x0, y0, x1, y1)
    }

    /** Splits [a] at empty rows (horizontal = true) or columns; null if there is no gutter. */
    private fun split(g: BooleanArray, w: Int, a: Area, horizontal: Boolean): List<Area>? {
        val from = if (horizontal) a.y0 else a.x0
        val to = if (horizontal) a.y1 else a.x1
        val minGap = 2
        val parts = mutableListOf<Area>()
        var start = from
        var i = from
        while (i < to) {
            val empty = if (horizontal) rowEmpty(g, w, a, i) else colEmpty(g, w, a, i)
            if (empty) {
                var j = i
                while (j < to && (if (horizontal) rowEmpty(g, w, a, j) else colEmpty(g, w, a, j))) j++
                if (j - i >= minGap && i > start) {
                    parts += if (horizontal) Area(a.x0, start, a.x1, i) else Area(start, a.y0, i, a.y1)
                    start = j
                }
                i = j
            } else {
                i++
            }
        }
        if (start < to) parts += if (horizontal) Area(a.x0, start, a.x1, to) else Area(start, a.y0, to, a.y1)
        val trimmed = parts.mapNotNull { trim(g, w, it) }
        return if (trimmed.size > 1) trimmed else null
    }

    private fun cut(g: BooleanArray, w: Int, a: Area, rtl: Boolean, depth: Int, out: MutableList<Area>) {
        if (depth > 6) {
            out += a
            return
        }
        // Rows first (top to bottom), then panels side by side within a row.
        split(g, w, a, horizontal = true)?.let { rows ->
            rows.forEach { cut(g, w, it, rtl, depth + 1, out) }
            return
        }
        split(g, w, a, horizontal = false)?.let { cols ->
            (if (rtl) cols.reversed() else cols).forEach { cut(g, w, it, rtl, depth + 1, out) }
            return
        }
        out += a
    }

    /** Panels of a page picture (scaled down first, so this takes a few milliseconds). */
    fun fromBitmap(bitmap: android.graphics.Bitmap, rtl: Boolean): List<Box> {
        val w = 180
        val h = (bitmap.height.toFloat() / bitmap.width * w).toInt().coerceIn(16, 1200)
        val small = android.graphics.Bitmap.createScaledBitmap(bitmap, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== bitmap) small.recycle()
        val lum = IntArray(px.size) { i ->
            val c = px[i]
            (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
        }
        return detect(lum, w, h, rtl)
    }
}
