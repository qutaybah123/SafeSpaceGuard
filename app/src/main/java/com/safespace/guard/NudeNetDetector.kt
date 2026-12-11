package com.safespace.guard

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import java.nio.FloatBuffer
import java.util.Arrays
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * NudeNet (320n) running on-device with ONNX Runtime.
 * Model file: app/src/main/assets/nudenet_320n.onnx
 *
 * NudeNet is an object detector: it finds exposed body parts (with boxes and scores).
 * The preprocessing and output parsing below mirror NudeNet's own Python code:
 *   - pad the image to a square (bottom/right, black), resize to 320 x 320
 *   - pixel / 255, channel planes in B, G, R order
 *   - output [1, 22, 2100]: 4 box values (cx, cy, w, h) + 18 class scores per candidate
 *   - keep candidates >= 0.2, then non-maximum suppression (score 0.25, IoU 0.45)
 *
 * A phone screen is tall, so one 320 px pass would shrink small pictures too much.
 * The screenshot is therefore also checked in tiles (2 x 3, or 3 x 2 when landscape).
 *
 * Nothing is saved or sent anywhere: each screenshot is scored in memory and thrown away.
 */
class NudeNetDetector(context: Context) {

    class Verdict(
        /** Highest score among the explicit labels (0 if none found). */
        val best: Float,
        /** Number of explicit detections (>= COUNT_MIN) found in the tiles. */
        val count: Int,
        /** Text for Logcat: label=score@tile. Numbers and names only. */
        val detail: String
    )

    private class Det(val label: String, val score: Float, val x: Float, val y: Float, val w: Float, val h: Float)

    companion object {
        const val MODEL_FILE = "nudenet_320n.onnx"
        private const val SIZE = 320
        private const val CANDIDATE_MIN = 0.20f
        private const val NMS_SCORE = 0.25f
        private const val NMS_IOU = 0.45f
        private const val COUNT_MIN = 0.35f

        private val LABELS = arrayOf(
            "FEMALE_GENITALIA_COVERED", "FACE_FEMALE", "BUTTOCKS_EXPOSED", "FEMALE_BREAST_EXPOSED",
            "FEMALE_GENITALIA_EXPOSED", "MALE_BREAST_EXPOSED", "ANUS_EXPOSED", "FEET_EXPOSED",
            "BELLY_COVERED", "FEET_COVERED", "ARMPITS_COVERED", "ARMPITS_EXPOSED", "FACE_MALE",
            "BELLY_EXPOSED", "MALE_GENITALIA_EXPOSED", "ANUS_COVERED", "FEMALE_BREAST_COVERED",
            "BUTTOCKS_COVERED"
        )

        /** Only these count as adult content. Edit the list to make it stricter or looser. */
        private val EXPLICIT = setOf(
            "FEMALE_BREAST_EXPOSED",
            "FEMALE_GENITALIA_EXPOSED",
            "MALE_GENITALIA_EXPOSED",
            "BUTTOCKS_EXPOSED",
            "ANUS_EXPOSED"
        )
    }

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String
    private val chw = FloatArray(3 * SIZE * SIZE)

    init {
        val bytes = context.assets.open(MODEL_FILE).use { it.readBytes() }
        val options = OrtSession.SessionOptions()
        options.setIntraOpNumThreads(2)
        session = env.createSession(bytes, options)
        inputName = session.inputNames.iterator().next()
    }

