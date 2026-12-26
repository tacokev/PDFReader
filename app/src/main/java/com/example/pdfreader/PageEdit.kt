package com.example.pdfreader

/** Characters [start, end) of a paragraph: the part of it that is on one page. */
data class Part(val para: Int, val start: Int, val end: Int)

/** Characters [start, end) of an old paragraph that live on, from character [toStart] of new paragraph [toPara]. */
data class Kept(val para: Int, val start: Int, val end: Int, val toPara: Int, val toStart: Int)

/** Parts of a page, and the new paragraphs that take their place. Both are ranges of positions on the page. */
data class Hunk(val old: IntRange, val new: IntRange)

/** Changed paragraphs, and where the text that stayed has gone, so that marks and the reading place can follow it. */
class Rewrite(val paras: List<Para>, val kept: List<Kept>, val hunks: List<Hunk> = emptyList()) {
    /** The new place of a character, or of the first one after it that is still there. */
    fun place(para: Int, at: Int): Kept? {
        // Kept text is in reading order.
        var low = 0; var high = kept.size
        while (low < high) { val mid = (low + high) / 2; val k = kept[mid]; if (k.para < para || (k.para == para && k.end <= at)) low = mid + 1 else high = mid }
        val k = kept.getOrNull(low) ?: return null
        val skip = if (k.para == para) maxOf(0, at - k.start) else 0
        return k.copy(start = k.start + skip, toStart = k.toStart + skip)
    }

    fun marks(m: Marks) = Marks(
        m.bookmarks.mapNotNull { b -> place(b.para, b.start)?.takeIf { it.para == b.para }?.let { Bookmark(it.toPara, it.toStart) } }
            .distinct().sortedWith(compareBy({ it.para }, { it.start })),
        m.highlights.let { all ->
            val byPara = if (all.isEmpty()) emptyMap() else kept.groupBy { it.para }
            all.flatMap { h ->
                // A word changed in the middle of a highlight stays highlighted.
                byPara[h.para].orEmpty().filter { it.start < h.end && it.end > h.start }.groupBy { it.toPara }.map { (to, ks) ->
                    Highlight(to, ks.minOf { it.toStart + maxOf(0, h.start - it.start) }, ks.maxOf { it.toStart + minOf(h.end, it.end) - it.start }, h.color)
                }
            }.sortedWith(compareBy({ it.para }, { it.start }))
        })

    /** Chapters that began in text that is gone begin at what follows it, unless the next chapter does. */
    fun chapters(all: List<Chapter>, before: List<Para>): List<Chapter> = all.mapNotNull { c ->
        val k = place(c.para, 0) ?: return@mapNotNull null
        val renamed = k.para == c.para && before.getOrNull(c.para)?.text == c.title
        Chapter(if (renamed) paras[k.toPara].text else c.title, k.toPara)
    }.groupBy { it.para }.map { it.value.last() }

