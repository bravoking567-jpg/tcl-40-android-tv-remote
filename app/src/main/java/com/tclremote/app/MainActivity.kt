package com.tclremote.app

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.tclremote.app.protocol.AtvRemoteClient
import com.tclremote.app.protocol.CertificateManager
import com.tclremote.app.protocol.ConnectionState
import com.tclremote.app.protocol.DiscoveredTv
import com.tclremote.app.protocol.RemotePrefs
import com.tclremote.app.protocol.ShortcutConfig
import com.tclremote.app.protocol.TvDiscovery
import com.tclremote.app.protocol.TvKeyCodes
import com.tclremote.app.ui.DpadView
import com.tclremote.app.ui.TouchpadView
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: RemotePrefs
    private lateinit var certManager: CertificateManager
    private lateinit var remoteClient: AtvRemoteClient
    private lateinit var tvDiscovery: TvDiscovery

    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var volumeBadge: TextView
    private lateinit var ledIndicator: View
    private lateinit var dpadView: DpadView
    private lateinit var touchpadView: TouchpadView
    private lateinit var tabDpad: TextView
    private lateinit var tabTouchpad: TextView

    private val uiHandler = Handler(Looper.getMainLooper())
    private var pairingDialog: AlertDialog? = null
    private var connectSheet: BottomSheetDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = RemotePrefs(this)
        certManager = CertificateManager(this)
        remoteClient = AtvRemoteClient(certManager, clientName = "TCL Remote")
        tvDiscovery = TvDiscovery(this)

        // Pre-warm certificate generation in the background so pairing is instant
        lifecycleScope.launch {
            runCatching { certManager.getOrCreateIdentity() }
        }

        statusDot = findViewById(R.id.statusDot)
        statusText = findViewById(R.id.statusText)
        volumeBadge = findViewById(R.id.volumeBadge)
        ledIndicator = findViewById(R.id.ledIndicator)
        dpadView = findViewById(R.id.dpadView)
        touchpadView = findViewById(R.id.touchpadView)
        tabDpad = findViewById(R.id.tabDpad)
        tabTouchpad = findViewById(R.id.tabTouchpad)
        dpadView.hapticsEnabled = prefs.hapticsEnabled
        touchpadView.hapticsEnabled = prefs.hapticsEnabled
        applyNavMode(prefs.isTouchpadMode, persist = false)

        bindTopBar()
        bindRemoteButtons()
        observeClientState()

        // Auto-reconnect to the last paired TV on launch
        val savedHost = prefs.lastTvHost
        if (savedHost != null && prefs.isPaired) {
            remoteClient.connect(savedHost, prefs.lastTvName ?: savedHost)
        } else {
            updateStatusDot(getColor(R.color.status_disconnected))
        }
    }

    override fun onResume() {
        super.onResume()
        val savedHost = prefs.lastTvHost
        if (savedHost != null && prefs.isPaired && remoteClient.state.value is ConnectionState.Disconnected) {
            remoteClient.connect(savedHost, prefs.lastTvName ?: savedHost)
        }
    }

    override fun onDestroy() {
        tvDiscovery.stop()
        pairingDialog?.dismiss()
        connectSheet?.dismiss()
        remoteClient.destroy()
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (remoteClient.state.value is ConnectionState.Connected) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    sendTvKey(TvKeyCodes.KEYCODE_VOLUME_UP)
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    sendTvKey(TvKeyCodes.KEYCODE_VOLUME_DOWN)
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun bindTopBar() {
        val openConnect = View.OnClickListener { showConnectSheet() }
        findViewById<View>(R.id.statusBar).setOnClickListener(openConnect)
        findViewById<ImageButton>(R.id.btnConnectTv).setOnClickListener(openConnect)
    }

    private fun bindRemoteButtons() {
        // Row 1: Mute | Power
        bindKeyButton(findViewById(R.id.btnMute), TvKeyCodes.KEYCODE_VOLUME_MUTE)
        bindKeyButton(findViewById(R.id.btnPower), TvKeyCodes.KEYCODE_POWER)

        // Row 2: Bookmark (Watchlist) | Google Assistant | Settings
        bindKeyButton(findViewById(R.id.btnBookmark), TvKeyCodes.KEYCODE_BOOKMARK)
        bindKeyButton(findViewById(R.id.btnAssistant), TvKeyCodes.KEYCODE_VOICE_ASSIST)
        bindKeyButton(findViewById(R.id.btnSettings), TvKeyCodes.KEYCODE_SETTINGS)

        // Row 3: Custom sculpted D-Pad Ring + Center OK
        dpadView.onZonePress = { zone ->
            val key = when (zone) {
                DpadView.Zone.UP -> TvKeyCodes.KEYCODE_DPAD_UP
                DpadView.Zone.DOWN -> TvKeyCodes.KEYCODE_DPAD_DOWN
                DpadView.Zone.LEFT -> TvKeyCodes.KEYCODE_DPAD_LEFT
                DpadView.Zone.RIGHT -> TvKeyCodes.KEYCODE_DPAD_RIGHT
                DpadView.Zone.OK -> TvKeyCodes.KEYCODE_DPAD_CENTER
                DpadView.Zone.NONE -> null
            }
            if (key != null) sendTvKey(key, hapticView = null)
        }

        // Row 4: Back | Home | TV Guide
        bindKeyButton(findViewById(R.id.btnBack), TvKeyCodes.KEYCODE_BACK)
        bindKeyButton(findViewById(R.id.btnHome), TvKeyCodes.KEYCODE_HOME)
        bindKeyButton(findViewById(R.id.btnTvGuide), TvKeyCodes.KEYCODE_TV)

        // Row 5-6: Input/Menu | Vol +/- (hold-to-repeat) | P+/P- (hold-to-repeat)
        bindKeyButton(findViewById(R.id.btnInput), TvKeyCodes.KEYCODE_TV_INPUT)
        bindKeyButton(findViewById(R.id.btnMenu), TvKeyCodes.KEYCODE_MENU)
        bindRepeatingButton(findViewById(R.id.btnVolUp), TvKeyCodes.KEYCODE_VOLUME_UP)
        bindRepeatingButton(findViewById(R.id.btnVolDown), TvKeyCodes.KEYCODE_VOLUME_DOWN)
        bindRepeatingButton(findViewById(R.id.btnChUp), TvKeyCodes.KEYCODE_CHANNEL_UP)
        bindRepeatingButton(findViewById(R.id.btnChDown), TvKeyCodes.KEYCODE_CHANNEL_DOWN)

        // Row 7: Switch (Last Channel, long-press = Info) | Keyboard | Number Pad & Media
        val btnSwitch = findViewById<ImageButton>(R.id.btnSwitch)
        btnSwitch.setOnClickListener {
            vibrate(it)
            sendTvKey(TvKeyCodes.KEYCODE_LAST_CHANNEL, hapticView = null)
        }
        btnSwitch.setOnLongClickListener {
            vibrate(it)
            sendTvKey(TvKeyCodes.KEYCODE_INFO, hapticView = null)
            true
        }

        findViewById<ImageButton>(R.id.btnKeyboard).setOnClickListener {
            vibrate(it)
            showKeyboardSheet()
        }

        findViewById<ImageButton>(R.id.btnNumpad).setOnClickListener {
            vibrate(it)
            showNumpadSheet()
        }

        // Rows 8-10: Three White Split Pill Shortcut Bars (long-press any to edit link!)
        bindShortcutButton(findViewById(R.id.btnNetflix), RemotePrefs.SHORTCUT_NETFLIX)
        bindShortcutButton(findViewById(R.id.btnPrime), RemotePrefs.SHORTCUT_PRIME)
        bindShortcutButton(findViewById(R.id.btnGuard), RemotePrefs.SHORTCUT_GUARD)
        bindShortcutButton(findViewById(R.id.btnMedia), RemotePrefs.SHORTCUT_MEDIA)
        bindShortcutButton(findViewById(R.id.btnYoutube), RemotePrefs.SHORTCUT_YOUTUBE)
        bindShortcutButton(findViewById(R.id.btnTclChannel), RemotePrefs.SHORTCUT_TCL_CHANNEL)
    }

    private fun bindKeyButton(view: View, keyCode: Int) {
        view.setOnClickListener {
            sendTvKey(keyCode, hapticView = it)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindRepeatingButton(view: View, keyCode: Int) {
        val handler = Handler(Looper.getMainLooper())
        var active = false
        val repeater = object : Runnable {
            override fun run() {
                if (active) {
                    sendTvKey(keyCode, hapticView = view)
                    handler.postDelayed(this, 150L)
                }
            }
        }
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    active = true
                    v.isPressed = true
                    sendTvKey(keyCode, hapticView = v)
                    handler.postDelayed(repeater, 420L)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    active = false
                    v.isPressed = false
                    handler.removeCallbacks(repeater)
                    true
                }
                else -> false
            }
        }
    }

    private fun bindShortcutButton(view: View, shortcut: ShortcutConfig) {
        view.setOnClickListener {
            vibrate(it)
            val link = prefs.getShortcutLink(shortcut)
            val sent = remoteClient.sendAppLink(link)
            flashLed(sent)
            if (!sent) {
                promptNotConnected()
            }
        }
        view.setOnLongClickListener {
            vibrate(it)
            showEditShortcutDialog(shortcut)
            true
        }
    }

    private fun sendTvKey(keyCode: Int, hapticView: View? = statusBarForFallback()) {
        if (hapticView != null) vibrate(hapticView)
        val sent = remoteClient.sendKey(keyCode, TvKeyCodes.DIR_SHORT)
        flashLed(sent)
        if (!sent) {
            promptNotConnected()
        }
    }

    private fun statusBarForFallback(): View? = null

    private fun vibrate(view: View) {
        if (prefs.hapticsEnabled) {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }

    private fun flashLed(success: Boolean) {
        val color = if (success) Color.parseColor("#22C55E") else Color.parseColor("#EF4444")
        ledIndicator.background = makeCircle(color)
        uiHandler.removeCallbacks(resetLedRunnable)
        uiHandler.postDelayed(resetLedRunnable, 140L)
    }

    private val resetLedRunnable = Runnable {
        ledIndicator.background = makeCircle(Color.parseColor("#2B313A"))
    }

    private fun updateStatusDot(color: Int) {
        statusDot.background = makeCircle(color)
    }

    private fun makeCircle(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun promptNotConnected() {
        Toast.makeText(this, "Pehle upar tap karke apni TCL TV connect karein", Toast.LENGTH_SHORT).show()
        showConnectSheet()
    }

    private fun observeClientState() {
        lifecycleScope.launch {
            remoteClient.state.collectLatest { state ->
                when (state) {
                    is ConnectionState.Disconnected -> {
                        updateStatusDot(getColor(R.color.status_disconnected))
                        statusText.text = getString(R.string.status_tap_to_connect)
                        volumeBadge.visibility = View.GONE
                    }
                    is ConnectionState.Connecting -> {
                        updateStatusDot(getColor(R.color.status_connecting))
                        statusText.text = "Connecting ${state.host}..."
                    }
                    is ConnectionState.PairingPrompt -> {
                        updateStatusDot(getColor(R.color.status_connecting))
                        statusText.text = "TV par code check karein..."
                        connectSheet?.dismiss()
                        showPairingCodeDialog(state.host, state.tvName)
                    }
                    is ConnectionState.Connected -> {
                        if (state.isOn) {
                            updateStatusDot(getColor(R.color.status_connected))
                            statusText.text = "${state.tvName} • Connected"
                        } else {
                            updateStatusDot(getColor(R.color.status_standby))
                            statusText.text = "${state.tvName} • Standby"
                        }
                    }
                    is ConnectionState.Error -> {
                        updateStatusDot(getColor(R.color.status_disconnected))
                        statusText.text = state.message
                    }
                }
            }
        }

        lifecycleScope.launch {
            remoteClient.volume.collectLatest { vol ->
                if (vol == null) {
                    volumeBadge.visibility = View.GONE
                } else {
                    volumeBadge.visibility = View.VISIBLE
                    volumeBadge.text = if (vol.muted) "MUTED" else "VOL ${vol.level}"
                    volumeBadge.setTextColor(
                        if (vol.muted) getColor(R.color.brand_tcl_red) else getColor(R.color.text_secondary)
                    )
                }
            }
        }
    }

    private fun showConnectSheet() {
        if (connectSheet?.isShowing == true) return
        val sheet = BottomSheetDialog(this, R.style.BottomSheetDialogDark)
        val view = layoutInflater.inflate(R.layout.sheet_connect, null)
        sheet.setContentView(view)
        connectSheet = sheet

        val discoveredList = view.findViewById<LinearLayout>(R.id.discoveredList)
        val emptyText = view.findViewById<TextView>(R.id.emptyScanText)
        val scanProgress = view.findViewById<ProgressBar>(R.id.scanProgress)
        val btnRescan = view.findViewById<TextView>(R.id.btnRescan)
        val etIp = view.findViewById<EditText>(R.id.etIpAddress)
        val btnConnect = view.findViewById<MaterialButton>(R.id.btnManualConnect)
        val btnPair = view.findViewById<MaterialButton>(R.id.btnManualPair)
        val switchHaptics = view.findViewById<MaterialSwitch>(R.id.switchHaptics)

        etIp.setText(prefs.lastTvHost.orEmpty())
        switchHaptics.isChecked = prefs.hapticsEnabled
        switchHaptics.setOnCheckedChangeListener { _, checked ->
            prefs.hapticsEnabled = checked
            dpadView.hapticsEnabled = checked
            touchpadView.hapticsEnabled = checked
        }

        fun renderDiscovered(tvs: List<DiscoveredTv>) {
            discoveredList.removeAllViews()
            if (tvs.isEmpty()) {
                emptyText.visibility = View.VISIBLE
                return
            }
            emptyText.visibility = View.GONE
            for (tv in tvs) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setBackgroundResource(R.drawable.btn_sheet_key)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                    isClickable = true
                    isFocusable = true
                }
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val nameView = TextView(this).apply {
                    text = tv.name
                    setTextColor(getColor(R.color.text_primary))
                    textSize = 14.5f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                }
                val hostView = TextView(this).apply {
                    text = tv.host
                    setTextColor(getColor(R.color.text_secondary))
                    textSize = 12f
                }
                val actionView = TextView(this).apply {
                    text = if (prefs.lastTvHost == tv.host && prefs.isPaired) "Connect" else "Pair"
                    setTextColor(getColor(R.color.status_connecting))
                    textSize = 13f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
                }
                col.addView(nameView)
                col.addView(hostView)
                row.addView(col)
                row.addView(actionView)
                row.setOnClickListener {
                    etIp.setText(tv.host)
                    if (prefs.lastTvHost == tv.host && prefs.isPaired) {
                        sheet.dismiss()
                        remoteClient.connect(tv.host, tv.name)
                    } else {
                        beginPairing(tv.host, tv.name)
                    }
                }
                discoveredList.addView(row)
            }
        }

        fun startScan() {
            scanProgress.visibility = View.VISIBLE
            tvDiscovery.start(
                onUpdated = { renderDiscovered(it) },
                onError = { err ->
                    scanProgress.visibility = View.GONE
                    emptyText.text = err
                }
            )
        }

        btnRescan.setOnClickListener { startScan() }

        btnConnect.setOnClickListener {
            val ip = etIp.text.toString().trim()
            if (ip.isEmpty()) {
                Toast.makeText(this, "TV ka IP address likhein", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            sheet.dismiss()
            if (prefs.lastTvHost == ip && prefs.isPaired) {
                remoteClient.connect(ip, prefs.lastTvName ?: ip)
            } else {
                beginPairing(ip, ip)
            }
        }

        btnPair.setOnClickListener {
            val ip = etIp.text.toString().trim()
            if (ip.isEmpty()) {
                Toast.makeText(this, "TV ka IP address likhein", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            beginPairing(ip, ip)
        }

        sheet.setOnDismissListener {
            tvDiscovery.stop()
            connectSheet = null
        }

        startScan()
        sheet.show()
    }

    private fun beginPairing(host: String, tvName: String) {
        lifecycleScope.launch {
            Toast.makeText(this@MainActivity, "$host se pairing shuru ho rahi hai...", Toast.LENGTH_SHORT).show()
            val result = remoteClient.startPairing(host, tvName)
            result.onFailure { err ->
                Toast.makeText(
                    this@MainActivity,
                    "Pairing fail: ${err.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun showPairingCodeDialog(host: String, tvName: String) {
        pairingDialog?.dismiss()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(14), dp(22), dp(4))
        }
        val info = TextView(this).apply {
            text = "Aapki TCL TV ($tvName) ki screen par jo 6-character code dikh raha hai woh yahan enter karein (0-9, A-F):"
            setTextColor(getColor(R.color.text_secondary))
            textSize = 13.5f
        }
        val input = EditText(this).apply {
            hint = "e.g. A1B2C3"
            inputType = InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            filters = arrayOf(InputFilter.AllCaps(), InputFilter.LengthFilter(6))
            textSize = 20f
            letterSpacing = 0.25f
            gravity = android.view.Gravity.CENTER
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(Color.parseColor("#6B7280"))
            setBackgroundResource(R.drawable.btn_sheet_key)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        container.addView(info)
        container.addView(input)

        val dialog = AlertDialog.Builder(this)
            .setTitle("TV Pairing Code")
            .setView(container)
            .setCancelable(false)
            .setNegativeButton("Cancel") { _, _ ->
                remoteClient.cancelPairing()
                updateStatusDot(getColor(R.color.status_disconnected))
                statusText.text = getString(R.string.status_tap_to_connect)
            }
            .setPositiveButton("Pair", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val code = input.text.toString().trim().uppercase()
                if (code.length != 6) {
                    input.error = "Pooray 6 characters enter karein"
                    return@setOnClickListener
                }
                lifecycleScope.launch {
                    val finish = remoteClient.finishPairing(code)
                    finish.onSuccess { (pairedHost, pairedName) ->
                        prefs.saveTv(pairedHost, pairedName, paired = true)
                        dialog.dismiss()
                        Toast.makeText(
                            this@MainActivity,
                            "Mubarak! $pairedName pair ho gayi.",
                            Toast.LENGTH_SHORT
                        ).show()
                        remoteClient.connect(pairedHost, pairedName)
                    }.onFailure { err ->
                        input.error = err.message ?: "Code ghalat hai"
                    }
                }
            }
        }

        pairingDialog = dialog
        dialog.show()
    }

    private fun showKeyboardSheet() {
        val sheet = BottomSheetDialog(this, R.style.BottomSheetDialogDark)
        val view = layoutInflater.inflate(R.layout.sheet_keyboard, null)
        sheet.setContentView(view)

        val etText = view.findViewById<EditText>(R.id.etTvText)
        val btnSend = view.findViewById<MaterialButton>(R.id.btnSendText)
        val btnDel = view.findViewById<MaterialButton>(R.id.btnKeyDel)
        val btnEnter = view.findViewById<MaterialButton>(R.id.btnKeyEnter)

        fun sendCurrentText() {
            val txt = etText.text.toString()
            if (txt.isEmpty()) return
            val ok = remoteClient.sendText(txt)
            flashLed(ok)
            if (ok) {
                etText.text.clear()
            } else {
                promptNotConnected()
            }
        }

        btnSend.setOnClickListener {
            vibrate(it)
            sendCurrentText()
        }
        etText.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendCurrentText()
                true
            } else false
        }
        btnDel.setOnClickListener {
            sendTvKey(TvKeyCodes.KEYCODE_DEL, hapticView = it)
        }
        btnEnter.setOnClickListener {
            sendTvKey(TvKeyCodes.KEYCODE_ENTER, hapticView = it)
        }

        sheet.show()
    }

    private fun showNumpadSheet() {
        val sheet = BottomSheetDialog(this, R.style.BottomSheetDialogDark)
        val view = layoutInflater.inflate(R.layout.sheet_numpad, null)
        sheet.setContentView(view)

        val mappings = listOf(
            R.id.num0 to TvKeyCodes.KEYCODE_0,
            R.id.num1 to TvKeyCodes.KEYCODE_1,
            R.id.num2 to TvKeyCodes.KEYCODE_2,
            R.id.num3 to TvKeyCodes.KEYCODE_3,
            R.id.num4 to TvKeyCodes.KEYCODE_4,
            R.id.num5 to TvKeyCodes.KEYCODE_5,
            R.id.num6 to TvKeyCodes.KEYCODE_6,
            R.id.num7 to TvKeyCodes.KEYCODE_7,
            R.id.num8 to TvKeyCodes.KEYCODE_8,
            R.id.num9 to TvKeyCodes.KEYCODE_9,
            R.id.keyPrev to TvKeyCodes.KEYCODE_MEDIA_PREVIOUS,
            R.id.keyRew to TvKeyCodes.KEYCODE_MEDIA_REWIND,
            R.id.keyPlayPause to TvKeyCodes.KEYCODE_MEDIA_PLAY_PAUSE,
            R.id.keyFwd to TvKeyCodes.KEYCODE_MEDIA_FAST_FORWARD,
            R.id.keyNext to TvKeyCodes.KEYCODE_MEDIA_NEXT,
            R.id.keyInfo to TvKeyCodes.KEYCODE_INFO,
            R.id.keySubtitles to TvKeyCodes.KEYCODE_CAPTIONS,
            R.id.colorRed to TvKeyCodes.KEYCODE_PROG_RED,
            R.id.colorGreen to TvKeyCodes.KEYCODE_PROG_GREEN,
            R.id.colorYellow to TvKeyCodes.KEYCODE_PROG_YELLOW,
            R.id.colorBlue to TvKeyCodes.KEYCODE_PROG_BLUE
        )

        for ((id, code) in mappings) {
            view.findViewById<View>(id).setOnClickListener {
                sendTvKey(code, hapticView = it)
            }
        }

        sheet.show()
    }

    private fun showEditShortcutDialog(shortcut: ShortcutConfig) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(12), dp(22), dp(4))
        }
        val hint = TextView(this).apply {
            text = "${shortcut.label} button ka launch link ya package URI set karein (e.g. market://launch?id=com.tcl.guard):"
            setTextColor(getColor(R.color.text_secondary))
            textSize = 12.5f
        }
        val input = EditText(this).apply {
            setText(prefs.getShortcutLink(shortcut))
            setTextColor(getColor(R.color.text_primary))
            textSize = 14f
            setBackgroundResource(R.drawable.btn_sheet_key)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        container.addView(hint)
        container.addView(input)

        AlertDialog.Builder(this)
            .setTitle("${shortcut.label} Shortcut")
            .setView(container)
            .setNeutralButton("Reset Default") { _, _ ->
                prefs.setShortcutLink(shortcut, shortcut.defaultLink)
                Toast.makeText(this, "Default link restore ho gaya", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val value = input.text.toString().trim()
                if (value.isNotEmpty()) {
                    prefs.setShortcutLink(shortcut, value)
                    Toast.makeText(this, "Save ho gaya!", Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    private fun applyNavMode(touchpad: Boolean, persist: Boolean) {
        if (persist) {
            prefs.isTouchpadMode = touchpad
        }
        dpadView.visibility = if (touchpad) View.GONE else View.VISIBLE
        touchpadView.visibility = if (touchpad) View.VISIBLE else View.GONE

        if (touchpad) {
            tabTouchpad.setBackgroundResource(R.drawable.bg_mode_tab_active)
            tabTouchpad.setTextColor(getColor(R.color.text_primary))
            tabDpad.background = null
            tabDpad.setTextColor(getColor(R.color.text_secondary))
        } else {
            tabDpad.setBackgroundResource(R.drawable.bg_mode_tab_active)
            tabDpad.setTextColor(getColor(R.color.text_primary))
            tabTouchpad.background = null
            tabTouchpad.setTextColor(getColor(R.color.text_secondary))
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