    /** Checks the whole screenshot, then each tile, and sums up what was found. */
    @Synchronized
    fun analyze(src: Bitmap): Verdict {
        val w = src.width
        val h = src.height
        val portrait = h >= w
        val cols = if (portrait) 2 else 3
        val rows = if (portrait) 3 else 2

        var best = 0f
        var count = 0
        val detail = StringBuilder()

        fun scanTile(x: Int, y: Int, tw: Int, th: Int, name: String, counted: Boolean) {
            if (tw < 32 || th < 32) return
            val whole = x == 0 && y == 0 && tw == w && th == h
            val tile = if (whole) src else Bitmap.createBitmap(src, x, y, tw, th)
            for (d in detect(tile)) {
                if (d.label !in EXPLICIT) continue
                if (d.score > best) best = d.score
                if (counted && d.score >= COUNT_MIN) count++
                detail.append(d.label).append('=').append("%.2f".format(d.score))
                    .append('@').append(name).append(' ')
            }
            if (!whole) tile.recycle()
        }

        scanTile(0, 0, w, h, "all", false)
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val x0 = c * w / cols
                val x1 = (c + 1) * w / cols
                val y0 = r * h / rows
                val y1 = (r + 1) * h / rows
                scanTile(x0, y0, x1 - x0, y1 - y0, "r${r}c$c", true)
            }
        }
        return Verdict(best, count, detail.toString().trim())
    }

    /** Runs NudeNet on one image and returns its detections (all classes, after NMS). */
    private fun detect(img: Bitmap): List<Det> {
        val w = img.width
        val h = img.height
        val side = max(w, h)
        val scale = SIZE.toFloat() / side
        val nw = max(1, (w * scale).roundToInt())
        val nh = max(1, (h * scale).roundToInt())

        // 1. shrink, put in the top-left corner of a black 320 x 320 square, planes B, G, R
        val scaled = Bitmap.createScaledBitmap(img, nw, nh, true)
        val pixels = IntArray(nw * nh)
        scaled.getPixels(pixels, 0, nw, 0, 0, nw, nh)
        if (scaled !== img) scaled.recycle()

        Arrays.fill(chw, 0f)
        val plane = SIZE * SIZE
        for (y in 0 until nh) {
            for (x in 0 until nw) {
                val p = pixels[y * nw + x]
                val i = y * SIZE + x
                chw[i] = (p and 0xFF) / 255f                 // blue plane
                chw[plane + i] = ((p shr 8) and 0xFF) / 255f // green plane
                chw[2 * plane + i] = ((p shr 16) and 0xFF) / 255f // red plane
            }
        }

        // 2. run the model
        @Suppress("UNCHECKED_CAST")
        val raw: Array<Array<FloatArray>> =
            OnnxTensor.createTensor(env, FloatBuffer.wrap(chw), longArrayOf(1, 3, SIZE.toLong(), SIZE.toLong()))
                .use { tensor ->
                    session.run(mapOf(inputName to tensor)).use { result ->
                        result.get(0).value as Array<Array<FloatArray>>
                    }
                }

        // 3. read the candidates: rows 0-3 are cx, cy, w, h, rows 4-21 are the 18 class scores
        val out = raw[0]
        val n = out[0].size
        val boxScale = side / SIZE.toFloat()
        val candidates = ArrayList<Det>()
        for (i in 0 until n) {
            var cls = -1
            var score = 0f
            for (k in 4 until 4 + LABELS.size) {
                val s = out[k][i]
                if (s > score) {
                    score = s
                    cls = k - 4
                }
            }
            if (cls < 0 || score < CANDIDATE_MIN) continue

            val bw = out[2][i] * boxScale
            val bh = out[3][i] * boxScale
            var bx = out[0][i] * boxScale - bw / 2
            var by = out[1][i] * boxScale - bh / 2
            bx = max(0f, min(bx, w.toFloat()))
            by = max(0f, min(by, h.toFloat()))
            candidates.add(Det(LABELS[cls], score, bx, by, min(bw, w - bx), min(bh, h - by)))
        }

        // 4. non-maximum suppression, highest score first
        candidates.sortByDescending { it.score }
        val kept = ArrayList<Det>()
        for (c in candidates) {
            if (c.score < NMS_SCORE) continue
            if (kept.all { iou(c, it) <= NMS_IOU }) kept.add(c)
        }
        return kept
    }

    private fun iou(a: Det, b: Det): Float {
        val ix = max(0f, min(a.x + a.w, b.x + b.w) - max(a.x, b.x))
        val iy = max(0f, min(a.y + a.h, b.y + b.h) - max(a.y, b.y))
        val inter = ix * iy
        val union = a.w * a.h + b.w * b.h - inter
        return if (union > 0f) inter / union else 0f
    }
}