    companion object {
        /** Matches up equal paragraphs; what lies between them has changed. */
        fun hunks(old: List<String>, new: List<String>): List<Hunk> {
            val same = Array(old.size + 1) { IntArray(new.size + 1) }
            for (i in old.indices.reversed()) for (j in new.indices.reversed())
                same[i][j] = if (old[i] == new[j]) same[i + 1][j + 1] + 1 else maxOf(same[i + 1][j], same[i][j + 1])
            val out = ArrayList<Hunk>()
            fun gap(a0: Int, a1: Int, b0: Int, b1: Int) {
                if (a0 == a1 && b0 == b1) return
                if (a1 - a0 == b1 - b0) { for (n in 0 until a1 - a0) out += Hunk(a0 + n..a0 + n, b0 + n..b0 + n); return }
                // New paragraphs have no place on the page of their own, so they share a neighbour's.
                val back = if (a0 == a1 && a0 > 0) 1 else 0
                val on = if (a0 == a1 && a0 == 0 && old.isNotEmpty()) 1 else 0
                val last = out.lastOrNull()
                if (last != null && back == 1 && last.old.last >= a0 - 1) out[out.size - 1] = Hunk(last.old.first until a1, last.new.first until b1)
                else out += Hunk(a0 - back until a1 + on, b0 - back until b1 + on)
            }
            var i = 0; var j = 0; var a = 0; var b = 0
            while (i < old.size && j < new.size) when {
                old[i] == new[j] -> { gap(a, i, b, j); i++; j++; a = i; b = j }
                same[i + 1][j] >= same[i][j + 1] -> i++
                else -> j++
            }
            gap(a, old.size, b, new.size)
            return out
        }

        /** Puts [lines] in the place of [parts], which are all of the text on [page]. */
        fun replace(paras: List<Para>, page: Int, parts: List<Part>, lines: List<String>): Rewrite {
            val old = parts.map { paras[it.para].text.substring(it.start, it.end) }
            val hunks = hunks(old, lines)
            val from = parts.firstOrNull()?.para ?: paras.indexOfFirst { it.page > page }.let { if (it < 0) paras.size else it }
            val to = parts.lastOrNull()?.let { it.para + 1 } ?: from
            val out = ArrayList<Para>(paras.size + lines.size); val kept = ArrayList<Kept>(paras.size + lines.size)
            for (i in 0 until from) { out += paras[i]; kept += Kept(i, 0, paras[i].text.length, i, 0) }

            // The first paragraph may have begun on an earlier page, and the last may run on.
            val head = parts.firstOrNull()?.let { paras[it.para].text.substring(0, it.start) }.orEmpty()
            val tail = parts.lastOrNull()?.let { paras[it.para].text.substring(it.end) }.orEmpty()
            fun survives(n: Int) = lines.isNotEmpty() && hunks.none { n in it.old && it.new.isEmpty() }
            val joinHead = head.isNotEmpty() && survives(0)
            val joinTail = tail.isNotEmpty() && survives(old.size - 1)
            if (head.isNotEmpty()) {
                kept += Kept(from, 0, head.length, out.size, 0)
                if (!joinHead) { val t = head.trimEnd(); kept[kept.size - 1] = Kept(from, 0, t.length, out.size, 0); out += paras[from].copy(text = t) }
            }
            val places = lines.mapIndexed { n, t ->
                val joined = n == 0 && joinHead
                out += if (joined) paras[from].copy(text = head + t) else Para(t, page)
                (out.size - 1) to if (joined) head.length else 0
            }
            val changed = HashSet<Int>()
            for (h in hunks) { changed += h.old; keep(parts, old, lines, places, h, kept) }
            var shift = 0
            for (n in old.indices) {
                if (n in changed) { hunks.find { it.old.last == n }?.let { shift = it.new.last + 1 }; continue }
                val (p, at) = places[shift]
                kept += Kept(parts[n].para, parts[n].start, parts[n].end, p, at)
                if (paras[parts[n].para].heading) out[p] = out[p].copy(heading = true)
                shift++
            }
            if (tail.isNotEmpty()) {
                val last = parts.last()
                if (joinTail) {
                    kept += Kept(last.para, last.end, last.end + tail.length, out.size - 1, out.last().text.length)
                    out[out.size - 1] = out.last().let { it.copy(text = it.text + tail) }
                } else {
                    val t = tail.trimStart()
                    kept += Kept(last.para, last.end + tail.length - t.length, last.end + tail.length, out.size, 0)
                    out += Para(t, page + 1)
                }
            }
            for (i in to until paras.size) { kept += Kept(i, 0, paras[i].text.length, out.size, 0); out += paras[i] }
            return Rewrite(out, kept.filter { it.end > it.start }.sortedWith(compareBy({ it.para }, { it.start })), hunks)
        }

        /** Within changed paragraphs, the text before and after the change is still the same. */
        private fun keep(parts: List<Part>, old: List<String>, lines: List<String>, places: List<Pair<Int, Int>>, h: Hunk, kept: MutableList<Kept>) {
            val a = h.old.joinToString("\n") { old[it] }; val b = h.new.joinToString("\n") { lines[it] }
            val start = a.commonPrefixWith(b).length
            val end = minOf(a.commonSuffixWith(b).length, a.length - start, b.length - start)
            for ((from, to, move) in listOf(Triple(0, start, 0), Triple(a.length - end, a.length, b.length - a.length))) {
                var x = 0
                for (o in h.old) {
                    var y = 0
                    for (n in h.new) {
                        val s = maxOf(from, x, y - move); val e = minOf(to, x + old[o].length, y + lines[n].length - move)
                        if (e > s) kept += Kept(parts[o].para, parts[o].start + s - x, parts[o].start + e - x, places[n].first, places[n].second + s + move - y)
                        y += lines[n].length + 1
                    }
                    x += old[o].length + 1
                }
            }
        }

        /** Takes out a page with its text; the pages after it move up. */
        fun remove(paras: List<Para>, page: Int, parts: List<Part>): Rewrite =
            replace(paras, page, parts, emptyList()).let { r -> Rewrite(r.paras.map { if (it.page > page) it.copy(page = it.page - 1) else it }, r.kept) }
    }
}
