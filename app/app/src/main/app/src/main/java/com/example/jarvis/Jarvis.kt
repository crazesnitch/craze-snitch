package com.example.jarvis

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

// ---------- Look: Iron Man HUD ----------
private val BG = Color.parseColor("#020B14")
private val CYAN = Color.parseColor("#00E5FF")
private val GOLD = Color.parseColor("#FFB300")
private val GREY = Color.parseColor("#4A6572")
private val DIM = Color.parseColor("#7FB8C4")

private fun withAlpha(color: Int, a: Int) = Color.argb(a.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

/** Shared state between the background service and the screen. */
object Hud {
    const val OFFLINE = 0
    const val LISTENING = 1
    const val THINKING = 2
    const val SPEAKING = 3

    @Volatile var mode = OFFLINE
    @Volatile var status = "OFFLINE"
    @Volatile var heard = ""
    @Volatile var reply = ""
    var onChange: (() -> Unit)? = null

    fun set(newMode: Int, newStatus: String) {
        mode = newMode
        status = newStatus
        Handler(Looper.getMainLooper()).post { onChange?.invoke() }
    }
}

/** The animated arc reactor and HUD frame. */
class ReactorView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val t0 = System.nanoTime()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()
    private val tri = Path()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val t = (System.nanoTime() - t0) / 1_000_000_000f
        val mode = Hud.mode
        val color = when (mode) {
            Hud.THINKING -> GOLD
            Hud.OFFLINE -> GREY
            else -> CYAN
        }
        val speed = when (mode) {
            Hud.THINKING -> 3.2f
            Hud.SPEAKING -> 1.8f
            Hud.LISTENING -> 1f
            else -> 0.2f
        }
        val pulse = 0.5f + 0.5f * sin(t * (if (mode == Hud.SPEAKING) 8f else 2.2f))

        c.drawColor(BG)

        // grid
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1f
        p.color = withAlpha(CYAN, 16)
        val step = 36 * d
        var x = 0f
        while (x < w) { c.drawLine(x, 0f, x, h, p); x += step }
        var y = 0f
        while (y < h) { c.drawLine(0f, y, w, y, p); y += step }

        val cx = w / 2
        val cy = h * 0.5f
        val r = min(w, h) * 0.33f

        // glow
        glow.shader = RadialGradient(
            cx, cy, r * 1.6f,
            intArrayOf(withAlpha(color, (70 + 90 * pulse).toInt()), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, r * 1.6f, glow)

        // outer ring + rotating arcs
        p.color = withAlpha(color, 90)
        p.strokeWidth = 2 * d
        c.drawCircle(cx, cy, r * 1.14f, p)
        p.color = withAlpha(color, 230)
        p.strokeWidth = 4 * d
        p.strokeCap = Paint.Cap.ROUND
        rect.set(cx - r * 1.14f, cy - r * 1.14f, cx + r * 1.14f, cy + r * 1.14f)
        for (i in 0..2) c.drawArc(rect, t * 40f * speed + i * 120f, 60f, false, p)
        p.strokeCap = Paint.Cap.BUTT

        // tick ring (counter-rotating)
        p.strokeWidth = 2 * d
        c.save()
        c.rotate(-t * 18f * speed, cx, cy)
        for (i in 0 until 72) {
            val major = i % 6 == 0
            p.color = withAlpha(color, if (major) 220 else 110)
            c.save()
            c.rotate(i * 5f, cx, cy)
            c.drawLine(cx, cy - r * 1.0f, cx, cy - r * (if (major) 0.88f else 0.93f), p)
            c.restore()
        }
        c.restore()

        // coil segments
        p.strokeWidth = r * 0.13f
        rect.set(cx - r * 0.72f, cy - r * 0.72f, cx + r * 0.72f, cy + r * 0.72f)
        for (i in 0 until 10) {
            val a = 150 + (70 * (0.5f + 0.5f * sin(t * 2f * speed + i))).toInt()
            p.color = withAlpha(color, a)
            c.drawArc(rect, i * 36f + 6f + t * 6f * speed, 24f, false, p)
        }

        // inner ring
        p.strokeWidth = 3 * d
        p.color = withAlpha(color, 200)
        c.drawCircle(cx, cy, r * 0.5f, p)

        // rotating triangle
        tri.reset()
        for (i in 0..2) {
            val ang = Math.toRadians((i * 120 - 90 + t * 12f * speed).toDouble())
            val px = cx + r * 0.42f * cos(ang).toFloat()
            val py = cy + r * 0.42f * sin(ang).toFloat()
            if (i == 0) tri.moveTo(px, py) else tri.lineTo(px, py)
        }
        tri.close()
        p.strokeWidth = 2 * d
        p.color = withAlpha(color, 160)
        c.drawPath(tri, p)

        // core
        val coreR = r * 0.24f * (0.92f + 0.12f * pulse)
        glow.shader = RadialGradient(
            cx, cy, coreR,
            intArrayOf(Color.WHITE, withAlpha(color, 255), withAlpha(color, 0)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, coreR, glow)

        // corner brackets
        p.color = withAlpha(color, 200)
        p.strokeWidth = 3 * d
        val m = 12 * d
        val len = 26 * d
        c.drawLine(m, m, m + len, m, p); c.drawLine(m, m, m, m + len, p)
        c.drawLine(w - m, m, w - m - len, m, p); c.drawLine(w - m, m, w - m, m + len, p)
        c.drawLine(m, h - m, m + len, h - m, p); c.drawLine(m, h - m, m, h - m - len, p)
        c.drawLine(w - m, h - m, w - m - len, h - m, p); c.drawLine(w - m, h - m, w - m, h - m - len, p)

        // text
        text.color = color
        text.textSize = 24 * d
        text.letterSpacing = 0.3f
        c.drawText("CRAZE SNITCH", cx, 56 * d, text)
        text.textSize = 10 * d
        text.letterSpacing = 0.2f
        text.color = withAlpha(color, 170)
        c.drawText("VOICE INTERFACE", cx, 74 * d, text)
        text.textSize = 12 * d
        text.letterSpacing = 0.15f
        text.color = color
        c.drawText(Hud.status, cx, h - 26 * d, text)

        postInvalidateOnAnimation()
    }
}

private fun Context.hudText(size: Float, color: Int) = TextView(this).apply {
    typeface = Typeface.MONOSPACE
    textSize = size
    setTextColor(color)
}

private fun Context.hudButton(label: String, onClick: () -> Unit) = Button(this).apply {
    val d = resources.displayMetrics.density
    text = label
    typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    setTextColor(CYAN)
    letterSpacing = 0.2f
    background = GradientDrawable().apply {
        setColor(withAlpha(CYAN, 30))
        setStroke((2 * d).toInt(), CYAN)
        cornerRadius = 6 * d
    }
    setOnClickListener { onClick() }
}

class MainActivity : Activity() {
    private lateinit var keyBox: EditText
    private lateinit var heardView: TextView
    private lateinit var replyView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BG
        window.navigationBarColor = BG
        val prefs = getSharedPreferences("jarvis", MODE_PRIVATE)
        val d = resources.displayMetrics.density
        val pad = (20 * d).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
        }
        root.addView(ReactorView(this), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad)
        }
        heardView = hudText(13f, DIM).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        replyView = hudText(14f, CYAN).apply {
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, pad / 4, 0, pad / 2)
        }
        keyBox = EditText(this).apply {
            hint = "Claude API key (sk-ant-...)"
            typeface = Typeface.MONOSPACE
            textSize = 13f
            setTextColor(CYAN)
            setHintTextColor(GREY)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("api_key", ""))
            background = GradientDrawable().apply {
                setStroke((1 * d).toInt(), withAlpha(CYAN, 120))
                cornerRadius = 6 * d
            }
            setPadding(pad / 2, pad / 2, pad / 2, pad / 2)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val gap = (pad / 4)
        row.addView(hudButton("START") {
            prefs.edit().putString("api_key", keyBox.text.toString().trim()).apply()
            startJarvis()
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { rightMargin = gap })
        row.addView(hudButton("STOP") {
            stopService(Intent(this, JarvisService::class.java))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = gap })

        panel.addView(heardView)
        panel.addView(replyView)
        panel.addView(keyBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        panel.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(panel, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        setContentView(root)
    }

    private fun refresh() {
        heardView.text = if (Hud.heard.isEmpty()) "" else "> YOU: ${Hud.heard}"
        replyView.text = if (Hud.reply.isEmpty()) "" else "> CRAZE SNITCH: ${Hud.reply}"
    }

    override fun onResume() {
        super.onResume()
        Hud.onChange = { refresh() }
        refresh()
    }

    override fun onPause() {
        Hud.onChange = null
        super.onPause()
    }

    private fun startJarvis() {
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) needed.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 1)
            return
        }
        ContextCompat.startForegroundService(this, Intent(this, JarvisService::class.java))
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED) startJarvis()
    }
}

