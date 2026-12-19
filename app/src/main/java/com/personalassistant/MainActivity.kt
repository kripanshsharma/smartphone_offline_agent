package com.personalassistant

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.provider.*
import android.view.*
import android.widget.*
import kotlinx.coroutines.*
import java.io.File
import java.text.DateFormat
import java.util.*

class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val library by lazy { Library(this) }
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val settings = InferenceSettings()
    private val store by lazy {
        val pins = Properties()
        if (HAS_NATIVE) assets.open("models.properties").use { pins.load(it) }
        ModelStore(File(noBackupFilesDir, "models"), pins)
    }
    private val assistant by lazy {
        Assistant(open = { profile, config ->
            check(HAS_NATIVE) { "Visual answers require the full APK. Local tools work here." }
            check(store.installed(profile)) { "Import ${profile.id} in Models first." }
            NativeSession(store.directory(profile), profile, config)
        }, persistSelection = {
            check(prefs.edit().putString("profile", it.name).commit()) { "Could not save the model selection." }
        }, initial = VisionProfile.values().firstOrNull { it.name == prefs.getString("profile", null) }
            ?: VisionProfile.SMALL, settings = settings)
    }
    private lateinit var voice: Voice
    private lateinit var body: LinearLayout
    private lateinit var status: TextView
    private lateinit var input: EditText
    private lateinit var result: TextView
    private lateinit var preview: ImageView
    private lateinit var contextLabel: TextView
    private var photo: ByteArray? = null
    private var attached: String? = null
    private var lastAnswer = ""
    private var lastQuestion = ""
    private var lastPhoto: ByteArray? = null
    private var job: Job? = null
    private var turn = 0
    private var tab = "Ask"
    private var draft = ""
    private var report: String? = null
    private val ink = Color.rgb(22, 47, 46)
    private val green = Color.rgb(0, 103, 89)
    private val mint = Color.rgb(222, 238, 229)
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun rounded(fill: Int) = GradientDrawable().apply { setColor(fill); cornerRadius = dp(15).toFloat() }
    private fun label(value: String, size: Int = 16, color: Int = ink) = TextView(this).apply {
        text = value; textSize = size.toFloat(); setTextColor(color)
        setPadding(dp(4), dp(10), dp(4), dp(10))
        setLineSpacing(dp(3).toFloat(), 1f)
        if (size > 19) setTypeface(typeface, Typeface.BOLD)
    }
    private fun row(vararg items: Pair<String, () -> Unit>, primary: String = "") {
        val line = LinearLayout(this)
        for ((title, action) in items) {
            val active = title == primary
            line.addView(Button(this).apply {
                text = title; isAllCaps = false; textSize = 15f
                setTextColor(if (active) Color.WHITE else green)
                background = rounded(if (active) green else mint)
                setPadding(dp(4), dp(8), dp(4), dp(8))
                setOnClickListener {
                    try { action() } catch (e: Exception) { message(e.message ?: "Could not complete action.") }
                }
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3), dp(4), dp(3), dp(4)) })
        }
        body.addView(line)
    }

    @Suppress("DEPRECATION")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.setDecorFitsSystemWindows(false)
        voice = Voice(this, ::message) {
            if (tab == "Ask") {
                input.setText(it)
                input.setSelection(it.length)
                message("Check the transcript, then tap Send.")
            }
        }
        display("Ask")
    }

    private fun message(text: String) { status.text = text }

    private fun stop() {
        turn++
        job?.cancel()
        voice.stop()
    }

    private fun display(page: String) {
        if (tab == "Ask" && ::input.isInitialized) draft = input.text.toString()
        stop()
        tab = page
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(32))
        }
        val scroll = ScrollView(this)
        scroll.setOnApplyWindowInsetsListener { view, insets ->
            val pad = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
            view.setPadding(pad.left, pad.top, pad.right, pad.bottom)
            insets
        }
        scroll.addView(body)
        setContentView(scroll)
        body.addView(label("Pocket Lens", 30))
        row("Ask" to { display("Ask") }, "Saved" to { display("Saved") }, "Models" to { display("Models") }, primary = page)
        status = label(if (HAS_NATIVE) assistant.selected.id else "Local edition · Device tools and saved notes", 14, green)
        body.addView(status)
        when (page) {
            "Ask" -> askPage()
            "Saved" -> savedPage()
            "Models" -> modelsPage()
        }
    }

    private fun askPage() {
        preview = ImageView(this).apply { adjustViewBounds = true; maxHeight = dp(220); contentDescription = "Selected photo" }
        body.addView(preview, LinearLayout.LayoutParams(-1, -2))
        row("Camera" to ::capture, "Photo" to { picker("image/*", 2) }, "Clear" to {
            stop(); photo = null; attached = null; showPhoto(); input.setText("")
            lastAnswer = ""; lastPhoto = null; lastQuestion = ""; result.text = ""; message("Ready")
        })
        contextLabel = label("", 14, green)
        body.addView(contextLabel)
        showPhoto()
        input = EditText(this).apply {
            hint = if (HAS_NATIVE) "Ask about the photo…" else "Try “Note buy resistors” or “Timer 5 minutes”"
            setText(draft); minLines = 3; maxLines = 6; gravity = Gravity.TOP
            background = rounded(Color.WHITE)
            setPadding(dp(16), dp(15), dp(16), dp(15))
        }
        body.addView(input)
        row("Speak" to ::listen, "Stop" to { stop(); message("Stopped") }, "Send" to ::submit, primary = "Send")
        result = label(lastAnswer, 18).apply { setTextIsSelectable(true) }
        body.addView(result)
        row("Read aloud" to {
            val text = lastAnswer.ifBlank { input.text.toString() }
            if (text.isNotBlank()) voice.speak(text) else message("Enter text to read.")
        }, "Save" to ::save)
        val read = CheckBox(this).apply {
            text = "Speak answers automatically"
            isChecked = prefs.getBoolean("read", false)
            setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean("read", checked).apply() }
        }
        body.addView(read)
        body.addView(label("Try “What time is it?” or “Remind me in 10 minutes to check the board”.", 14))
        if (!HAS_NATIVE) body.addView(label("Photo questions need the full model build. You can still take photos, save notes and use offline speech where available.", 14))
    }

    private fun showPhoto() {
        preview.setImageBitmap(photo?.let { BitmapFactory.decodeByteArray(it, 0, it.size) })
        preview.visibility = if (photo == null) View.GONE else View.VISIBLE
        contextLabel.text = attached?.let { "Using saved text · ${it.take(100)}" } ?: "One photo per question"
    }

    private fun listen() {
        job?.cancel(); turn++
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 5)
        else voice.listen()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (results.firstOrNull() != PERMISSION_GRANTED) message("Permission denied. You can still type.")
        else if (code == 5 && tab == "Ask") {
            try { listen() } catch (e: Exception) { message(e.message ?: "Microphone unavailable.") }
        }
        else message("Notifications enabled. Send the reminder again to confirm.")
    }

    private fun confirm(title: String, detail: String, action: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(detail).setNegativeButton("Cancel", null)
            .setPositiveButton("Confirm") { _, _ ->
                try { action() } catch (e: Exception) { message(e.message ?: "Action failed.") }
            }.show()
    }

    private fun respond(question: String, answer: String, image: ByteArray? = null) {
        lastAnswer = answer
        lastQuestion = question
        lastPhoto = image
        result.text = answer
        message("Done")
        if (prefs.getBoolean("read", false)) voice.speak(answer)
    }

    private fun submit() {
        stop()
        val text = input.text.toString().trim()
        when (val request = route(text)) {
            is Request.Ask -> generate(request.text)
            Request.Time -> respond(text, DateFormat.getTimeInstance(DateFormat.SHORT).format(Date()))
            is Request.Note -> confirm("Save note?", request.body) {
                library.add(request.body)
                respond(text, "Note saved.")
            }
            is Request.Timer -> confirm("Open Clock?", text) {
                startActivity(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, request.seconds))
                respond(text, "Sent to Clock. Check the timer there.")
            }
            is Request.Reminder -> {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PERMISSION_GRANTED) {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 6)
                    return
                }
                check(getSystemService(NotificationManager::class.java).areNotificationsEnabled()) { "Enable notifications first." }
                confirm("Schedule reminder?", "$text\n\nAndroid may delay delivery.") {
                    val due = System.currentTimeMillis() + request.seconds * 1000L
                    val id = library.add(request.body, due)
                    try { ReminderReceiver.schedule(this, id, due) }
                    catch (e: Exception) { library.remove(id); throw e }
                    respond(text, "Reminder scheduled for ${DateFormat.getDateTimeInstance().format(Date(due))}.")
                }
            }
        }
    }

    private fun generate(text: String, candidate: VisionProfile? = null) {
        val question = questionWithContext(text, photo, attached)
        val stream = if (candidate == null) assistant.ask(question) else assistant.tryProfile(candidate, question)
        message("Processing on device…")
        lastQuestion = ""; lastPhoto = null; lastAnswer = ""; result.text = ""
        val token = turn
        job = scope.launch {
            val output = StringBuilder()
            try {
                stream.collect { piece ->
                    output.append(piece)
                    runOnUiThread { if (token == turn) result.append(piece) }
                }
                runOnUiThread { if (token == turn) respond(text, output.toString(), question.jpeg) }
            } catch (e: Exception) {
                runOnUiThread { if (token == turn) message(e.message ?: "Unable to answer.") }
            }
        }
    }

    private fun save() {
        val text = input.text.toString().trim()
        val withAnswer = lastAnswer.isNotBlank() && text == lastQuestion && lastPhoto === photo
        val record = if (withAnswer) "$text\n$lastAnswer" else text
        require(record.isNotBlank()) { "Enter the text to save." }
        val include = CheckBox(this).apply { this.text = "Include the photo"; visibility = if (photo != null) View.VISIBLE else View.GONE }
        AlertDialog.Builder(this).setTitle("Save to this device?").setMessage(record).setView(include)
            .setNegativeButton("Cancel", null).setPositiveButton("Save") { _, _ ->
                library.add(record, photo = if (include.isChecked) photo else null)
                message("Saved on this device.")
            }.show()
    }

    private fun savedPage() {
        val filter = EditText(this).apply { hint = "Search notes and answers" }
        body.addView(filter)
        val listStart = body.childCount + 1 // Leave the search row in place.
        fun render() {
            while (body.childCount > listStart) body.removeViewAt(listStart)
            val entries = library.search(filter.text.toString())
            if (entries.isEmpty()) body.addView(label("No matching saved items."))
            for (entry in entries) {
                val date = entry.due?.let { "Reminder · ${DateFormat.getDateTimeInstance().format(Date(it))}\n" }.orEmpty()
                body.addView(label(date + entry.body))
                row("Use in Ask" to {
                    val full = library.get(entry.id) ?: return@to
                    attached = full.body; photo = full.image; draft = ""
                    lastAnswer = ""; lastPhoto = null
                    display("Ask")
                }, "Read" to { voice.speak(entry.body) }, "Delete" to {
                    confirm("Delete saved item?", entry.body) {
                        if (entry.due != null) ReminderReceiver.schedule(this, entry.id, null)
                        getSystemService(NotificationManager::class.java).cancel(entry.id)
                        library.remove(entry.id)
                        render()
                    }
                })
            }
        }
        row("Search" to { render() })
        render()
    }

    private fun modelsPage() {
        body.addView(label("Model library", 22))
        val ram = ActivityManager.MemoryInfo()
        getSystemService(ActivityManager::class.java).getMemoryInfo(ram)
        val space = android.text.format.Formatter.formatFileSize(this, filesDir.usableSpace)
        val memory = android.text.format.Formatter.formatFileSize(this, ram.totalMem)
        body.addView(label("${Build.MODEL} · Android ${Build.VERSION.RELEASE}\n$memory visible RAM · $space free\n${Build.SUPPORTED_ABIS.joinToString()}", 14))
        if (!HAS_NATIVE) {
            body.addView(label("This APK has no native AI engine. Install the full arm64 build to import GGUF pairs."))
            return
        }
        row("Import two GGUF files" to { picker("*/*", 3) }, primary = "Import two GGUF files")
        VisionProfile.values().forEach { profile ->
            body.addView(label(profile.id, 20))
            body.addView(label(profile.languageFile + "\n" + profile.projectorFile, 14))
            if (store.installed(profile)) {
                row("Try on current photo" to {
                    require(photo != null) { "Select a photo in Ask first." }
                    draft = "Describe this photo."
                    attached = null
                    display("Ask")
                    generate(draft, profile)
                })
            }
        }
        row("Import speech.zip" to { picker("*/*", 4) })
        body.addView(label("A successful photo answer selects the model for future questions."))
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            body.addView(label("Evaluation", 20))
            body.addView(label("Select worksheet photos named E01.jpg, E02.jpg, etc. Only timings and errors are exported.", 14))
            row("Replay" to { picker("image/*", 7) }, "Cancel" to { stop(); message("Stopped") },
                "Export" to {
                    check(report != null) { "Run a replay first." }
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/csv")
                        .putExtra(Intent.EXTRA_TITLE, "metrics-${assistant.selected.id}.csv"), 8)
                })
        }
    }

    private fun picker(type: String, code: Int) {
        stop()
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType(type).addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_LOCAL_ONLY, true).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, code == 3 || code == 7), code)
    }

    private fun fileName(uri: Uri) = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        check(it.moveToFirst()); it.getString(0)
    } ?: error("Cannot read file name.")

    private suspend fun runEvaluation(data: Intent, token: Int) {
        val prompts = assets.open("questions.tsv").bufferedReader().useLines { lines ->
            lines.associate { it.substringBefore('\t') to it.substringAfter('\t') }
        }
        val items = data.clipData
        val photos = if (items == null) listOf(requireNotNull(data.data))
            else (0 until items.itemCount).map { items.getItemAt(it).uri }
        require(photos.size in 1..prompts.size)
        val cases = photos.map { uri ->
            val id = fileName(uri).substringBeforeLast('.').uppercase(Locale.ROOT)
            val text = prompts[id] ?: error("Unknown case $id. Use worksheet IDs.")
            ReplayCase(id, questionWithContext(text, loadImage(uri, settings.imageMaxSide), null))
        }.sortedBy { it.id }
        require(cases.distinctBy { it.id }.size == cases.size) { "Duplicate photo ID." }
        val responses = StringBuilder()
        val rows = replay(assistant, cases) { id, answer ->
            responses.appendLine("$id · $answer")
            runOnUiThread { if (token == turn) message("Finished $id") }
        }
        runOnUiThread {
            if (token == turn) {
                report = metricsCsv(rows)
                message("${rows.size} cases · ${rows.count { it.error != null }} failed. Export timings above.")
                body.addView(label(responses.toString()))
            }
        }
    }

    private fun capture() {
        stop()
        File(cacheDir, "capture.jpg").delete()
        startActivityForResult(Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, captureUri)
            .apply { clipData = ClipData.newRawUri("Photo", captureUri) }
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION), 1)
    }

    @Deprecated("Platform activity result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) {
            if (requestCode == 1) File(cacheDir, "capture.jpg").delete()
            return
        }
        stop()
        val token = turn
        message("Importing…")
        job = scope.launch {
            try {
                if (requestCode == 7) {
                    runEvaluation(requireNotNull(data), token)
                } else if (requestCode == 8) {
                    val output = requireNotNull(contentResolver.openOutputStream(requireNotNull(data?.data)))
                    output.bufferedWriter().use { it.write(requireNotNull(report)) }
                    runOnUiThread { if (token == turn) message("Metrics saved.") }
                } else if (requestCode == 4) {
                    val uri = requireNotNull(data?.data)
                    store.installSpeech { requireNotNull(contentResolver.openInputStream(uri)) }
                    runOnUiThread { if (token == turn) message("Speech pack installed.") }
                } else if (requestCode == 3) {
                    val items = data?.clipData ?: error("Select the language model and projector together.")
                    require(items.itemCount == 2) { "Select exactly two files." }
                    val files = (0..1).associate { i ->
                        val uri = items.getItemAt(i).uri
                        val name = fileName(uri)
                        name to { requireNotNull(contentResolver.openInputStream(uri)) }
                    }
                    val profile = store.install(files)
                    runOnUiThread { if (token == turn) { display("Models"); message("Verified ${profile.id}") } }
                } else {
                    val image = loadImage(if (requestCode == 1) captureUri else requireNotNull(data?.data), settings.imageMaxSide)
                    runOnUiThread {
                        if (token == turn) {
                            photo = image; lastPhoto = null; lastAnswer = ""; result.text = ""
                            showPhoto(); message("Photo ready")
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { if (token == turn) message(e.message ?: "Import failed.") }
            } finally {
                if (requestCode == 1) File(cacheDir, "capture.jpg").delete()
            }
        }
    }

    override fun onStop() { stop(); super.onStop() }
    override fun onDestroy() {
        scope.cancel(); voice.close(); library.close()
        super.onDestroy()
    }
}
