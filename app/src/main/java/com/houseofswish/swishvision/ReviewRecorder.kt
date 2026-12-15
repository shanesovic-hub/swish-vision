package com.houseofswish.swishvision

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.houseofswish.swishvision.core.Box
import com.houseofswish.swishvision.core.Detection
import com.houseofswish.swishvision.core.Phase
import com.houseofswish.swishvision.core.Result
import com.houseofswish.swishvision.core.Roi
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FileWriter
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Keeps a lightweight record of what the camera and tracker saw, so wrong calls can be reviewed.
 *
 * - frames.jsonl: every analysed frame (rim, search area, every ball/hoop detection, tracker phase, call),
 *   plus a few times a second the people in the whole frame ("pp", found at time "pt") to learn shot spots
 * - events.jsonl: every call and every player correction (+Make, +Miss, Undo, Wrong call, shot type)
 * - NNN_<event>.jpg: a picture sheet of the ~2 s around each call / correction, each tile showing what
 *   the detector saw (ball circles, rim box) and what the tracker was thinking
 *
 * - train/<t>.jpg: full-size pictures of exactly what the detector looked at (its 640 x 640 input),
 *   ~7 a second around each shot, more around the player's corrections. Used to train the detector on
 *   this hoop. <t> matches the frame's "t" in frames.jsonl. Size-capped.
 *
 * - rim/NNN_<event>.jpg: close-ups of the rim and net, cut from the full-resolution camera picture
 *   (not the detector's smaller input), every analysed frame from ~1.2 s before each call to ~0.8 s after
 *   (5 s before a shot the player added). The net moving is what tells a make from a ball rolling off the
 *   front of the rim, and the sheets above are too small to show it. rim.jsonl lists each strip's frame
 *   times and crop boxes. Size-capped.
 *
 * - nocall: a "possible shot" the tracker started on (ball came up to the rim) but never called. It gets a
 *   sheet NNN_nocall.jpg and a rim close-up like a call, so shots the app misses can be reviewed too.
 * - timeline/NNN.jpg: two small pictures of the whole scene a second (60 to a sheet), timeline.jsonl lists
 *   each tile's time. Lets every attempt be counted, including ones the camera never saw near the rim.
 * - net.jsonl: net-movement measurements after each call and possible shot (shadow only, never used for calls).
 * - perf.jsonl: every 10 s, how fast the phone is keeping up, battery, heat and memory.
 *
 * No video is kept. When the session ends everything goes to Downloads/SwishVision as two zips:
 * swishvision-review_<date>.zip (the record, sheets and rim close-ups) and swishvision-train_<date>.zip (the pictures).
 * All methods must be called on the analysis thread.
 */
class ReviewRecorder(private val dir: File) {

    private class Thumb(val t: Long, val bmp: Bitmap, val phase: Phase, val nBalls: Int)
    private class Pic(val t: Long, val jpg: ByteArray)
    private class PicWindow(val id: Int, val until: Long, var fix: Boolean)
    private class RimPic(val t: Long, val jpg: ByteArray, val crop: Rect)
    private class RimClip(val id: Int, var label: String, val t0: Long, val until: Long, val pics: ArrayList<RimPic>)
    private class Capture(
        val id: Int,
        var label: String,
        val shotType: String,
        val t0: Long,
        val until: Long,
        val tiles: ArrayList<Thumb>,
        val scene: Bitmap?,
    )

    companion object {
        private const val TILE = 180
        private const val RING_MS = 6000L
        private const val AUTO_BEFORE_MS = 1700L
        private const val AUTO_AFTER_MS = 700L
        private const val MANUAL_BEFORE_MS = 5000L
        private const val MAX_TILES = 42

        // Training pictures
        private const val PIC_EVERY_MS = 150L
        private const val PIC_RING_MS = 4000L
        private const val PIC_QUALITY = 80
        private const val PIC_AUTO_BEFORE_MS = 1200L
        private const val PIC_AUTO_AFTER_MS = 500L
        private const val PIC_FIX_BEFORE_MS = 3500L
        private const val AUTO_PIC_BUDGET = 9_000_000L // pictures around ordinary camera calls
        private const val FIX_PIC_BUDGET = 9_000_000L  // pictures around the player's corrections (most useful)
        private const val TRAIN = "train"

        // Rim close-ups
        private const val RIM = "rim"
        private const val RIM_RING_MS = 5200L
        private const val RIM_BEFORE_MS = 1200L
        private const val RIM_AFTER_MS = 800L
        private const val RIM_MANUAL_BEFORE_MS = 5000L
        private const val RIM_MAX_SIDE = 220        // close-ups are kept at (up to) this size: about camera resolution
        private const val RIM_TILE_W = 150          // strip tiles
        private const val RIM_TILE_H = 198
        private const val RIM_MAX_TILES = 40
        private const val RIM_QUALITY = 80
        private const val RIM_BUDGET = 80_000_000L      // ordinary calls (a 400-shot session needs ~60 MB)
        private const val RIM_FIX_BUDGET = 15_000_000L  // calls the player corrected and shots they added
        private const val RIM_NOCALL_BUDGET = 15_000_000L // possible shots the tracker never called
        private const val NOCALL_SHEETS_MAX = 150

        // Whole-scene timeline: one small picture a second
        private const val TIMELINE = "timeline"
        private const val TL_EVERY_MS = 500L   // 2 a second, ~4 KB each: ~30 MB an hour
        private const val TL_TILE_W = 192
        private const val TL_COLS = 6
        private const val TL_PER_SHEET = 60
        private const val TL_BUDGET = 60_000_000L
    }

    private val frames = BufferedWriter(FileWriter(File(dir, "frames.jsonl")))
    private val events = BufferedWriter(FileWriter(File(dir, "events.jsonl")))
    private val ring = ArrayDeque<Thumb>()
    private val open = ArrayList<Capture>()
    private val written = HashMap<Int, File>() // capture id -> sheet file
    private var nextId = 1
    private var lastAutoId = 0
    private var lastT = 0L
    private var frameCount = 0L
    private var pendingManual: Pair<String, String>? = null // label, shot type
    var sheets = 0
        private set

    private val picDir = File(dir, TRAIN).apply { mkdirs() }
    private val picRing = ArrayDeque<Pic>()
    private val picWindows = ArrayList<PicWindow>()
    private val picSaved = HashSet<Long>()
    private val jpgBuf = ByteArrayOutputStream(96 * 1024)
    private var lastPicT = Long.MIN_VALUE / 2 // (not MIN_VALUE: t - MIN_VALUE overflows and no picture is ever taken)
    private var lastAutoT = 0L
    private var autoPicBytes = 0L
    private var fixPicBytes = 0L
    var pictures = 0
        private set
    var trainSaved = false
        private set

    private val rimDir = File(dir, RIM).apply { mkdirs() }
    private val rimLog = BufferedWriter(FileWriter(File(dir, "rim.jsonl")))
    private val rimRing = ArrayDeque<RimPic>()
    private val rimOpen = ArrayList<RimClip>()
    private val rimWritten = HashMap<Int, File>()
    private val rimBuf = ByteArrayOutputStream(16 * 1024)
    private var rimBytes = 0L
    private var rimFixBytes = 0L
    var rimClips = 0
        private set
    private var rimNocallBytes = 0L
    var nocalls = 0
        private set
    var lowArcs = 0
        private set
    private var nocallSheets = 0

    /** The id the last automatic call was given (links net.jsonl lines to events.jsonl). */
    val lastCallId: Int get() = lastAutoId

    private val netLog = BufferedWriter(FileWriter(File(dir, "net.jsonl")))
    private val perfLog = BufferedWriter(FileWriter(File(dir, "perf.jsonl")))
    var netLines = 0
        private set

    private val tlDir = File(dir, TIMELINE).apply { mkdirs() }
    private val tlLog = BufferedWriter(FileWriter(File(dir, "timeline.jsonl")))
    private var tlSheet: Bitmap? = null
    private var tlCanvas: Canvas? = null
    private var tlTileH = 0
    private val tlTimes = ArrayList<Long>()
    private var tlLastT = Long.MIN_VALUE / 2
    private var tlBytes = 0L
    private var tlFirstT = Long.MIN_VALUE
    var timelineSheets = 0
        private set

    private val filter = Paint(Paint.FILTER_BITMAP_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = Color.parseColor("#F5A524") }
    private val ballPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f; color = Color.parseColor("#4ADE80") }
    private val otherPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f; color = Color.parseColor("#7DD3FC") }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 15f; typeface = Typeface.DEFAULT_BOLD }
    private val textBg = Paint().apply { color = Color.argb(170, 0, 0, 0) }
    private val mark = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 5f; color = Color.parseColor("#F87171") }

    /** One analysed frame. [thumbSrc] is the detector's square model input (the search area). */
    fun onFrame(
        t: Long, frame: Bitmap, roi: Roi, rim: Box?, balls: List<Detection>, hoops: List<Detection>,
        tracked: Detection?, phase: Phase, call: Result?, shotType: String, thumbSrc: Bitmap,
        busy: Boolean = true, why: String = "",
        people: Pair<Long, List<Detection>>? = null,
    ) {
        lastT = t
        frameCount++
        writeFrame(t, roi, rim, balls, hoops, tracked, phase, call, people)
        runCatching { keepRim(t, frame, rim) }
        runCatching { timeline(t, frame) }
        if (busy || picWindows.isNotEmpty()) keepPicture(t, thumbSrc) else picWindows.removeAll { t >= it.until }

        // Thumbnails at ~15 per second (every other frame), plus always the frame of a call.
        if (frameCount % 2L == 0L || call != null) {
            val th = thumbnail(thumbSrc, roi, rim, balls, tracked, phase)
            val thumb = Thumb(t, th, phase, balls.size)
            ring.addLast(thumb)
            while (ring.isNotEmpty() && t - ring.first().t > RING_MS) ring.removeFirst()
            for (c in open) c.tiles += thumb
        }

        if (call != null) {
            val id = nextId++
            lastAutoId = id
            val label = "auto_" + call.name
            event(t, label, shotType, id, why)
            lastAutoT = t
            picRing.filter { t - it.t <= PIC_AUTO_BEFORE_MS }.forEach { savePic(it, fix = false) }
            picWindows += PicWindow(id, t + PIC_AUTO_AFTER_MS, fix = false)
            open += Capture(id, label, shotType, t, t + AUTO_AFTER_MS,
                ArrayList(ring.filter { t - it.t <= AUTO_BEFORE_MS }), scene(frame))
            rimOpen += RimClip(id, label, t, t + RIM_AFTER_MS, ArrayList(rimRing.filter { t - it.t <= RIM_BEFORE_MS }))
        }
        pendingManual?.let { (label, type) ->
            // A shot the camera missed: the shot happened in the last few seconds.
            pendingManual = null
            val id = nextId++
            event(t, label, type, id)
            picRing.filter { t - it.t <= PIC_FIX_BEFORE_MS }.forEach { savePic(it, fix = true) }
            val tiles = ArrayList(ring.filter { t - it.t <= MANUAL_BEFORE_MS })
            writeSheet(Capture(id, label, type, t, t, tiles, scene(frame)))
            runCatching { writeRimClip(RimClip(id, label, t, t, ArrayList(rimRing.filter { t - it.t <= RIM_MANUAL_BEFORE_MS }))) }
        }
        val done = open.filter { t >= it.until }
        for (c in done) {
            open.remove(c)
            writeSheet(c)
        }
        val rimDone = rimOpen.filter { t >= it.until }
        for (c in rimDone) {
            rimOpen.remove(c)
            runCatching { writeRimClip(c) }
        }
    }

    /** Player pressed +Make / +Miss: capture the last few seconds on the next frame. */
    fun manualShot(made: Boolean, shotType: String) {
        pendingManual = Pair(if (made) "manual_MAKE" else "manual_MISS", shotType)
    }

    /** Player pressed Wrong call: the last automatic call was wrong. */
    fun wrongCall() = flagLastAuto("WRONG")

    /** Player pressed Undo on an automatic call: it was a shot that never happened. */
    fun undoneAuto() = flagLastAuto("UNDONE")

    fun note(kind: String, detail: String = "") {
        event(lastT, kind, detail, 0)
    }

    /**
     * The tracker started on something at the rim (around time [t], already in the past) and made no call:
     * maybe a shot the app missed. Log it and keep a sheet and rim close-up of it. Returns its id.
     */
    fun possibleShot(t: Long, frame: Bitmap, shotType: String, detail: String, kind: String = "nocall"): Int {
        val id = nextId++
        if (kind == "lowarc") lowArcs++ else nocalls++
        event(t, kind, shotType, id, detail)
        if (nocallSheets < NOCALL_SHEETS_MAX) {
            nocallSheets++
            val tiles = ArrayList(ring.filter { it.t in (t - 2500)..(t + 800) })
            runCatching { writeSheet(Capture(id, kind, shotType, t, t, tiles, scene(frame))) }
        }
        runCatching { writeRimClip(RimClip(id, if (kind == "nocall") "nocall" else "nocall_$kind", t, t, ArrayList(rimRing.filter { it.t in (t - RIM_BEFORE_MS)..(t + RIM_AFTER_MS) }))) }
        return id
    }

    /** One net-movement measurement (JSON object) from the shadow net reader. */
    fun net(line: String) {
        netLog.write(line); netLog.write("\n"); netLog.flush()
        netLines++
    }

    /** One performance line (JSON object). */
    fun perf(line: String) {
        perfLog.write(line); perfLog.write("\n"); perfLog.flush()
    }

    private fun flagLastAuto(flag: String) {
        val id = lastAutoId
        if (id == 0) return
        event(lastT, flag.lowercase(Locale.US), "", id)
        // A wrong camera call is a moment worth training on: keep its pictures even if the ordinary budget is used up.
        val t0 = lastAutoT
        picRing.filter { it.t >= t0 - PIC_AUTO_BEFORE_MS && it.t <= t0 + PIC_AUTO_AFTER_MS }.forEach { savePic(it, fix = true) }
        picWindows.firstOrNull { it.id == id }?.fix = true
        rimOpen.firstOrNull { it.id == id }?.let { it.label = it.label + "_" + flag }
        rimWritten[id]?.let { f ->
            val renamed = File(f.parentFile, f.name.removeSuffix(".jpg") + "_" + flag + ".jpg")
            if (f.renameTo(renamed)) rimWritten[id] = renamed
        }
        open.firstOrNull { it.id == id }?.let { it.label = it.label + "_" + flag; return }
        written[id]?.let { f ->
            val renamed = File(f.parentFile, f.name.removeSuffix(".jpg") + "_" + flag + ".jpg")
            if (f.renameTo(renamed)) written[id] = renamed
        }
    }

    /** Leaving without a session: throw the record away. */
    fun abandon() {
        runCatching { frames.close() }
        runCatching { events.close() }
        runCatching { rimLog.close() }
        runCatching { netLog.close() }
        runCatching { perfLog.close() }
        runCatching { tlLog.close() }
        tlSheet?.recycle(); tlSheet = null
        dir.deleteRecursively()
    }

    /** Close out the session and bundle everything into Downloads/SwishVision. Returns the file name, or null. */
    fun finish(context: Context, summaryJson: String?): String? {
        for (c in open.toList()) writeSheet(c)
        open.clear()
        for (c in rimOpen.toList()) runCatching { writeRimClip(c) }
        rimOpen.clear()
        runCatching { frames.close() }
        runCatching { events.close() }
        runCatching { rimLog.close() }
        runCatching { writeTimelineSheet() }
        runCatching { netLog.close() }
        runCatching { perfLog.close() }
        runCatching { tlLog.close() }
        if (summaryJson != null) runCatching {
            val sum = org.json.JSONObject(summaryJson)
                .put("appVersion", BuildConfigLite.versionName(context))
                .put("trainingPictures", pictures)
                .put("rimClips", rimClips)
                .put("possibleShotsNotCalled", nocalls)
                .put("lowArcsForReview", lowArcs)
                .put("netMeasurements", netLines)
                .put("timelineSheets", timelineSheets)
            File(dir, "summary.json").writeText(sum.toString())
        }
        val stamp = SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(Date())
        val name = "swishvision-review_$stamp.zip"
        val record = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty().map { it to it.name } +
            rimDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty().map { it to "$RIM/${it.name}" } +
            tlDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty().map { it to "$TIMELINE/${it.name}" }
        val ok = runCatching { exportZip(context, name, record) }.getOrDefault(false)
        val pics = picDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty().map { it to "$TRAIN/${it.name}" }
        trainSaved = pics.isNotEmpty() &&
            runCatching { exportZip(context, "swishvision-train_$stamp.zip", pics) }.getOrDefault(false)
        dir.deleteRecursively()
        return if (ok) name else null
    }

    // ---------------- internals ----------------

    private fun writeFrame(
        t: Long, roi: Roi, rim: Box?, balls: List<Detection>, hoops: List<Detection>,
        tracked: Detection?, phase: Phase, call: Result?, people: Pair<Long, List<Detection>>? = null,
    ) {
        val sb = StringBuilder(160)
        sb.append("{\"t\":").append(t)
        sb.append(",\"roi\":[").append(roi.x).append(',').append(roi.y).append(',').append(roi.w).append(',').append(roi.h).append(']')
        if (rim != null) sb.append(",\"rim\":[").append(f(rim.x)).append(',').append(f(rim.y)).append(',').append(f(rim.w)).append(',').append(f(rim.h)).append(']')
        sb.append(",\"b\":["); dets(sb, balls); sb.append(']')
        if (hoops.isNotEmpty()) { sb.append(",\"h\":["); dets(sb, hoops); sb.append(']') }
        if (tracked != null) sb.append(",\"k\":").append(balls.indexOfFirst { it === tracked })
        sb.append(",\"p\":\"").append(phase.name).append('"')
        if (call != null) sb.append(",\"c\":\"").append(call.name).append('"')
        // People found in the whole frame (taken at time "pt", a moment earlier): where the shooter stands.
        if (people != null) { sb.append(",\"pt\":").append(people.first).append(",\"pp\":["); dets(sb, people.second); sb.append(']') }
        sb.append("}\n")
        frames.write(sb.toString())
    }

    private fun dets(sb: StringBuilder, list: List<Detection>) {
        list.forEachIndexed { i, d ->
            if (i > 0) sb.append(',')
            sb.append('[').append(f(d.cx)).append(',').append(f(d.cy)).append(',').append(f(d.w)).append(',').append(f(d.h))
                .append(',').append(String.format(Locale.US, "%.2f", d.score)).append(']')
        }
    }

    private fun f(v: Float) = String.format(Locale.US, "%.1f", v)

    private fun event(t: Long, kind: String, detail: String, id: Int, why: String = "") {
        val w = if (why.isEmpty()) "" else ",\"why\":\"$why\""
        events.write("{\"t\":$t,\"e\":\"$kind\",\"d\":\"$detail\",\"id\":$id$w}\n")
        events.flush()
    }

    private fun thumbnail(src: Bitmap, roi: Roi, rim: Box?, balls: List<Detection>, tracked: Detection?, phase: Phase): Bitmap {
        val th = Bitmap.createBitmap(TILE, TILE, Bitmap.Config.RGB_565)
        val c = Canvas(th)
        c.drawBitmap(src, null, Rect(0, 0, TILE, TILE), filter)
        val k = roi.scale * TILE / src.width.toFloat() // frame px -> tile px
        fun tx(x: Float) = (x - roi.x) * k
        fun ty(y: Float) = (y - roi.y) * k
        rim?.let { c.drawRect(RectF(tx(it.x), ty(it.y), tx(it.right), ty(it.bottom)), rimPaint) }
        for (d in balls) {
            c.drawCircle(tx(d.cx), ty(d.cy), max(3f, d.w * k / 2f), if (d === tracked) ballPaint else otherPaint)
        }
        return th
    }

    private fun scene(frame: Bitmap): Bitmap? = runCatching {
        val w = 480
        val h = max(1, (frame.height * w / frame.width.toFloat()).toInt())
        Bitmap.createScaledBitmap(frame, w, h, true).copy(Bitmap.Config.RGB_565, false)
    }.getOrNull()

    private fun writeSheet(c: Capture) {
        val all = c.tiles.distinctBy { it.t }.sortedBy { it.t }
        if (all.isEmpty() && c.scene == null) return
        val step = max(1, ceil(all.size / MAX_TILES.toDouble()).toInt())
        val tiles = all.filterIndexed { i, _ -> i % step == 0 }.toMutableList()
        all.lastOrNull { it.t <= c.t0 }?.let { if (it !in tiles) tiles += it } // always include the call frame
        tiles.sortBy { it.t }
        val cols = 7
        val rows = max(1, ceil(tiles.size / cols.toDouble()).toInt())
        val header = 34
        val sceneH = if (c.scene != null) 270 else 0
        val sheet = Bitmap.createBitmap(cols * TILE, header + sceneH + rows * TILE, Bitmap.Config.RGB_565)
        val cv = Canvas(sheet)
        cv.drawColor(Color.parseColor("#0E1216"))
        cv.drawText("#${c.id}  ${c.label}  ${c.shotType}   t=${c.t0}", 8f, 24f, text)
        c.scene?.let { cv.drawBitmap(it, null, Rect(0, header, min(cols * TILE, 480), header + 270), filter) }
        val callTile = tiles.lastOrNull { it.t <= c.t0 }
        tiles.forEachIndexed { i, th ->
            val x = (i % cols) * TILE
            val y = header + sceneH + (i / cols) * TILE
            cv.drawBitmap(th.bmp, x.toFloat(), y.toFloat(), null)
            val label = String.format(Locale.US, "%+.1fs %s", (th.t - c.t0) / 1000f, phaseShort(th.phase))
            cv.drawRect(x.toFloat(), (y + TILE - 20).toFloat(), (x + TILE).toFloat(), (y + TILE).toFloat(), textBg)
            cv.drawText(label, (x + 4).toFloat(), (y + TILE - 5).toFloat(), text)
            if (th === callTile) cv.drawRect(x + 2f, y + 2f, x + TILE - 2f, y + TILE - 2f, mark)
        }
        val file = File(dir, String.format(Locale.US, "%03d_%s.jpg", c.id, c.label))
        FileOutputStream(file).use { sheet.compress(Bitmap.CompressFormat.JPEG, 72, it) }
        sheet.recycle()
        written[c.id] = file
        sheets++
    }

    private fun phaseShort(p: Phase) = when (p) {
        Phase.IDLE -> "idle"
        Phase.ARMED -> "UP"
        Phase.PENDING_MAKE -> "IN?"
        Phase.COOLDOWN -> "cool"
    }

    /** Every [PIC_EVERY_MS], keep a full-size JPEG of the detector's input in a short ring. */
    private fun keepPicture(t: Long, src: Bitmap) {
        if (t - lastPicT >= PIC_EVERY_MS) {
            lastPicT = t
            runCatching {
                jpgBuf.reset()
                src.compress(Bitmap.CompressFormat.JPEG, PIC_QUALITY, jpgBuf)
                val pic = Pic(t, jpgBuf.toByteArray())
                picRing.addLast(pic)
                while (picRing.isNotEmpty() && t - picRing.first().t > PIC_RING_MS) picRing.removeFirst()
                for (w in picWindows) savePic(pic, w.fix)
            }
        }
        picWindows.removeAll { t >= it.until }
    }

    /**
     * Every analysed frame with a rim: cut out the rim and net at camera resolution and keep it in a
     * short ring, adding it to any close-up strip still being collected.
     */
    private fun keepRim(t: Long, frame: Bitmap, rim: Box?) {
        while (rimRing.isNotEmpty() && t - rimRing.first().t > RIM_RING_MS) rimRing.removeFirst()
        if (rim == null || rim.w < 8f) return
        // Rim box (rim plus the top of the net) -> half a rim width either side, the air above, the whole net below.
        val l = max(0, (rim.x - 0.55f * rim.w).toInt())
        val r = min(frame.width, (rim.right + 0.55f * rim.w).toInt())
        val top = max(0, (rim.y - 0.7f * rim.w).toInt())
        val bot = min(frame.height, (rim.y + 2.2f * rim.w).toInt())
        if (r - l < 8 || bot - top < 8) return
        val crop = Rect(l, top, r, bot)
        val k = min(1f, RIM_MAX_SIDE / max(crop.width(), crop.height()).toFloat())
        val cut = Bitmap.createBitmap(frame, l, top, crop.width(), crop.height())
        val small = if (k < 1f) Bitmap.createScaledBitmap(cut, max(1, (crop.width() * k).toInt()), max(1, (crop.height() * k).toInt()), true) else cut
        rimBuf.reset()
        small.compress(Bitmap.CompressFormat.JPEG, 88, rimBuf)
        if (small !== cut) small.recycle()
        if (cut !== frame) cut.recycle()
        val pic = RimPic(t, rimBuf.toByteArray(), crop)
        rimRing.addLast(pic)
        for (c in rimOpen) c.pics += pic
    }

    /** One strip per shot: the close-ups in time order, the call frame outlined; frame times in rim.jsonl. */
    private fun writeRimClip(c: RimClip) {
        val all = c.pics.distinctBy { it.t }.sortedBy { it.t }
        if (all.isEmpty()) return
        val fix = c.label.startsWith("manual") || c.label.contains("WRONG") || c.label.contains("UNDONE")
        val step = max(1, ceil(all.size / RIM_MAX_TILES.toDouble()).toInt())
        val pics = all.filterIndexed { i, _ -> i % step == 0 }
        val cols = 8
        val rows = max(1, ceil(pics.size / cols.toDouble()).toInt())
        val header = 30
        val sheet = Bitmap.createBitmap(cols * RIM_TILE_W, header + rows * RIM_TILE_H, Bitmap.Config.RGB_565)
        val cv = Canvas(sheet)
        cv.drawColor(Color.parseColor("#0E1216"))
        cv.drawText("#${c.id}  ${c.label}  rim close-up   t=${c.t0}", 8f, 21f, text)
        val callPic = pics.lastOrNull { it.t <= c.t0 }
        pics.forEachIndexed { i, p ->
            val x = (i % cols) * RIM_TILE_W
            val y = header + (i / cols) * RIM_TILE_H
            val bmp = android.graphics.BitmapFactory.decodeByteArray(p.jpg, 0, p.jpg.size) ?: return@forEachIndexed
            // Fit the close-up in the tile, keeping its shape.
            val s = min(RIM_TILE_W / bmp.width.toFloat(), RIM_TILE_H / bmp.height.toFloat())
            val w = bmp.width * s
            val h = bmp.height * s
            val dx = x + (RIM_TILE_W - w) / 2f
            val dy = y + (RIM_TILE_H - h) / 2f
            cv.drawBitmap(bmp, null, RectF(dx, dy, dx + w, dy + h), filter)
            bmp.recycle()
            val label = String.format(Locale.US, "%+.2fs", (p.t - c.t0) / 1000f)
            cv.drawRect(x.toFloat(), (y + RIM_TILE_H - 19).toFloat(), (x + 64).toFloat(), (y + RIM_TILE_H).toFloat(), textBg)
            cv.drawText(label, (x + 3).toFloat(), (y + RIM_TILE_H - 5).toFloat(), text)
            if (p === callPic) cv.drawRect(x + 2f, y + 2f, x + RIM_TILE_W - 2f, y + RIM_TILE_H - 2f, mark)
        }
        val bytes = ByteArrayOutputStream(256 * 1024)
        sheet.compress(Bitmap.CompressFormat.JPEG, RIM_QUALITY, bytes)
        sheet.recycle()
        val size = bytes.size().toLong()
        if (fix) {
            if (rimFixBytes + size > RIM_FIX_BUDGET) return
            rimFixBytes += size
        } else if (c.label.startsWith("nocall")) {
            if (rimNocallBytes + size > RIM_NOCALL_BUDGET) return
            rimNocallBytes += size
        } else {
            if (rimBytes + size > RIM_BUDGET) return
            rimBytes += size
        }
        val file = File(rimDir, String.format(Locale.US, "%03d_%s.jpg", c.id, c.label))
        file.writeBytes(bytes.toByteArray())
        rimWritten[c.id] = file
        rimClips++
        val sb = StringBuilder(64 + pics.size * 40)
        sb.append("{\"id\":").append(c.id).append(",\"t0\":").append(c.t0).append(",\"cols\":").append(cols)
            .append(",\"tile\":[").append(RIM_TILE_W).append(',').append(RIM_TILE_H).append("],\"f\":[")
        pics.forEachIndexed { i, p ->
            if (i > 0) sb.append(',')
            sb.append('[').append(p.t).append(',').append(p.crop.left).append(',').append(p.crop.top)
                .append(',').append(p.crop.width()).append(',').append(p.crop.height()).append(']')
        }
        sb.append("]}\n")
        rimLog.write(sb.toString())
        rimLog.flush()
    }

    /** Once a second: a small picture of the whole scene into the current timeline sheet. */
    private fun timeline(t: Long, frame: Bitmap) {
        if (t - tlLastT < TL_EVERY_MS || tlBytes > TL_BUDGET || frame.width < 8 || frame.height < 8) return
        tlLastT = t
        if (tlSheet == null) {
            tlTileH = max(8, (TL_TILE_W * frame.height / frame.width.toFloat()).toInt())
            val rows = TL_PER_SHEET / TL_COLS
            tlSheet = Bitmap.createBitmap(TL_COLS * TL_TILE_W, 30 + rows * tlTileH, Bitmap.Config.RGB_565).also {
                tlCanvas = Canvas(it).apply { drawColor(Color.parseColor("#0E1216")) }
            }
            tlTimes.clear()
        }
        val cv = tlCanvas ?: return
        val i = tlTimes.size
        val x = (i % TL_COLS) * TL_TILE_W
        val y = 30 + (i / TL_COLS) * tlTileH
        cv.drawBitmap(frame, null, Rect(x, y, x + TL_TILE_W, y + tlTileH), filter)
        if (i == 0) cv.drawText("timeline ${timelineSheets + 1}   t=$t   (2 pictures a second)", 8f, 21f, text)
        if (tlFirstT == Long.MIN_VALUE) tlFirstT = t
        val sec = (t - tlFirstT) / 1000f
        val label = String.format(Locale.US, "%d:%04.1f", (sec / 60).toInt(), sec % 60)
        cv.drawRect(x.toFloat(), (y + tlTileH - 17).toFloat(), (x + 58).toFloat(), (y + tlTileH).toFloat(), textBg)
        cv.drawText(label, (x + 3).toFloat(), (y + tlTileH - 4).toFloat(), text)
        tlTimes += t
        if (tlTimes.size >= TL_PER_SHEET) writeTimelineSheet()
    }

    private fun writeTimelineSheet() {
        val sheet = tlSheet ?: return
        if (tlTimes.isEmpty()) return
        val n = timelineSheets + 1
        val file = File(tlDir, String.format(Locale.US, "%03d.jpg", n))
        val bytes = ByteArrayOutputStream(200 * 1024)
        sheet.compress(Bitmap.CompressFormat.JPEG, 70, bytes)
        file.writeBytes(bytes.toByteArray())
        tlBytes += bytes.size()
        timelineSheets = n
        tlLog.write("{\"sheet\":$n,\"cols\":$TL_COLS,\"tile\":[$TL_TILE_W,$tlTileH],\"t\":[${tlTimes.joinToString(",")}]}\n")
        tlLog.flush()
        sheet.recycle()
        tlSheet = null
        tlCanvas = null
        tlTimes.clear()
    }

    private fun savePic(p: Pic, fix: Boolean) {
        if (p.t in picSaved) return
        val size = p.jpg.size.toLong()
        if (fix) {
            if (fixPicBytes + size > FIX_PIC_BUDGET) return
            fixPicBytes += size
        } else {
            if (autoPicBytes + size > AUTO_PIC_BUDGET) return
            autoPicBytes += size
        }
        runCatching { File(picDir, "${p.t}.jpg").writeBytes(p.jpg) }.onSuccess {
            picSaved += p.t
            pictures++
        }
    }

    private fun exportZip(context: Context, name: String, files: List<Pair<File, String>>): Boolean {
        if (files.isEmpty()) return false
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/SwishVision")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
            resolver.openOutputStream(uri)?.use { zip(files, it) } ?: return false
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return true
        }
        val out = File(context.getExternalFilesDir(null), name)
        FileOutputStream(out).use { zip(files, it) }
        return true
    }

    private fun zip(files: List<Pair<File, String>>, out: OutputStream) {
        ZipOutputStream(out).use { z ->
            for ((f, entry) in files) {
                z.setLevel(if (f.name.endsWith(".jpg")) 0 else 6) // pictures are already compressed
                z.putNextEntry(ZipEntry(entry))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
    }
}