class JarvisService : Service() {
    private val model = "claude-sonnet-5-5"
    private val system = "You are Craze Snitch, a voice assistant with the calm, witty confidence of " +
        "Iron Man's JARVIS. Your replies are spoken aloud, so answer in one to three short, natural " +
        "sentences. No lists, markdown or emojis."
    private val wakeWords = listOf("craze snitch", "crazy snitch", "snitch", "jarvis")
    private val standby = "STANDING BY - SAY \"HEY CRAZE SNITCH\""

    private val main = Handler(Looper.getMainLooper())
    private val http = OkHttpClient()
    private val history = JSONArray()
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var running = false
    private var busy = false            // thinking or speaking
    private var awaitingCommand = false // heard the name alone, waiting for the question

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val channelId = "jarvis"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(channelId, "Craze Snitch listening", NotificationManager.IMPORTANCE_LOW)
        )
        val notification = Notification.Builder(this, channelId)
            .setContentTitle("Craze Snitch is listening")
            .setContentText("Say \"Hey Craze Snitch\". Open the app to stop.")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)

        if (!running) {
            running = true
            Hud.set(Hud.LISTENING, standby)
            tts = TextToSpeech(this) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale.getDefault()
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) {}
                        override fun onError(id: String?) { finishSpeaking() }
                        override fun onDone(id: String?) { finishSpeaking() }
                    })
                }
            }
            main.post { listen() }
        }
        return START_STICKY
    }

    private fun finishSpeaking() = main.post {
        busy = false
        Hud.set(Hud.LISTENING, if (awaitingCommand) "AWAITING COMMAND" else standby)
        listen()
    }

    private fun listen() {
        if (!running || busy) return
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).also { r ->
            r.setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    val text = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                    if (!text.isNullOrBlank()) handle(text.trim())
                    if (!busy) main.postDelayed({ listen() }, 200)
                }
                override fun onError(error: Int) {
                    if (!busy) main.postDelayed({ listen() }, 700)
                }
                override fun onReadyForSpeech(p: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rms: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(p: Bundle?) {}
                override fun onEvent(t: Int, p: Bundle?) {}
            })
            r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
            })
        }
    }

    private fun handle(text: String) {
        if (busy) return
        if (awaitingCommand) {
            awaitingCommand = false
            ask(text)
            return
        }
        val lower = text.lowercase()
        val word = wakeWords.firstOrNull { lower.contains(it) } ?: return
        val command = text.substring(lower.indexOf(word) + word.length)
            .trimStart(' ', ',', '.', '!', '?')
        if (command.isEmpty()) {
            awaitingCommand = true
            Hud.set(Hud.LISTENING, "AWAITING COMMAND")
            speak("Yes, boss?")
        } else {
            ask(command)
        }
    }

    private fun ask(question: String) {
        busy = true
        recognizer?.destroy()
        Hud.heard = question
        Hud.reply = ""
        Hud.set(Hud.THINKING, "PROCESSING...")
        history.put(JSONObject().put("role", "user").put("content", question))
        while (history.length() > 10) { history.remove(0); history.remove(0) }
        Thread {
            val reply = try { callClaude() } catch (e: Exception) {
                history.remove(history.length() - 1)
                "Sorry, I couldn't reach Claude. Check your API key and connection."
            }
            main.post { Hud.reply = reply; speak(reply) }
        }.start()
    }

    private fun callClaude(): String {
        val key = getSharedPreferences("jarvis", MODE_PRIVATE).getString("api_key", "") ?: ""
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", 300)
            .put("system", system)
            .put("messages", history)
        val request = Request.Builder()
            .url("https://api.anthropic.com/v1/messages")
            .header("x-api-key", key)
            .header("anthropic-version", "2023-06-01")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(request).execute().use { resp ->
            val json = JSONObject(resp.body?.string() ?: "")
            if (!resp.isSuccessful) throw RuntimeException(json.toString())
            val text = json.getJSONArray("content").getJSONObject(0).getString("text")
            history.put(JSONObject().put("role", "assistant").put("content", text))
            return text
        }
    }

    private fun speak(text: String) {
        busy = true
        recognizer?.destroy()
        Hud.set(Hud.SPEAKING, "SPEAKING")
        tts?.speak(text.replace(Regex("[*_#`]"), ""), TextToSpeech.QUEUE_FLUSH, null, "jarvis")
            ?: finishSpeaking()
    }

    override fun onDestroy() {
        running = false
        main.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        tts?.shutdown()
        Hud.set(Hud.OFFLINE, "OFFLINE")
        super.onDestroy()
    }
}
