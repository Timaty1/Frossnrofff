package com.mio.editor

import android.animation.AnimatorInflater
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.widget.FrameLayout
import androidx.core.content.res.ResourcesCompat
import com.tungsten.fcl.R
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.media3.common.MediaItem
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.File
import kotlin.concurrent.thread

/** Mini editor for recordings: split, trim (drag the handles), delete, reorder, undo, export. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class VideoEditorActivity : Activity() {
    private data class Clip(val uri: Uri, val from: Int, val to: Int, val length: Int)

    private val clips = mutableListOf<Clip>()
    private var selected = -1
    private var loaded: Uri? = null
    private var playingAll = false
    private var transformer: Transformer? = null
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var video: VideoView
    private lateinit var bar: TrimBar
    private lateinit var info: TextView
    private lateinit var strip: LinearLayout
    private lateinit var playButton: TextView
    private lateinit var empty: View
    private val history = ArrayDeque<Pair<List<Clip>, Int>>()
    private var player: MediaPlayer? = null

    private val ticker = object : Runnable {
        override fun run() {
            clips.getOrNull(selected)?.let { c ->
                if (video.isPlaying) {
                    val at = video.currentPosition
                    bar.position = at.coerceIn(c.from, c.to)
                    if (at >= c.to) finishedClip()
                    showTime()
                }
            }
            val label = if (video.isPlaying) "Pause" else "Play"
            if (playButton.text.toString() != label) {
                playButton.text = label
                playButton.setCompoundDrawablesWithIntrinsicBounds(
                    0, if (video.isPlaying) R.drawable.ic_ed_pause else R.drawable.ic_ed_play, 0, 0
                )
            }
            handler.postDelayed(this, 80)
        }
    }

    private fun finishedClip() {
        if (playingAll && selected < clips.lastIndex) {
            select(selected + 1)
            video.start()
        } else {
            playingAll = false
            video.pause()
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pixel = ResourcesCompat.getFont(this, R.font.pixelify_sans)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF07020F.toInt(), 0xFF1C0744.toInt(), 0xFF07020F.toInt())
            )
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }

        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(pill("Close", R.drawable.ic_ed_close) { finish() })
        top.addView(TextView(this).apply {
            text = "Rec Editor"
            typeface = pixel
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(pill("Undo", R.drawable.ic_ed_undo) { undo() })
        top.addView(pill("Add video", R.drawable.ic_ed_add) { pick() })
        top.addView(pill("Save", R.drawable.ic_ed_save, primary = true) { export() })
        root.addView(top)

        video = VideoView(this)
        video.setOnPreparedListener { player = it }
        video.setOnCompletionListener { finishedClip() }
        val stage = FrameLayout(this)
        stage.addView(video, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        empty = pill("Add your first video", R.drawable.ic_ed_add, primary = true) { pick() }
        stage.addView(empty, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        root.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(0, dp(6), 0, dp(4)) })

        info = TextView(this).apply {
            setTextColor(0xFFD9B8FF.toInt())
            textSize = 12f
            gravity = Gravity.CENTER
            text = HINT
        }
        root.addView(info)

        bar = TrimBar(this)
        bar.onStart = { remember() }
        bar.onChange = change@{ handle, value ->
            val c = clips.getOrNull(selected) ?: return@change
            playingAll = false
            video.pause()
            when (handle) {
                TrimBar.FROM -> clips[selected] = c.copy(from = value)
                TrimBar.TO -> clips[selected] = c.copy(to = value)
            }
            seekTo(value)
            showTime()
        }
        bar.onStop = { refresh() }
        root.addView(bar, LinearLayout.LayoutParams(-1, dp(40)))

        strip = LinearLayout(this)
        root.addView(HorizontalScrollView(this).apply { addView(strip) })

        val tools = LinearLayout(this).apply { gravity = Gravity.CENTER }
        playButton = tile(tools, "Play", R.drawable.ic_ed_play) {
            playingAll = false
            if (video.isPlaying) video.pause() else replayIfEnded()
        }
        tile(tools, "Play all", R.drawable.ic_ed_play_all) {
            if (clips.isNotEmpty()) {
                select(0)
                playingAll = true
                video.start()
            }
        }
        tile(tools, "Split", R.drawable.ic_ed_cut) { split() }
        tile(tools, "Delete", R.drawable.ic_ed_delete) { delete() }
        tile(tools, "Move left", R.drawable.ic_ed_left) { move(-1) }
        tile(tools, "Move right", R.drawable.ic_ed_right) { move(1) }
        tile(tools, "Shuffle", R.drawable.ic_ed_shuffle) {
            if (clips.size > 1) {
                remember()
                clips.shuffle()
                select(0)
            }
        }
        root.addView(tools)
        setContentView(root)
        root.alpha = 0f
        root.translationY = dp(16).toFloat()
        root.animate().alpha(1f).translationY(0f).setDuration(350).start()
        handler.post(ticker)
    }

    private fun styled(label: String, icon: Int, primary: Boolean, action: () -> Unit) = TextView(this).apply {
        text = label
        typeface = ResourcesCompat.getFont(context, R.font.pixelify_sans)
        setTextColor(Color.WHITE)
        textSize = 12f
        maxLines = 1
        gravity = Gravity.CENTER
        setBackgroundResource(if (primary) R.drawable.bg_ed_primary else R.drawable.bg_ed_button)
        isClickable = true
        isFocusable = true
        stateListAnimator = AnimatorInflater.loadStateListAnimator(context, R.xml.anim_scale)
        setOnClickListener { if (transformer == null) action() }
    }

    /** Wide button for the top bar: icon on the left, like the home menu. */
    private fun pill(label: String, icon: Int, primary: Boolean = false, action: () -> Unit) =
        styled(label, icon, primary, action).apply {
            setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0)
            compoundDrawablePadding = dp(6)
            setPadding(dp(12), dp(7), dp(14), dp(7))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) }
        }

    /** Tool button: icon above the label, all tools share the row width. */
    private fun tile(row: LinearLayout, label: String, icon: Int, action: () -> Unit) =
        styled(label, icon, false, action).apply {
            setCompoundDrawablesWithIntrinsicBounds(0, icon, 0, 0)
            setPadding(dp(2), dp(6), dp(2), dp(5))
            row.addView(this, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3), dp(4), dp(3), 0) })
        }

    private fun remember() {
        history.addLast(clips.toList() to selected)
        if (history.size > 30) history.removeFirst()
    }

    private fun undo() {
        val (old, index) = history.removeLastOrNull() ?: return toast("Nothing to undo")
        playingAll = false
        video.pause()
        clips.clear()
        clips.addAll(old)
        select(if (clips.isEmpty()) -1 else index.coerceIn(0, clips.lastIndex))
    }

    private fun seekTo(ms: Int) {
        val p = player
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && p != null) {
            runCatching { p.seekTo(ms.toLong(), MediaPlayer.SEEK_CLOSEST) }.onFailure { video.seekTo(ms) }
        } else {
            video.seekTo(ms)
        }
    }

    private fun time(ms: Int) = "%d:%02d.%d".format(ms / 60000, ms / 1000 % 60, ms / 100 % 10)

    private fun showTime() {
        val c = clips.getOrNull(selected) ?: return
        val at = (bar.position - c.from).coerceIn(0, c.to - c.from)
        info.text = "Clip ${selected + 1} of ${clips.size}: ${time(at)} / ${time(c.to - c.from)}"
    }

    private fun refresh() {
        empty.visibility = if (clips.isEmpty()) View.VISIBLE else View.GONE
        bar.visibility = if (clips.isEmpty()) View.INVISIBLE else View.VISIBLE
        strip.removeAllViews()
        clips.forEachIndexed { i, c ->
            strip.addView(styled("Clip ${i + 1}  ${time(c.to - c.from)}", 0, i == selected) {
                playingAll = false
                select(i)
            }.apply { setPadding(dp(14), dp(5), dp(14), dp(5)) },
                LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        }
    }

    private fun select(index: Int) {
        selected = index
        val c = clips.getOrNull(index)
        if (c == null) {
            video.stopPlayback()
            video.visibility = View.INVISIBLE
            player = null
            loaded = null
            info.text = HINT
        } else {
            video.visibility = View.VISIBLE
            if (loaded != c.uri) {
                loaded = c.uri
                player = null
                video.setVideoURI(c.uri)
            }
            seekTo(c.from)
            bar.set(c.length, c.from, c.to)
            showTime()
        }
        refresh()
    }

    private fun replayIfEnded() {
        val c = clips.getOrNull(selected) ?: return
        if (video.currentPosition >= c.to - 100) seekTo(c.from)
        video.start()
    }

    private fun split() {
        val c = clips.getOrNull(selected) ?: return
        val at = bar.position
        if (at - c.from < MIN_MS || c.to - at < MIN_MS) return toast("Move the white line away from the edge first")
        remember()
        clips[selected] = c.copy(to = at)
        clips.add(selected + 1, c.copy(from = at))
        select(selected + 1)
    }

    private fun delete() {
        if (selected !in clips.indices) return
        remember()
        clips.removeAt(selected)
        select(minOf(selected, clips.lastIndex))
    }

    private fun move(step: Int) {
        val to = selected + step
        if (selected !in clips.indices || to !in clips.indices) return
        remember()
        java.util.Collections.swap(clips, selected, to)
        select(to)
    }

    private fun pick() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("video/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        startActivityForResult(intent, PICK)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK || resultCode != RESULT_OK || data == null) return
        val many = data.clipData
        val uris = if (many != null) List(many.itemCount) { many.getItemAt(it).uri } else listOfNotNull(data.data)
        val added = uris.mapNotNull { uri ->
            val retriever = MediaMetadataRetriever()
            val duration = try {
                retriever.setDataSource(this, uri)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toIntOrNull() ?: 0
            } catch (e: Exception) {
                0
            } finally {
                retriever.release()
            }
            if (duration < MIN_MS) null else Clip(uri, 0, duration, duration)
        }
        if (added.size < uris.size) toast("Could not open some videos")
        if (added.isEmpty()) return
        remember()
        val first = clips.size
        clips.addAll(added)
        select(first)
    }

    private fun export() {
        if (clips.isEmpty()) return toast("Nothing to save")
        video.pause()
        playingAll = false
        val items = clips.map {
            val item = MediaItem.Builder()
                .setUri(it.uri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(it.from.toLong())
                        .setEndPositionMs(it.to.toLong())
                        .build()
                )
                .build()
            EditedMediaItem.Builder(item).build()
        }
        val temp = File(cacheDir, "edit_${System.currentTimeMillis()}.mp4")
        info.text = "Saving… keep the editor open"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val listener = object : Transformer.Listener {
            override fun onCompleted(composition: Composition, result: ExportResult) {
                thread {
                    val ok = runCatching { publish(temp) }.isSuccess
                    temp.delete()
                    runOnUiThread { done(if (ok) "Saved to Movies/UnrealNoob" else "Could not write the file") }
                }
            }

            override fun onError(composition: Composition, result: ExportResult, exception: ExportException) {
                temp.delete()
                done("Export failed: ${exception.errorCodeName}")
            }
        }
        transformer = Transformer.Builder(this).addListener(listener).build().also {
            it.start(Composition.Builder(listOf(EditedMediaItemSequence(items))).build(), temp.absolutePath)
        }
    }

    private fun done(message: String) {
        transformer = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        info.text = message
        toast(message)
    }

    private fun publish(source: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, source.name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/UnrealNoob")
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)!!
            contentResolver.openOutputStream(uri)!!.use { out -> source.inputStream().use { it.copyTo(out) } }
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "UnrealNoob")
            dir.mkdirs()
            val target = source.copyTo(File(dir, source.name), overwrite = true)
            MediaScannerConnection.scanFile(applicationContext, arrayOf(target.absolutePath), null, null)
        }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    override fun onPause() {
        super.onPause()
        video.pause()
        playingAll = false
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        transformer?.cancel()
        super.onDestroy()
    }

    private companion object {
        const val PICK = 1
        const val MIN_MS = TrimBar.MIN_MS
        const val HINT = "Your recordings are in Movies/UnrealNoob"
    }
}
