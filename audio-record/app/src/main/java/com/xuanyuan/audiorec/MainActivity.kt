package com.xuanyuan.audiorec

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var formatBadge: TextView
    private lateinit var deviceText: TextView
    private lateinit var meterL: ProgressBar
    private lateinit var meterR: ProgressBar
    private lateinit var dbL: TextView
    private lateinit var dbR: TextView
    private lateinit var clipL: TextView
    private lateinit var clipR: TextView
    private lateinit var btn: Button
    private lateinit var timeText: TextView
    private lateinit var listTitle: TextView
    private lateinit var deleteBtn: TextView
    private lateinit var cancelBtn: TextView
    private lateinit var list: LinearLayout

    private var selectionMode = false
    private val selected = mutableSetOf<Long>()

    private val handler = Handler(Looper.getMainLooper())
    private var startTime = 0L
    private var peakHoldL = -120f
    private var peakHoldR = -120f
    private var clipTotalL = 0
    private var clipTotalR = 0

    private val ticker = object : Runnable {
        override fun run() {
            if (!RecordingService.recording) return
            val v = NativeBridge.getLevels()
            val pl = v[0]; val pr = v[1]
            val rl = v[2]; val rr = v[3]
            clipTotalL += v[4].toInt()
            clipTotalR += v[5].toInt()
            // 峰值保持：缓慢衰减
            peakHoldL = maxOf(pl, peakHoldL - 1.2f)
            peakHoldR = maxOf(pr, peakHoldR - 1.2f)
            updateMeter(meterL, dbL, rl, peakHoldL)
            updateMeter(meterR, dbR, rr, peakHoldR)
            clipL.text = if (clipTotalL > 0) "CLIP ×$clipTotalL" else ""
            clipR.text = if (clipTotalR > 0) "CLIP ×$clipTotalR" else ""
            timeText.text = fmtTime(System.currentTimeMillis() - startTime)
            handler.postDelayed(this, 80)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        repairOrphanWavHeaders()

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            onReady()
        } else {
            requestPermissions(
                arrayOf(
                    Manifest.permission.RECORD_AUDIO,
                    Manifest.permission.POST_NOTIFICATIONS
                ), 1
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        if (grantResults.isNotEmpty() &&
            grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        ) onReady()
        else toastStatus("麦克风权限被拒绝，无法录音")
    }

    private fun onReady() {
        refreshList()
        formatBadge.text = "待机"
        deviceText.text = currentMicName()
    }

    private fun toggle() {
        val intent = Intent(this, RecordingService::class.java)
        if (!RecordingService.recording) {
            startTime = System.currentTimeMillis()
            peakHoldL = -120f; peakHoldR = -120f
            clipTotalL = 0; clipTotalR = 0
            intent.action = RecordingService.ACTION_START
            startForegroundService(intent)
            handler.postDelayed({
                if (RecordingService.recording) {
                    parseBadge()
                    btn.text = "■ 停止"
                    handler.post(ticker)
                } else {
                    toastStatus(RecordingService.lastInfo)
                }
            }, 500)
        } else {
            intent.action = RecordingService.ACTION_STOP
            startService(intent)
            btn.text = "● 录音"
            handler.postDelayed({
                toastStatus(RecordingService.lastInfo)
                refreshList()
            }, 500)
        }
    }

    private fun parseBadge() {
        val i = RecordingService.lastInfo // "OK 48000Hz 2ch PCM_I24_PACKED SHARED dev=1591"
        val m = Regex("OK (\\d+)Hz (\\d+)ch (\\S+)").find(i)
        formatBadge.text = if (i.startsWith("ERR") || m == null) i
        else "${m.groupValues[1]}kHz · ${m.groupValues[3].removePrefix("PCM_")} · ${m.groupValues[2]}ch"
    }

    private fun currentMicName(): String {
        val am = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
        val devs = am.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS)
        val usb = devs.firstOrNull {
            it.type == android.media.AudioDeviceInfo.TYPE_USB_DEVICE
        }
        return usb?.productName?.toString() ?: "内置麦克风"
    }

    // ---------- UI ----------

    private fun buildUi(): View {
        val dp = { v: Int -> (resources.displayMetrics.density * v).toInt() }
        val pad = dp(20)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#101014"))
            setPadding(pad, pad * 2, pad, pad)
        }

        val title = TextView(this).apply {
            text = "录音"
            textSize = 28f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
        }
        root.addView(title)

        formatBadge = TextView(this).apply {
            text = "待机"
            textSize = 13f
            setTextColor(Color.parseColor("#7CFFB2"))
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = gradientDrawable("#1D2B22", dp(6))
        }
        deviceText = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.GRAY)
        }
        val badgeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        badgeRow.addView(formatBadge)
        badgeRow.addView(LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), 1)
        })
        badgeRow.addView(deviceText)
        root.addView(badgeRow)

        fun meterRow(tag: String): LinearLayout {
            val label = TextView(this).apply {
                text = tag
                setTextColor(Color.GRAY)
                textSize = 13f
            }
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progressDrawable = gradientDrawable("#26262E", dp(4))
                progress = 0
                layoutParams = LinearLayout.LayoutParams(0, dp(8), 1f)
            }
            val db = TextView(this).apply {
                text = "  -"
                setTextColor(Color.LTGRAY)
                textSize = 12f
                minWidth = dp(64)
                gravity = Gravity.END
            }
            val clip = TextView(this).apply {
                text = ""
                setTextColor(Color.parseColor("#FF5252"))
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
            }
            return LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, 0)
                addView(label)
                addView(LinearLayout(this@MainActivity).apply { layoutParams = LinearLayout.LayoutParams(dp(10), 1) })
                addView(bar)
                addView(db)
                addView(clip)
            }.also { row ->
                if (tag == "L") { meterL = bar; dbL = db; clipL = clip }
                else { meterR = bar; dbR = db; clipR = clip }
            }
        }
        root.addView(meterRow("L"))
        root.addView(meterRow("R"))

        timeText = TextView(this).apply {
            text = "00:00"
            textSize = 40f
            setTextColor(Color.WHITE)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(24), 0, dp(8))
        }
        root.addView(timeText)

        btn = Button(this).apply {
            text = "● 录音"
            textSize = 18f
            setTextColor(Color.WHITE)
            background = gradientDrawable("#E53935", dp(28))
            setOnClickListener { toggle() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(56)
            )
        }
        root.addView(btn)

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(24), 0, dp(4))
        }
        listTitle = TextView(this).apply {
            text = "录音文件"
            setTextColor(Color.GRAY)
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        deleteBtn = TextView(this).apply {
            text = "删除"
            setTextColor(Color.parseColor("#FF5252"))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(16), dp(6), dp(16), dp(6))
            visibility = View.GONE
            setOnClickListener { deleteSelected() }
        }
        cancelBtn = TextView(this).apply {
            text = "取消"
            setTextColor(Color.LTGRAY)
            textSize = 14f
            setPadding(dp(16), dp(6), dp(16), dp(6))
            visibility = View.GONE
            setOnClickListener {
                selectionMode = false
                selected.clear()
                refreshList()
            }
        }
        headerRow.addView(listTitle)
        headerRow.addView(deleteBtn)
        headerRow.addView(cancelBtn)
        root.addView(headerRow)

        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(list) }
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        return root
    }

    private fun updateMeter(bar: ProgressBar, dbView: TextView, rms: Float, peak: Float) {
        val rmsPct = ((rms + 60f) / 60f * 100).coerceIn(0f, 100f)
        val peakPct = ((peak + 60f) / 60f * 100).coerceIn(0f, 100f)
        bar.progress = rmsPct.toInt()
        bar.secondaryProgress = peakPct.toInt()
        dbView.text = if (rms <= -119f) "  -" else "%+.1f".format(peak)
        dbView.setTextColor(
            if (peak >= -1f) Color.parseColor("#FF5252")
            else if (peak >= -6f) Color.parseColor("#FFC107")
            else Color.LTGRAY
        )
    }

    private fun refreshList() {
        list.removeAllViews()
        // 操作栏状态
        listTitle.text = if (selectionMode) "已选 ${selected.size} 个文件" else "录音文件"
        deleteBtn.visibility = if (selectionMode && selected.isNotEmpty()) View.VISIBLE else View.GONE
        cancelBtn.visibility = if (selectionMode) View.VISIBLE else View.GONE

        val collection = MediaStore.Downloads.getContentUri("external")
        val where = "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND " +
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?"
        val cursor = contentResolver.query(
            collection, null, where, arrayOf("Download/录音/", "REC_%.wav"),
            "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
        ) ?: return
        val dp = { v: Int -> (resources.displayMetrics.density * v).toInt() }
        cursor.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val sizeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                val uri = MediaStore.Downloads.getContentUri("external", id)
                val name = c.getString(nameCol) ?: continue
                val size = c.getLong(sizeCol)
                val durS = if (size > 44) (size - 44) / 288_000.0 else 0.0
                val isSelected = selected.contains(id)
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    background = gradientDrawable(
                        if (selectionMode && isSelected) "#2E2E38" else "#1A1A20", dp(8)
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).also { it.topMargin = dp(6) }
                    setOnClickListener {
                        if (selectionMode) {
                            if (selected.contains(id)) selected.remove(id) else selected.add(id)
                            refreshList()
                        } else {
                            startActivity(Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, "audio/wav")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            })
                        }
                    }
                    setOnLongClickListener {
                        selectionMode = true
                        selected.add(id)
                        refreshList()
                        true
                    }
                }
                row.addView(TextView(this).apply {
                    text = if (selectionMode) (if (isSelected) "✓ " else "○ ") else ""
                    setTextColor(if (isSelected) Color.parseColor("#7CFFB2") else Color.GRAY)
                    textSize = 15f
                    typeface = Typeface.DEFAULT_BOLD
                })
                row.addView(TextView(this).apply {
                    text = name
                    setTextColor(Color.WHITE)
                    textSize = 14f
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                row.addView(TextView(this).apply {
                    text = "%s · %.1f MB".format(fmtTime((durS * 1000).toLong()), size / 1048576.0)
                    setTextColor(Color.GRAY)
                    textSize = 12f
                })
                list.addView(row)
            }
        }
    }

    private fun deleteSelected() {
        var n = 0
        for (id in selected.toList()) {
            val uri = MediaStore.Downloads.getContentUri("external", id)
            try {
                contentResolver.delete(uri, null, null)
                n++
            } catch (e: Exception) {
                android.util.Log.w("AAudioRec", "delete failed id=$id: ${e.message}")
            }
        }
        selected.clear()
        selectionMode = false
        refreshList()
        toastStatus("已删除 $n 个录音文件")
    }

    private fun repairOrphanWavHeaders() {
        try {
            val collection = MediaStore.Downloads.getContentUri("external")
            val where = "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND " +
                    "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?"
            val cursor = contentResolver.query(
                collection, null, where, arrayOf("Download/录音/", "REC_%.wav"), null
            ) ?: return
            var fixed = 0
            cursor.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                while (c.moveToNext()) {
                    val uri = MediaStore.Downloads.getContentUri("external", c.getLong(idCol))
                    contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                        val h = ByteArray(44)
                        java.io.FileInputStream(pfd.fileDescriptor).read(h)
                        if (leU32(h, 40) == 0xFFFFFFFFu) {
                            val len = pfd.statSize
                            if (len > 44) {
                                val fos = java.io.FileOutputStream(pfd.fileDescriptor)
                                fos.channel.position(4)
                                fos.write(leBytes((len - 8).toUInt()))
                                fos.channel.position(40)
                                fos.write(leBytes((len - 44).toUInt()))
                                fos.close()
                                fixed++
                            }
                        }
                    }
                }
            }
            if (fixed > 0) toastStatus("已修复 $fixed 个未正常关闭的录音文件")
        } catch (_: Exception) {
        }
    }

    private fun fmtTime(ms: Long): String {
        val s = ms / 1000
        return "%02d:%02d".format(s / 60, s % 60)
    }

    private fun toastStatus(s: String) {
        listTitle.text = s
        android.util.Log.i("AAudioRec", s)
    }

    private fun leU32(b: ByteArray, off: Int): UInt {
        return (b[off].toUInt() and 0xFFu) or
                ((b[off + 1].toUInt() and 0xFFu) shl 8) or
                ((b[off + 2].toUInt() and 0xFFu) shl 16) or
                ((b[off + 3].toUInt() and 0xFFu) shl 24)
    }

    private fun leBytes(v: UInt): ByteArray = byteArrayOf(
        (v and 0xFFu).toByte(),
        ((v shr 8) and 0xFFu).toByte(),
        ((v shr 16) and 0xFFu).toByte(),
        ((v shr 24) and 0xFFu).toByte()
    )

    private fun gradientDrawable(color: String, radius: Int): android.graphics.drawable.GradientDrawable {
        return android.graphics.drawable.GradientDrawable().apply {
            setColor(Color.parseColor(color))
            cornerRadius = radius.toFloat()
        }
    }
}
