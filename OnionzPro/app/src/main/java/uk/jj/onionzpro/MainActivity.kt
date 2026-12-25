// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.widget.Toast
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import java.util.concurrent.Executors
import org.mozilla.geckoview.WebResponse
import uk.jj.onionzpro.engine.ArchiveFetcher
import uk.jj.onionzpro.engine.BrowserEngine
import uk.jj.onionzpro.engine.LiveBrowser
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.BaseAdapter
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private enum class Page(val title: Int, val icon: String) {
        HOME(R.string.home, "⌂"),
        BROWSER(R.string.browser, "◎"),
        LIBRARY(R.string.library, "☆"),
        SETTINGS(R.string.settings, "⚙"),
        GUIDE(R.string.start_here, "‹"),
        ABOUT_WEB(R.string.website, "◎"),
        ARCHIVE(R.string.archive, "▤"),
        DOWNLOADS(R.string.downloads, "↓")
    }

    private val lightTheme get() = when (prefs.getString("theme", "dark")) {
        "light" -> true
        "system" -> resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK !=
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        else -> false
    }
    private val ink get() = if (lightTheme) Color.rgb(250, 247, 239) else Color.rgb(17, 16, 15)
    private val panel get() = if (lightTheme) Color.rgb(240, 233, 219) else Color.rgb(30, 28, 25)
    private val edge get() = if (lightTheme) Color.rgb(213, 200, 174) else Color.rgb(57, 48, 32)
    private val gold get() = if (lightTheme) Color.rgb(153, 102, 12) else Color.rgb(246, 205, 100)
    private val ivory get() = if (lightTheme) Color.rgb(36, 27, 19) else Color.rgb(247, 242, 231)
    private val secondary get() = if (lightTheme) Color.rgb(81, 69, 54) else Color.rgb(188, 180, 163)
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("interface", Context.MODE_PRIVATE) }
    private val library by lazy { PrivateLibrary(this) }
    private val app by lazy { application as OnionzApplication }
    private val vault by lazy { app.vault }
    private val content by lazy { app.content }
    private val pinyin by lazy {
        assets.open("pinyin.tsv").bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() && !it.startsWith('#') }
                .associate { it.substringBefore('\t') to it.substringAfter('\t') }
        }
    }
    private val io = Executors.newSingleThreadExecutor()
    private val archiveIo = Executors.newSingleThreadExecutor()
    private val searchIo = Executors.newSingleThreadExecutor()
    private val transferIo = Executors.newSingleThreadExecutor()
    private var live: LiveBrowser? = null
    @Volatile private var privateFetch: ArchiveFetcher? = null
    @Volatile private var discoveryCrawl: DiscoveryCrawler? = null
    @Volatile private var activeBody: java.io.InputStream? = null
    private var downloadGeneration = -1L
    private var browserAddress: EditText? = null
    private var browserIndicator: TextView? = null
    private var committedOrigin: TextView? = null
    private var retryConnection: TextView? = null
    private var topIndicator: TextView? = null
    private var browserFrame: FrameLayout? = null
    private var reflectedAddress = ""
    private var starterDisplayed = false
    private var typedOnionAddress = ""
    private var aboutAddress = AboutPage.WEBSITE.url
    private var strictProtection = false
    @Volatile private var captureVersion = 0
    private var archiveStatus: Int = R.string.archive_manual
    private var archiveStatusView: TextView? = null
    private var archiveProgress: CrawlState? = null
    private var archiveOffset = 0
    private data class ArchiveSearch(val filters: Triple<String, String, String>, val revision: Long,
                                     val sort: String, val savedOnly: Boolean,
                                     val matches: PrivateContent.SearchSlice<PrivateContent.PageMatch>)
    private var archiveMatches: ArchiveSearch? = null
    private var archiveSearchTask: java.util.concurrent.Future<*>? = null
    private var crawlRunning = false
    private var resumeCrawlOnReturn = false
    private var archiveOwnsRoute = false
    @Volatile private var historyGeneration = 0
    private var transferName: String? = null
    private var transferBytes = 0L
    private var transferTotal = 0L
    private var transferLabel: TextView? = null
    private var transferCard: View? = null
    private var downloadCommit: DownloadCommit? = null
    private var privateKeyboard: AlertDialog? = null
    private var archiveSearch = ""
    private var archiveCollection = ""
    private var archiveSite = ""
    private var archiveSort = "relevance"
    private var archiveSavedOnly = false
    private var foreground = false
    private var page = Page.HOME
    private var libraryFilter = ""
    private var unlocked = false
    private var showingIntro = false
    private var promptCancellation: CancellationSignal? = null
    private var activeDialog: AlertDialog? = null
    private var downloadConsent: AlertDialog? = null
    private var interruptedInterface = false
    private var unregisterBackCallback: (() -> Unit)? = null
    private val networkChanged: () -> Unit = {
        BrowserEngine.existing()?.networkChanged()
        if (!app.networkGuard.allowNetwork()) {
            if (crawlRunning) resumeCrawlOnReturn = true
            cancelCrawl()
            stopDownload()
        } else if (foreground && unlocked) {
            if (page in LIVE_PAGES) live?.onForeground(true)
            if (resumeCrawlOnReturn && !crawlRunning) {
                resumeCrawlOnReturn = false
                resumePausedCrawl()
            }
        }
        if (foreground && unlocked && !showingIntro) refreshBrowser()
    }
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                DiscoveryJob.visible(false)
                val continueDiscovery = crawlRunning && archiveProgress?.discovery == true
                cancelAuthentication()
                cancelPrivateWork()
                live?.end()
                discardPrivateInterface()
                lockInterface()
                if (continueDiscovery) DiscoveryJob.continuation(this@MainActivity)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app.networkGuard.observe(networkChanged)
        app.networkGuard.changed()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.setDecorFitsSystemWindows(false)
        if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        window.decorView.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenOff, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(screenOff, filter)
        }
        unlocked = !appLockEnabled()
        strictProtection = prefs.getBoolean("strictProtection", false)
        if (savedInstanceState == null) {
            intro()
        } else {
            render()
        }
    }

    private var languageResources: android.content.res.Resources? = null

    /** On-screen text follows the phone, or the language chosen in Settings. */
    override fun getResources(): android.content.res.Resources = languageResources ?: super.getResources()

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        languageResources = AppLanguage.resources(base)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        languageResources = AppLanguage.resources(baseContext)
        if (!showingIntro && !isFinishing && !isDestroyed) render()
    }

    override fun onStart() {
        super.onStart()
        DiscoveryJob.visible(true)
        foreground = true
        if (vaultSealed() && unlocked && !vault.isOpen()) {
            unlocked = false
            if (!showingIntro) render()
        }
        live?.onForeground(unlocked)
        if (interruptedInterface && !showingIntro) {
            interruptedInterface = false
            render()
        }
    }

    override fun onStop() {
        super.onStop()
        DiscoveryJob.visible(false)
        val continueDiscovery = crawlRunning && archiveProgress?.discovery == true
        foreground = false
        fileAccess = false
        cancelAuthentication()
        cancelPrivateWork()
        live?.onForeground(false)
        live?.end()
        discardPrivateInterface()
        lockInterface()
        if (continueDiscovery) DiscoveryJob.continuation(this)
    }

    override fun onPause() {
        super.onPause()
        if (isInMultiWindowMode) {
            foreground = false
            cancelAuthentication()
            cancelPrivateWork()
            live?.onForeground(false)
            live?.end()
            discardPrivateInterface()
            lockInterface()
        }
    }

    override fun onResume() {
        super.onResume()
        DiscoveryJob.visible(true)
        foreground = true
        runDocumentTask()
        live?.onForeground(unlocked)
        if (interruptedInterface && !showingIntro) {
            interruptedInterface = false
            render()
        }
    }

    private var copiedText: String? = null
    private var clipboardClearDue = false

    /** Copies text marked sensitive, then removes it from the clipboard after a minute if it is still there. */
    private fun copySensitive(label: String, value: String) {
        val clip = android.content.ClipData.newPlainText(label, value)
        clip.description.extras = android.os.PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        runCatching { getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(clip) }
        copiedText = value
        clipboardClearDue = false
        handler.removeCallbacks(clearCopiedText)
        handler.postDelayed(clearCopiedText, CLIPBOARD_CLEAR_MS)
    }

    private val clearCopiedText = Runnable {
        clipboardClearDue = true
        clearClipboardIfOurs()
    }

    private fun clearClipboardIfOurs() {
        val ours = copiedText ?: return
        if (!clipboardClearDue || !hasWindowFocus()) return
        val clipboard = getSystemService(android.content.ClipboardManager::class.java)
        runCatching {
            val current = clipboard.primaryClip
            val text = if (current != null && current.itemCount > 0) current.getItemAt(0).text?.toString() else null
            if (text == ours) clipboard.clearPrimaryClip()
        }
        copiedText = null
        clipboardClearDue = false
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Android only lets a focused app read the clipboard, so a clear that fell due in the background runs here.
        if (hasFocus) clearClipboardIfOurs()
    }

    private fun discardPrivateInterface() {
        privateKeyboard?.dismiss()
        activeDialog?.dismiss()
        activeDialog = null
        downloadConsent?.dismiss()
        browserAddress?.text?.clear()
        reflectedAddress = ""
        libraryFilter = ""
        archiveSearch = ""
        archiveCollection = ""
        archiveSite = ""
        archiveOffset = 0
        if (page in LIVE_PAGES) page = Page.HOME
        interruptedInterface = true
    }

    private fun lockInterface() {
        vault.lock()
        live?.engine()?.setRememberedScripts(emptyArray())
        if (appLockEnabled() && unlocked) {
            unlocked = false
            activeDialog?.dismiss()
            activeDialog = null
            libraryFilter = ""
            if (!showingIntro && !isFinishing) render()
        }
    }

    override fun onDestroy() {
        app.networkGuard.remove(networkChanged)
        handler.removeCallbacksAndMessages(null)
        cancelAuthentication()
        activeDialog?.dismiss()
        privateKeyboard?.dismiss()
        unregisterBackCallback?.invoke()
        unregisterReceiver(screenOff)
        cancelPrivateWork()
        live?.detach()
        live = null
        vault.lock()
        io.shutdown()
        archiveIo.shutdownNow()
        searchIo.shutdownNow()
        transferIo.shutdownNow()
        super.onDestroy()
    }

    // Android 13 and higher use the dispatcher installed in render.
    @SuppressLint("GestureBackNavigation")
    @Deprecated("Used for Android 11 and 12 back navigation")
    override fun onBackPressed() {
        if (page != Page.HOME && !showingIntro && unlocked) {
            goBackInApp()
        } else {
            super.onBackPressed()
        }
    }

    private fun intro() {
        showingIntro = true
        val frame = FrameLayout(this).apply { setBackgroundColor(ink) }
        val field = IntroLight(this, ink, gold)
        frame.addView(field, FrameLayout.LayoutParams(-1, -1))
        val content = column().apply {
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(16), dp(24), dp(16))
        }
        content.addView(mark(136, 136))
        content.addView(text(getString(R.string.app_name), 37f, ivory, bold = true).apply {
            gravity = Gravity.CENTER
            letterSpacing = -0.035f
        })
        content.addView(text(getString(R.string.privacy_by_design), 15f, gold).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        })
        val safeArea = ScrollView(this).apply {
            isFillViewport = true
            addView(content, FrameLayout.LayoutParams(-1, -2))
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        }
        frame.addView(safeArea, FrameLayout.LayoutParams(-1, -1))
        setContentView(frame)
        safeArea.requestApplyInsets()
        if (ValueAnimator.areAnimatorsEnabled()) {
            content.alpha = 0f
            content.translationY = dp(12).toFloat()
            content.animate().alpha(1f).translationY(0f).setDuration(530).start()
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1580
                addUpdateListener { field.progress = it.animatedValue as Float }
                start()
            }
        } else {
            field.progress = 1f
        }
        handler.postDelayed({
            if (!isFinishing && !isDestroyed) {
                showingIntro = false
                render()
            }
        }, 2000)
    }

    private fun render() {
        unregisterBackCallback?.invoke()
        unregisterBackCallback = null
        if (android.os.Build.VERSION.SDK_INT >= 33 && unlocked && page != Page.HOME) {
            val callback = android.window.OnBackInvokedCallback { goBackInApp() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                callback
            )
            unregisterBackCallback = { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback) }
        }
        browserAddress = null
        browserIndicator = null
        committedOrigin = null
        retryConnection = null
        browserFrame = null
        archiveStatusView = null
        transferLabel = null
        transferCard = null
        runDocumentTask()
        val root = column().apply { setBackgroundColor(ink) }
        window.insetsController?.setSystemBarsAppearance(
            if (lightTheme) android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS else 0,
            android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        )
        val safe = resources.displayMetrics
        val heading = column().apply { setPadding(dp(22), dp(14), dp(22), dp(12)) }
        val top = row().apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(mark(46, 46))
        top.addView(text(getString(R.string.app_name), 22f, ivory, true).apply {
            setPadding(dp(4), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(View(this).apply {
            background = shape(gold, 20)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(6), dp(6)))
        topIndicator = text(getString(connectionLabel()), 12f, secondary).apply {
            setPadding(dp(7), 0, 0, 0)
            maxWidth = (safe.widthPixels * .34f).toInt()
        }
        top.addView(topIndicator)
        heading.addView(top)
        val compactBrowser = unlocked && page in LIVE_PAGES &&
            (resources.configuration.screenHeightDp <= 560 || resources.configuration.fontScale >= 1.4f)
        if (!compactBrowser) root.addView(heading)

        val scrolling = ScrollView(this).apply {
            clipToPadding = false
            isFillViewport = true
        }
        val body = column().apply {
            if (unlocked && page in LIVE_PAGES) {
                val side = dp(if (compactBrowser) 8 else 14)
                setPadding(side, dp(3), side, 0)
            } else setPadding(dp(22), dp(8), dp(22), dp(24))
        }
        if (unlocked && (page in LIVE_PAGES || page == Page.LIBRARY)) {
            root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        } else {
            scrolling.addView(body, FrameLayout.LayoutParams(-1, -2))
            root.addView(scrolling, LinearLayout.LayoutParams(-1, 0, 1f))
        }

        if (!unlocked) {
            section(body, getString(R.string.app_lock), getString(R.string.locked_message))
            body.addView(button(getString(R.string.unlock), primary = true) {
                if (pinEnabled()) pinDialog(false) else {
                    // A device lock from 1.2.0 or earlier is sealed to the Keystore on its first unlock.
                    val sealed = runCatching(vault::authLockConfigured).getOrDefault(true)
                    vaultDeviceLock(enrol = !sealed) { opened ->
                        if (opened) {
                            unlocked = true
                            render()
                        }
                    }
                }
            })
            if (pinEnabled() && runCatching(vault::biometricsConfigured).getOrDefault(false)) {
                spacer(body, 8)
                body.addView(button(getString(R.string.biometric_unlock)) { vaultBiometrics(false) })
            }
        } else {
            when (page) {
                Page.HOME -> home(body)
                Page.BROWSER -> browser(body, false)
                Page.ABOUT_WEB -> browser(body, true)
                Page.ARCHIVE -> archive(body)
                Page.DOWNLOADS -> downloads(body)
                Page.LIBRARY -> favourites(body)
                Page.SETTINGS -> settings(body)
                Page.GUIDE -> guide(body)
            }
        }

        val nav = row().apply {
            setBackgroundColor(Color.rgb(24, 22, 20))
            gravity = Gravity.CENTER_VERTICAL
        }
        if (unlocked) {
            root.addView(View(this).apply { setBackgroundColor(edge) }, LinearLayout.LayoutParams(-1, dp(1)))
            Page.entries.take(4).forEach { destination ->
                val selected = page == destination
                nav.addView(column().apply {
                    gravity = Gravity.CENTER
                    minimumHeight = dp(64)
                    setPadding(dp(1), dp(5), dp(1), dp(5))
                    isSelected = selected
                    isFocusable = true
                    // One tap opens the page; the shared column style would otherwise take focus on the first tap.
                    isFocusableInTouchMode = false
                    contentDescription = getString(destination.title)
                    background = RippleDrawable(ColorStateList.valueOf(0x24F6CD64), null, shape(Color.WHITE, 0))
                    addView(text(destination.icon, 22f, if (selected) gold else secondary).apply {
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    })
                    addView(text(getString(destination.title), 12f, if (selected) gold else secondary).apply {
                        gravity = Gravity.CENTER
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    })
                    setOnClickListener { open(destination) }
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            root.addView(nav)
        }

        root.setOnApplyWindowInsetsListener { _, insets ->
            val status = insets.getInsets(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout())
            val navigation = insets.getInsets(WindowInsets.Type.navigationBars())
            val keyboard = insets.getInsets(WindowInsets.Type.ime())
            val keyboardOpen = insets.isVisible(WindowInsets.Type.ime())
            root.setPadding(maxOf(status.left, navigation.left), status.top,
                maxOf(status.right, navigation.right), if (keyboardOpen) keyboard.bottom else 0)
            nav.visibility = if (keyboardOpen) View.GONE else View.VISIBLE
            nav.setPadding(0, 0, 0, navigation.bottom)
            scrolling.setPadding(0, 0, 0, if (!unlocked && !keyboardOpen) navigation.bottom else 0)
            insets
        }
        setContentView(root)
        root.requestApplyInsets()
        live?.show(unlocked && page in LIVE_PAGES)
        if (unlocked && foreground && resumeCrawlOnReturn && !crawlRunning && app.networkGuard.allowNetwork()) {
            resumeCrawlOnReturn = false
            handler.post { resumePausedCrawl() }
        }
        if (unlocked && foreground && !showingIntro && !crashChecked) {
            crashChecked = true
            handler.post { showCrashLog() }
        }
    }

    private var crashChecked = false

    /** Shows the last crash, kept only on this phone, so it can be copied and sent to the developer. */
    private fun showCrashLog() {
        if (!foreground || !unlocked || isFinishing || isDestroyed) return
        val record = CrashLog.pending(this) ?: return
        val body = ScrollView(this).apply {
            addView(text(record, 12f, ivory).apply {
                setPadding(dp(20), dp(10), dp(20), dp(10))
                setTextIsSelectable(true)
                typeface = android.graphics.Typeface.MONOSPACE
            })
        }
        showDialog(AlertDialog.Builder(this).setTitle(R.string.crash_log_title)
            .setMessage(R.string.crash_log_message).setView(body)
            .setPositiveButton(R.string.crash_log_copy) { _, _ ->
                val clip = android.content.ClipData.newPlainText(getString(R.string.crash_log_title), record)
                clip.description.extras = android.os.PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
                runCatching { getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(clip) }
                CrashLog.clear(this)
            }
            .setNegativeButton(R.string.crash_log_dismiss) { _, _ -> CrashLog.clear(this) })
    }

    private fun home(body: LinearLayout) {
        val hero = card().apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                if (lightTheme) intArrayOf(Color.rgb(250, 230, 174), Color.rgb(247, 241, 225), panel)
                else intArrayOf(Color.rgb(56, 43, 24), Color.rgb(26, 23, 19), panel)
            ).also { it.cornerRadius = dp(20).toFloat(); it.setStroke(dp(1), edge) }
        }
        hero.addView(text(getString(R.string.welcome_title), 34f, ivory, true).apply {
            letterSpacing = -.035f
            setPadding(0, dp(7), 0, dp(10))
        })
        hero.addView(text(getString(R.string.welcome_summary), 16f, secondary))
        spacer(hero, 19)
        hero.addView(button(getString(R.string.start_here), primary = true) { open(Page.GUIDE) })
        body.addView(hero)
        spacer(body, 17)
        section(body, getString(R.string.offline_library), getString(R.string.offline_library_body))
        body.addView(button(getString(R.string.open_library)) { open(Page.LIBRARY) })
        spacer(body, 8)
        body.addView(button(getString(R.string.archive)) { open(Page.ARCHIVE) })
    }

    @Suppress("DEPRECATION")
    private fun isFreshInstall(): Boolean = runCatching {
        val info = packageManager.getPackageInfo(packageName, 0)
        info.firstInstallTime == info.lastUpdateTime
    }.getOrDefault(false)

    private fun offerAutomaticCrawl(raw: String) {
        val address = crawlAddress(raw) ?: return
        val option = prefs.getInt("automaticCrawlChoice", 0)
        if (option == 1) return
        if (option == 0) {
            showDialog(AlertDialog.Builder(this).setTitle(R.string.automatic_crawl)
                .setMessage(R.string.automatic_crawl_help)
                .setNegativeButton(R.string.automatic_crawl_keep_off) { _, _ ->
                    prefs.edit().putInt("automaticCrawlChoice", 1).apply()
                }.setPositiveButton(R.string.automatic_crawl_enable) { _, _ ->
                    prefs.edit().putInt("automaticCrawlChoice", 2).apply()
                    offerAutomaticCrawl(address)
                })
            return
        }
        fun accept(candidate: String) {
            io.execute {
                val result = runCatching {
                    if (content.hasQueuedDiscovery(candidate)) null
                    else content.addDiscoverySource(CrawlLink(candidate, 0), CrawlPreferences.pageBudget(prefs))
                }
                runOnUiThread {
                    if (!foreground || !unlocked || isFinishing) return@runOnUiThread
                    result.onSuccess { state ->
                        if (state != null && !crawlRunning) {
                            if (prefs.getBoolean("crawlManuallyPaused", false) || state.exhaustedBudget()) {
                                toast(R.string.discovery_queued)
                            } else if (app.networkGuard.allowNetwork()) capture(state)
                            else toast(R.string.discovery_queued)
                        }
                    }.onFailure { message(R.string.private_data_unavailable) }
                }
            }
        }
        if ('?' in address) showDialog(AlertDialog.Builder(this).setTitle(R.string.crawl_sensitive_url_title)
            .setMessage(R.string.crawl_sensitive_url_description)
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.crawl_include_parameters) { _, _ -> accept(address) }
            .setPositiveButton(R.string.open_without_code) { _, _ -> accept(address.substringBefore('?')) })
        else accept(address)
    }

    private fun browser(body: LinearLayout, about: Boolean) {
        val scope = if (about) BrowserEngine.Scope.ABOUT else BrowserEngine.Scope.ONION
        val existing = if (about) aboutAddress else live?.let { it.address().ifBlank(it::requested) }.orEmpty()
        val starter = !about && existing.isBlank() && typedOnionAddress.isBlank() &&
            (!prefs.getBoolean("browserStarterSeen", false) && isFreshInstall() || starterDisplayed)
        val initial = if (starter) TOR_PROJECT_ONION else existing.ifBlank { typedOnionAddress }
        val field = edit(if (about) R.string.website else R.string.onion_address, initial, 4096).apply {
            isEnabled = !about
            setSingleLine()
        }
        browserAddress = field
        reflectedAddress = initial
        if (starter) {
            starterDisplayed = true
            prefs.edit().putBoolean("browserStarterSeen", true).apply()
            body.addView(text(getString(R.string.browser_starter), 14f, secondary))
        }
        if (!about) field.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                typedOnionAddress = s?.toString().orEmpty()
            }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        fun submit() {
            if (!admitNetwork()) return
            val entered = if (about) aboutAddress else field.text.toString()
            if (!about && DestinationPolicy.onion(entered) == null) {
                field.error = getString(R.string.invalid_address)
                return
            }
            field.error = null
            field.clearFocus()
            val current = browserEngine() ?: return
            browserFrame?.let(current::attach)
            current.onForeground(foreground)
            current.show(true)
            current.request(scope, entered, false)
            if (!about) {
                val demo = starterDisplayed && crawlAddress(entered) == TOR_PROJECT_ONION
                starterDisplayed = false
                if (!demo) offerAutomaticCrawl(entered)
            }
        }
        field.setOnKeyListener { _, key, event ->
            if (key == android.view.KeyEvent.KEYCODE_ENTER && event.action == android.view.KeyEvent.ACTION_UP) {
                submit()
                true
            } else false
        }
        body.addView(field, LinearLayout.LayoutParams(-1, -2))
        spacer(body, 6)
        body.addView(button(getString(R.string.open_page), true) { submit() }, LinearLayout.LayoutParams(-1, -2))
        val controls = row()
        fun control(symbol: String, label: Int, action: () -> Unit) {
            controls.addView(button(symbol, click = action).apply {
                minHeight = dp(48)
                setPadding(dp(9), 0, dp(9), 0)
                contentDescription = getString(label)
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        control("‹", R.string.open_guide_back, ::goBackInApp)
        control("↻", R.string.reload_page) { if (live?.requested().isNullOrEmpty()) submit() else live?.reload() }
        if (!about) control("▣", R.string.browser_tabs) { tabs() }
        if (!about) control("⋯", R.string.browser_controls) { browserControls() }
        control("×", R.string.end_session) {
            if (about) open(Page.SETTINGS)
            else {
                stopDownload()
                live?.end()
                field.setText("")
                typedOnionAddress = ""
                starterDisplayed = false
                reflectedAddress = ""
                refreshBrowser()
            }
        }
        body.addView(controls)
        if (app.networkGuard.showVpnNotice()) {
            body.addView(button(getString(R.string.vpn_notice)) { vpnSettings() })
        }
        if (app.networkGuard.mayCarryOn()) {
            body.addView(button(getString(R.string.vpn_carry_on)) { app.networkGuard.carryOn(); render() })
        }
        committedOrigin = text("", 13f, ivory, true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }.also(body::addView)
        browserIndicator = text(getString(connectionLabel()), 13f, secondary).apply {
            maxLines = if (about) 3 else 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }.also(body::addView)
        retryConnection = button(getString(R.string.retry_connection)) {
            val current = live
            if (current?.engine()?.requiresRestart() == true) {
                showDialog(AlertDialog.Builder(this).setMessage(R.string.engine_restart_explanation)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.close_browser_app) { _, _ ->
                        retryConnection?.isEnabled = false
                        current.end()
                        current.engine().shutdownForRestart {
                            finishAndRemoveTask()
                            android.os.Process.killProcess(android.os.Process.myPid())
                        }
                    })
            } else {
                current?.retry()
                if (current?.requested().isNullOrEmpty() && field.text.isNotBlank()) submit()
            }
        }.apply { visibility = View.GONE }.also(body::addView)
        val frame = FrameLayout(this).apply { setBackgroundColor(ink) }
        browserFrame = frame
        body.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        val active = live
        if (active != null) active.attach(frame)
        else frame.addView(text(getString(R.string.browse_intro), 17f, secondary).apply {
            gravity = Gravity.CENTER
            setPadding(dp(20), 0, dp(20), 0)
        }, FrameLayout.LayoutParams(-1, -1))
        if (about && active?.scope() != scope) submit()
        refreshBrowser()
    }

    private fun guide(body: LinearLayout) {
        body.addView(button(getString(R.string.open_guide_back)) { open(Page.HOME) })
        spacer(body, 16)
        title(body, getString(R.string.welcome_title))
        section(body, getString(R.string.guide_connect_title), getString(R.string.guide_connect_body))
        section(body, getString(R.string.guide_address_title), getString(R.string.guide_address_body))
        section(body, getString(R.string.discovery_guide_title), getString(R.string.discovery_guide))
        body.addView(button(getString(R.string.archive), true) { open(Page.ARCHIVE) })
        val example = card()
        example.addView(text(getString(R.string.official_onion_example), 19f, ivory, true))
        spacer(example, 8)
        example.addView(text(TOR_PROJECT_ONION, 14f, secondary))
        spacer(example, 12)
        example.addView(button(getString(R.string.open_guide_example), true) { openOnion(TOR_PROJECT_ONION) })
        spacer(example, 8)
        example.addView(button(getString(R.string.save_guide_example)) {
            val saved = runCatching { library.find(TOR_PROJECT_ONION) }.getOrElse {
                message(R.string.private_data_unavailable)
                return@button
            }
            editFavourite(saved, TOR_PROJECT_ONION, getString(R.string.official_onion_example))
        })
        body.addView(example)
        spacer(body, 12)
        section(body, getString(R.string.guide_finish_title), getString(R.string.guide_finish_body))
        section(body, getString(R.string.guide_limits_title), getString(R.string.guide_limits_body))
    }

    private fun favourites(body: LinearLayout) {
        title(body, getString(R.string.favourites))
        body.addView(button(getString(R.string.add_favourite), primary = true) { editFavourite(null) })
        spacer(body, 8)
        val libraryTools = row()
        libraryTools.addView(button(getString(R.string.archive)) { open(Page.ARCHIVE) }, LinearLayout.LayoutParams(0, -2, 1f))
        libraryTools.addView(button(getString(R.string.downloads)) { open(Page.DOWNLOADS) }, LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(libraryTools)
        spacer(body, 15)
        val searchBox = edit(R.string.search_favourites, libraryFilter, 180)
        body.addView(searchBox)
        spacer(body, 12)
        val status = text(getString(R.string.loading_favourites), 16f, secondary).also(body::addView)
        val list = ListView(this).apply {
            dividerHeight = dp(9)
            cacheColorHint = Color.TRANSPARENT
            setOnItemClickListener { parent, _, position, _ ->
                editFavourite(parent.getItemAtPosition(position) as Favourite)
            }
        }
        body.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        val adapter = object : BaseAdapter() {
            var entries = emptyList<Favourite>()
            override fun getCount() = entries.size
            override fun getItem(position: Int) = entries[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                val item = getItem(position)
                return card().apply {
                    addView(text(item.title, 18f, ivory, true))
                    spacer(this, 7)
                    addView(text(item.address, 13f, gold))
                    if (item.note.isNotEmpty()) {
                        spacer(this, 7)
                        addView(text(item.note, 15f, secondary))
                    }
                }
            }
        }
        list.adapter = adapter
        var stored: List<Favourite>? = null
        fun updateResults() {
            val records = stored ?: return
            val filter = libraryFilter.trim()
            adapter.entries = records.filter {
                filter.isEmpty() || it.title.contains(filter, true) ||
                    it.note.contains(filter, true) || it.address.contains(filter, true)
            }
            adapter.notifyDataSetChanged()
            status.visibility = if (adapter.entries.isEmpty()) View.VISIBLE else View.GONE
            status.text = getString(if (records.isEmpty()) R.string.favourites_empty else R.string.no_matches)
        }
        searchBox.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                libraryFilter = s?.toString().orEmpty()
                updateResults()
            }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        io.execute {
            val result = runCatching(library::read)
            runOnUiThread {
                if (!foreground || !unlocked || !list.isAttachedToWindow || page != Page.LIBRARY) return@runOnUiThread
                result.onSuccess {
                    stored = it
                    updateResults()
                }.onFailure { status.text = getString(R.string.private_data_unavailable) }
            }
        }
    }

    private fun editFavourite(item: Favourite?, addressHint: String = "", titleHint: String = "") {
        val content = column().apply { setPadding(dp(22), dp(10), dp(22), 0) }
        val name = edit(R.string.favourite_title, item?.title ?: titleHint.take(140), 140)
        val address = edit(R.string.onion_address, item?.address ?: addressHint, 4096).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val note = edit(R.string.note, item?.note.orEmpty(), 1500).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 3
        }
        content.addView(name)
        spacer(content, 10)
        content.addView(address)
        spacer(content, 10)
        content.addView(note)
        val container = ScrollView(this).apply { addView(content) }
        val builder = AlertDialog.Builder(this)
            .setTitle(if (item == null) R.string.add_favourite else R.string.edit_favourite)
            .setView(container)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
        if (item != null) content.addView(button(getString(R.string.open_page)) {
            activeDialog?.dismiss()
            openOnion(item.address)
        })
        if (item != null) builder.setNeutralButton(R.string.delete) { _, _ ->
            showDialog(
                AlertDialog.Builder(this).setMessage(R.string.delete_favourite)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.delete) { _, _ ->
                        updatePrivateItem(Page.LIBRARY) { library.remove(item.id) }
                    }
            )
        }
        val dialog = showDialog(builder)
        var duplicate: Favourite? = null
        val openExisting = button(getString(R.string.edit_favourite)) {
            duplicate?.let { existing ->
                dialog.dismiss()
                editFavourite(existing)
            }
        }.apply { visibility = View.GONE }
        content.addView(openExisting)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val entered = address.text.toString()
            if (DestinationPolicy.onion(entered) == null) {
                address.error = getString(R.string.invalid_address)
                return@setOnClickListener
            }
            val title = name.text.toString()
            val noteText = note.text.toString()
            val saveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            saveButton.isEnabled = false
            io.execute {
                val result = runCatching { library.save(item?.id, title, entered, noteText) }
                runOnUiThread {
                    if (!foreground || !unlocked || !dialog.isShowing) return@runOnUiThread
                    if (result.isSuccess) {
                        dialog.dismiss()
                        open(Page.LIBRARY)
                    } else {
                        saveButton.isEnabled = true
                        val failure = result.exceptionOrNull()
                        if (failure is ExistingFavourite) {
                            duplicate = failure.item
                            address.error = getString(R.string.favourite_already_saved)
                            openExisting.visibility = View.VISIBLE
                        } else {
                            duplicate = null
                            openExisting.visibility = View.GONE
                            address.error = getString(R.string.save_failed)
                        }
                    }
                }
            }
        }
    }

    private fun networkHold(): Int? = when (app.networkGuard.hold()) {
        NetworkGuard.Hold.NONE -> null
        NetworkGuard.Hold.VPN -> R.string.vpn_waiting
        NetworkGuard.Hold.WIFI -> R.string.wifi_waiting
        NetworkGuard.Hold.OFFLINE -> R.string.offline_waiting
    }

    private fun admitNetwork(): Boolean {
        val reason = networkHold() ?: return true
        message(reason)
        return false
    }

    private fun vpnSettings() {
        val options = arrayOf(getString(R.string.vpn_off), getString(R.string.vpn_notice_mode),
            getString(R.string.vpn_strict))
        val modes = listOf("off", "notice", "strict")
        val mode = prefs.getString("vpnGuard", "notice")
        val box = column().apply { setPadding(dp(18), dp(8), dp(18), 0) }
        val selector = android.widget.RadioGroup(this)
        options.forEachIndexed { index, name ->
            selector.addView(android.widget.RadioButton(this).apply {
                id = View.generateViewId()
                text = name
                isChecked = modes[index] == mode
                setOnClickListener {
                    prefs.edit().putString("vpnGuard", modes[index])
                        .putBoolean("vpnNoticeHidden", false).apply()
                    app.networkGuard.changed()
                }
            })
        }
        box.addView(selector)
        fun toggle(label: Int, key: String, default: Boolean = false) {
            box.addView(android.widget.Switch(this).apply {
                text = getString(label)
                isChecked = prefs.getBoolean(key, default)
                setOnCheckedChangeListener { _, enabled ->
                    prefs.edit().putBoolean(key, enabled).apply()
                    app.networkGuard.changed()
                    DiscoveryJob.configure(this@MainActivity)
                }
            })
        }
        toggle(R.string.vpn_pause_if_drops, "vpnPauseOnDrop", true)
        toggle(R.string.vpn_lock, "vpnLock")
        toggle(R.string.wifi_only, "wifiOnly")
        toggle(R.string.hide_vpn_notice, "vpnNoticeHidden")
        box.addView(button(getString(R.string.vpn_forget)) {
            prefs.edit().remove("vpnSeen").apply()
            app.networkGuard.changed()
            activeDialog?.dismiss()
            render()
        })
        box.addView(text(getString(R.string.vpn_local_explanation), 14f, secondary))
        showDialog(AlertDialog.Builder(this).setTitle(R.string.vpn_guard).setView(box)
            .setNeutralButton(R.string.vpn_android_settings) { _, _ ->
                runCatching { startActivity(Intent(android.provider.Settings.ACTION_VPN_SETTINGS)) }
            }.setPositiveButton(android.R.string.ok) { _, _ -> render() })
    }

    private fun themeSettings() {
        val values = listOf("dark", "light", "system")
        showDialog(AlertDialog.Builder(this).setTitle(R.string.appearance)
            .setSingleChoiceItems(arrayOf(getString(R.string.theme_dark), getString(R.string.theme_light),
                getString(R.string.theme_system)), values.indexOf(prefs.getString("theme", "dark"))) { dialog, choice ->
                prefs.edit().putString("theme", values[choice]).apply()
                dialog.dismiss()
                render()
            }.setNegativeButton(R.string.cancel, null))
    }

    private fun languageSettings() {
        val tags = listOf("") + AppLanguage.tags
        val labels = tags.map { AppLanguage.name(it) ?: getString(R.string.language_automatic) }.toTypedArray()
        showDialog(AlertDialog.Builder(this).setTitle(R.string.language)
            .setSingleChoiceItems(labels, tags.indexOf(AppLanguage.choice(this))) { dialog, choice ->
                dialog.dismiss()
                AppLanguage.choose(this, tags[choice])
                languageResources = AppLanguage.resources(baseContext)
                render()
            }.setNegativeButton(R.string.cancel, null))
    }

    private fun backgroundSettings() {
        val box = column().apply { setPadding(dp(20), dp(8), dp(20), dp(10)) }
        box.addView(text(getString(R.string.background_explanation), 14f, secondary))
        fun option(label: Int, key: String, default: Boolean) {
            box.addView(android.widget.Switch(this).apply {
                text = getString(label)
                isChecked = prefs.getBoolean(key, default)
                setOnCheckedChangeListener { _, enabled ->
                    prefs.edit().putBoolean(key, enabled).apply()
                    DiscoveryJob.configure(this@MainActivity)
                }
            })
        }
        option(R.string.background_crawl, "backgroundCrawl", false)
        option(R.string.crawl_charging, "crawlCharging", false)
        option(R.string.crawl_battery, "crawlBattery", true)
        val days = intArrayOf(0, 1, 7)
        box.addView(button(getString(R.string.scheduled_refresh)) {
            activeDialog?.dismiss()
            showDialog(AlertDialog.Builder(this).setTitle(R.string.scheduled_refresh)
                .setSingleChoiceItems(arrayOf(getString(R.string.refresh_manual), getString(R.string.refresh_daily),
                    getString(R.string.refresh_weekly)), days.indexOf(prefs.getInt("crawlRefreshDays", 0))) { dialog, index ->
                    prefs.edit().putInt("crawlRefreshDays", days[index]).apply()
                    DiscoveryJob.configure(this@MainActivity)
                    dialog.dismiss()
                }.setNegativeButton(R.string.cancel, null))
        })
        showDialog(AlertDialog.Builder(this).setTitle(R.string.background_crawl).setView(box)
            .setPositiveButton(android.R.string.ok, null))
    }

    private fun settings(body: LinearLayout) {
        title(body, getString(R.string.privacy_heading))
        val lock = card()
        lock.addView(text(getString(R.string.app_lock), 19f, ivory, true))
        spacer(lock, 7)
        lock.addView(text(getString(R.string.app_lock_description), 15f, secondary))
        spacer(lock, 9)
        val deviceLock = prefs.getBoolean("appLock", false)
        lock.addView(button(getString(if (deviceLock) R.string.device_lock_on else R.string.device_lock_off)) {
            val enable = !deviceLock
            if (pinEnabled()) {
                // The PIN already seals the data, so this setting only adds the device check.
                authenticate(getString(R.string.lock_authenticate)) {
                    prefs.edit().putBoolean("appLock", enable).apply()
                    unlocked = true
                    render()
                }
            } else if (enable) {
                vaultDeviceLock(enrol = true) { sealed ->
                    if (sealed) {
                        prefs.edit().putBoolean("appLock", true).apply()
                        unlocked = true
                        render()
                    }
                }
            } else if (runCatching(vault::authLockConfigured).getOrDefault(false)) {
                vaultDeviceLock(enrol = false) { opened ->
                    if (opened && runCatching { vault.disableAuthLock() }.isSuccess) {
                        prefs.edit().putBoolean("appLock", false).apply()
                        unlocked = true
                        render()
                    } else if (opened) message(R.string.private_data_unavailable)
                }
            } else {
                authenticate(getString(R.string.lock_authenticate)) {
                    prefs.edit().putBoolean("appLock", false).apply()
                    unlocked = true
                    render()
                }
            }
        })
        spacer(lock, 8)
        lock.addView(button(getString(when {
            !pinEnabled() -> R.string.set_pin
            runCatching(vault::usesPassword).getOrDefault(false) -> R.string.remove_password
            else -> R.string.remove_pin
        })) {
            if (pinEnabled()) pinDialog(true) else showDialog(AlertDialog.Builder(this)
                .setTitle(R.string.lock_credential_type)
                .setItems(arrayOf(getString(R.string.set_pin), getString(R.string.set_password))) { _, index ->
                    enrolPin(password = index == 1)
                }.setNegativeButton(R.string.cancel, null))
        })
        if (pinEnabled()) {
            spacer(lock, 8)
            val fingerprint = runCatching(vault::biometricsConfigured).getOrDefault(false)
            lock.addView(button(getString(if (fingerprint) R.string.revoke_biometric else R.string.enrol_biometric)) {
                if (fingerprint) pinDialog(false, revokeBiometrics = true) else vaultBiometrics(true)
            })
        }
        body.addView(lock)
        spacer(body, 8)
        body.addView(button(getString(R.string.vpn_guard)) { vpnSettings() })
        body.addView(button(getString(R.string.appearance)) { themeSettings() })
        body.addView(button(getString(R.string.script_sites)) { scriptSiteSettings() })
        body.addView(button(getString(R.string.crawl_limits)) { crawlLimits() })
        body.addView(button(getString(R.string.background_crawl)) { backgroundSettings() })
        body.addView(android.widget.Switch(this).apply {
            text = getString(R.string.automatic_crawl)
            isChecked = prefs.getInt("automaticCrawlChoice", 0) == 2
            setOnCheckedChangeListener { _, enabled ->
                prefs.edit().putInt("automaticCrawlChoice", if (enabled) 2 else 1).apply()
            }
        })
        body.addView(button(getString(R.string.external_downloads)) {
            showDialog(AlertDialog.Builder(this).setTitle(R.string.external_downloads)
                .setSingleChoiceItems(arrayOf(getString(R.string.vpn_off), getString(R.string.allow_external_export)),
                    if (prefs.getBoolean("externalDownloads", false)) 1 else 0) { dialog, index ->
                    dialog.dismiss()
                    if (index == 0) prefs.edit().putBoolean("externalDownloads", false).apply()
                    else showDialog(AlertDialog.Builder(this).setMessage(R.string.export_download_warning)
                        .setPositiveButton(R.string.allow_external_export) { _, _ ->
                            prefs.edit().putBoolean("externalDownloads", true).apply()
                        }.setNegativeButton(R.string.cancel, null))
                }.setNegativeButton(R.string.cancel, null))
        })
        body.addView(button(getString(R.string.bridges)) { bridges() })
        spacer(body, 8)
        body.addView(button(getString(R.string.history_controls)) { historySettings() })
        spacer(body, 8)
        body.addView(button(getString(R.string.local_backup)) { backupSettings() })
        spacer(body, 8)
        body.addView(button(getString(R.string.connection_details)) {
            val engine = live?.engine()
            val cause = engine?.failure().orEmpty()
            val explanation = when {
                cause == "tor_connection_timeout" -> R.string.connection_timeout_details
                cause.startsWith("tor_bridge") -> R.string.connection_bridge_details
                cause.startsWith("route_") || cause.startsWith("private_tor_route") -> R.string.connection_route_details
                cause in setOf("tor_connect", "tor_provider_stopped") -> R.string.connection_network_details
                cause.isNotEmpty() -> R.string.connection_protection_details
                else -> null
            }
            val recovery = when {
                engine?.requiresRestart() == true -> R.string.connection_restart_details
                engine?.stage() == BrowserEngine.Stage.BLOCKED -> R.string.connection_retry_details
                else -> null
            }
            val information = listOfNotNull(getString(connectionLabel()),
                explanation?.let(::getString), recovery?.let(::getString),
                getString(R.string.version, BuildConfig.VERSION_NAME), "Tor Browser 16.0.4").joinToString("\n\n")
            showDialog(AlertDialog.Builder(this).setTitle(R.string.connection_details).setMessage(information)
                .setPositiveButton(android.R.string.ok, null))
        })
        spacer(body, 14)
        section(body, getString(R.string.language),
            AppLanguage.name(AppLanguage.choice(this)) ?: getString(R.string.language_system))
        body.addView(button(getString(R.string.language_choose)) { languageSettings() })
        spacer(body, 14)
        title(body, getString(R.string.about))
        val about = card()
        about.addView(text(getString(R.string.app_name), 21f, ivory, true))
        spacer(about, 5)
        about.addView(text(getString(R.string.version, BuildConfig.VERSION_NAME), 15f, secondary))
        about.addView(text(getString(R.string.author), 15f, secondary))
        about.addView(text(getString(R.string.credit), 13f, secondary))
        body.addView(about)
        spacer(body, 10)
        listOf(
            R.string.website to AboutPage.WEBSITE,
            R.string.updates to AboutPage.UPDATES,
            R.string.more_apps to AboutPage.MORE_APPS,
            R.string.privacy_policy to AboutPage.PRIVACY
        ).forEach { (label, target) ->
            body.addView(button(getString(label)) {
                val activate = {
                    aboutAddress = target.url
                    open(Page.ABOUT_WEB)
                }
                if ((live?.tabCount() ?: 0) > 0 || activeBody != null) {
                    showDialog(AlertDialog.Builder(this).setMessage(R.string.about_end_session)
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.open_page) { _, _ -> activate() })
                } else activate()
            })
            spacer(body, 7)
        }
        body.addView(button(getString(R.string.email)) { message(R.string.contact_resolution) })
        spacer(body, 7)
        body.addView(button(getString(R.string.open_source)) { message(R.string.open_source_details) })
    }

    private fun pinEnabled(): Boolean = runCatching(vault::configured).getOrDefault(true)

    private fun appLockEnabled(): Boolean = vaultSealed() || prefs.getBoolean("appLock", false)

    private fun vaultSealed(): Boolean = pinEnabled() || runCatching(vault::authLockConfigured).getOrDefault(true)

    private fun cancelAuthentication() {
        val pending = promptCancellation ?: return
        promptCancellation = null
        pending.cancel()
        vault.abandonBiometrics()
        vault.abandonAuthLock()
    }

    private fun authenticate(subtitle: String, success: () -> Unit) {
        if (promptCancellation != null) return
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val manager = getSystemService(BiometricManager::class.java)
        if (manager.canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            message(R.string.lock_unavailable)
            return
        }
        val cancellation = CancellationSignal()
        promptCancellation = cancellation
        BiometricPrompt.Builder(this).setTitle(getString(R.string.lock_title))
            .setSubtitle(subtitle).setAllowedAuthenticators(authenticators).build()
            .authenticate(cancellation, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (promptCancellation === cancellation) promptCancellation = null
                }
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (promptCancellation !== cancellation || !foreground || isFinishing || isDestroyed) return
                    promptCancellation = null
                    success()
                }
            })
    }

    private fun browserEngine(): LiveBrowser? {
        live?.let { return it }
        if (!app.browserStorageAvailable) {
            toast(R.string.engine_unavailable)
            return null
        }
        return runCatching {
            val savedBridges = content.readBridges()
            LiveBrowser(this, object : LiveBrowser.Listener {
                override fun update() = refreshBrowser()
                override fun problem() = toast(R.string.page_unavailable)
                override fun download(response: WebResponse, generation: Long) = confirmDownload(response, generation)
                override fun inspectLink(url: String) {
                    showDialog(AlertDialog.Builder(this@MainActivity).setTitle(R.string.inspect_onion_link)
                        .setMessage(url)
                        .setPositiveButton(R.string.new_tab) { _, _ -> openOnion(url, true) }
                        .setNeutralButton(R.string.copy_onion_link) { _, _ ->
                            copySensitive(getString(R.string.onion_address), url)
                        }.setNegativeButton(R.string.cancel, null))
                }
                override fun scriptWindow(url: String) {
                    showDialog(AlertDialog.Builder(this@MainActivity).setTitle(R.string.script_new_tab)
                        .setMessage(url).setPositiveButton(R.string.new_tab) { _, _ -> openOnion(url, true) }
                        .setNegativeButton(R.string.cancel, null))
                }
                override fun visited(url: String, title: String) {
                    val ticket = historyGeneration
                    if (prefs.getBoolean("keepHistory", false)) io.execute {
                        if (ticket == historyGeneration && prefs.getBoolean("keepHistory", false)) {
                            runCatching { content.visit(url, title) }.onFailure {
                                runOnUiThread { toast(R.string.history_unavailable) }
                            }
                        }
                    }
                }
            }).also {
                it.engine().restoreBridges(savedBridges)
                live = it
                it.enableStrict(strictProtection)
                if (prefs.getBoolean("rememberScripts", false)) {
                    it.engine().setRememberedScripts(runCatching(content::scriptSites)
                        .getOrDefault(emptySet()).toTypedArray())
                }
            }
        }.getOrElse {
            toast(R.string.engine_unavailable)
            null
        }
    }

    private fun connectionLabel(): Int = networkHold() ?: when (live?.engine()?.stage()) {
        BrowserEngine.Stage.STARTING -> R.string.tor_starting
        BrowserEngine.Stage.CONNECTING -> R.string.tor_connecting
        BrowserEngine.Stage.VERIFYING -> R.string.tor_verifying
        BrowserEngine.Stage.READY -> R.string.tor_ready
        BrowserEngine.Stage.CLEANING -> R.string.session_clearing
        BrowserEngine.Stage.BLOCKED -> R.string.tor_blocked
        else -> R.string.tor_disconnected
    }

    private fun refreshBrowser() {
        val connection = getString(connectionLabel())
        topIndicator?.text = connection
        val mode = if (page == Page.BROWSER)
            getString(if (strictProtection) R.string.strict_mode_short else R.string.standard_mode_short) else null
        val browser = live
        if (browser == null) {
            browserIndicator?.text = listOfNotNull(mode, connection).joinToString(" · ")
            return
        }
        if (activeBody != null && (!browser.engine().ready() || downloadGeneration != browser.engine().generation())) {
            if (stopDownload()) toast(R.string.download_route_stopped)
        }
        val progress = if (browser.engine().stage() == BrowserEngine.Stage.CONNECTING && browser.engine().progress() > 0)
            browser.engine().progress().toString() + "%" else null
        val aboutProblem = page == Page.ABOUT_WEB && browser.pageFailed()
        val pageStatus = if (aboutProblem) getString(R.string.about_page_unavailable) else progress
        browserIndicator?.text = listOfNotNull(mode, connection, pageStatus, if (browser.secure()) "HTTPS" else null,
            browser.title().ifBlank { null }).joinToString(" · ")
        val legitimate = browser.address()
        val displayed = browser.displayedAddress()
        val origin = if (page == Page.ABOUT_WEB) DestinationPolicy.about(displayed) else DestinationPolicy.onion(displayed)
        committedOrigin?.text = if (origin == null) "" else
            getString(R.string.committed_origin, DestinationPolicy.origin(origin))
        committedOrigin?.visibility = if (origin != null) View.VISIBLE else View.GONE
        retryConnection?.apply {
            val blocked = browser.engine().stage() == BrowserEngine.Stage.BLOCKED
            visibility = if (blocked || aboutProblem) View.VISIBLE else View.GONE
            text = getString(when {
                browser.engine().requiresRestart() -> R.string.close_browser_app
                blocked -> R.string.retry_connection
                else -> R.string.reload_page
            })
        }
        val field = browserAddress
        val current = legitimate
        if (field != null && current.isNotEmpty() && current != reflectedAddress) {
            if (!field.hasFocus() || field.text.toString() == reflectedAddress) {
                field.setText(current)
                reflectedAddress = current
            }
        }
    }

    private fun goBackInApp() {
        when {
            page == Page.ABOUT_WEB -> open(Page.SETTINGS)
            page == Page.BROWSER && live?.canReturnToLastPage() == true -> live?.returnToLastPage()
            page == Page.BROWSER && live?.canGoBack() == true -> live?.back()
            else -> open(Page.HOME)
        }
    }

    private fun openOnion(address: String, newTab: Boolean = false, manuallyEntered: Boolean = false) {
        if (!admitNetwork()) return
        open(Page.BROWSER)
        browserAddress?.setText(address)
        val current = browserEngine() ?: return
        browserFrame?.let(current::attach)
        current.onForeground(foreground)
        current.show(true)
        current.request(BrowserEngine.Scope.ONION, address, newTab)
        if (manuallyEntered) offerAutomaticCrawl(address)
    }

    private fun tabs() {
        val current = live
        val labels = current?.tabTitles().orEmpty()
        val choices = labels + getString(R.string.new_tab) + getString(R.string.close_tab)
        showDialog(AlertDialog.Builder(this).setTitle(R.string.browser_tabs)
            .setItems(choices.toTypedArray()) { _, position ->
                when (position) {
                    labels.size -> {
                        val address = edit(R.string.onion_address, "", 4096)
                        val box = column().apply {
                            setPadding(dp(20), dp(8), dp(20), 0)
                            addView(address)
                        }
                        showDialog(AlertDialog.Builder(this).setTitle(R.string.new_tab).setView(box)
                            .setNegativeButton(R.string.cancel, null)
                            .setPositiveButton(R.string.open_page) { _, _ ->
                                openOnion(address.text.toString(), newTab = true, manuallyEntered = true)
                            })
                    }
                    labels.size + 1 -> current?.closeCurrent()
                    else -> current?.select(position)
                }
            }.setNeutralButton(R.string.tab_behaviour) { _, _ -> message(R.string.tab_reload_notice) })
    }

    private fun browserControls() {
        val current = live
        val choices = intArrayOf(R.string.forward_page, R.string.add_favourite, R.string.capture_page,
            if (current?.scripts() == true) R.string.disable_scripts else R.string.enable_scripts,
            R.string.strict_browsing, R.string.standard_browsing, R.string.downloads, R.string.start_guide_label,
            R.string.web_private_input).let {
            it + intArrayOf(R.string.previous_loaded_page, R.string.script_sites,
                R.string.clear_site, R.string.start_private_session)
        }
        showDialog(AlertDialog.Builder(this).setTitle(R.string.browser_controls)
            .setItems(choices.map(::getString).toTypedArray()) { _, index ->
                val address = current?.address().orEmpty()
                when (index) {
                    0 -> current?.forward()
                    1 -> if (DestinationPolicy.onion(address) != null) {
                        val title = current?.title().orEmpty()
                        io.execute {
                            val saved = runCatching { library.find(address) }
                            runOnUiThread {
                                if (foreground && unlocked && page == Page.BROWSER) {
                                    saved.onSuccess { editFavourite(it, address, title) }
                                        .onFailure { message(R.string.private_data_unavailable) }
                                }
                            }
                        }
                    } else toast(R.string.invalid_address)
                    2 -> if (DestinationPolicy.onion(address) != null) {
                        showDialog(AlertDialog.Builder(this).setMessage(R.string.archive_site_notice)
                            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.capture_page) { _, _ ->
                                open(Page.ARCHIVE)
                                capture(address, 1, "")
                            })
                    } else toast(R.string.invalid_address)
                    3 -> changeCurrentScripts()
                    4 -> setProtection(true)
                    5 -> setProtection(false)
                    6 -> open(Page.DOWNLOADS)
                    7 -> open(Page.GUIDE)
                    8 -> {
                        val input = current?.privateWebInput()
                        if (input == null) message(R.string.web_input_focus)
                        else openPrivateKeys(R.string.web_private_input, "", 1500) { value ->
                            if (!input.test(value)) message(R.string.web_input_focus)
                        }
                    }
                    9 -> if (current?.canReturnToLastPage() == true) current.returnToLastPage() else
                        message(R.string.page_unavailable)
                    10 -> scriptSiteSettings()
                    11 -> if (current != null && DestinationPolicy.onion(address) != null) showDialog(
                        AlertDialog.Builder(this).setMessage(R.string.clear_site_confirmation)
                            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.clear_site) { _, _ ->
                                stopDownload()
                                current.clearCurrentSite()
                            })
                    12 -> restartSession()
                }
            })
    }

    private fun restartSession() {
        val current = live ?: return
        showDialog(AlertDialog.Builder(this).setTitle(R.string.start_private_session)
            .setMessage(R.string.start_private_session_notice)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.start_private_session) { _, _ ->
                cancelCrawl()
                stopDownload()
                current.end {
                    if (foreground && !isFinishing) {
                        startActivity(Intent(this, SessionRestartActivity::class.java)
                            .putExtra(SessionRestartActivity.OLD_PROCESS, android.os.Process.myPid()))
                    }
                }
            })
    }

    private fun updateScriptSites() {
        val engine = live?.engine() ?: return
        if (!prefs.getBoolean("rememberScripts", false)) {
            engine.setRememberedScripts(emptyArray())
            return
        }
        io.execute {
            val rows = runCatching(content::scriptSites).getOrDefault(emptySet())
            runOnUiThread {
                if (foreground && unlocked && live?.engine() === engine && prefs.getBoolean("rememberScripts", false)) {
                    engine.setRememberedScripts(rows.toTypedArray())
                }
            }
        }
    }

    private fun changeCurrentScripts() {
        val current = live ?: return
        val address = DestinationPolicy.onion(current.address()) ?: return
        if (strictProtection) {
            message(R.string.strict_scripts)
            return
        }
        val origin = DestinationPolicy.origin(address)
        if (current.scripts()) {
            current.setScripts(false)
            if (prefs.getBoolean("rememberScripts", false)) rememberScript(origin, false)
            return
        }
        val prompt = AlertDialog.Builder(this).setTitle(R.string.enable_scripts).setMessage(origin + "\n\n" +
            getString(R.string.scripts_explanation)).setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.scripts_this_visit) { _, _ -> current.setScripts(true) }
        if (prefs.getBoolean("rememberScripts", false)) {
            prompt.setNeutralButton(R.string.scripts_always) { _, _ ->
                rememberScript(origin, true) {
                    if (DestinationPolicy.onion(current.address())?.let(DestinationPolicy::origin) == origin) {
                        current.setScripts(true)
                    }
                }
            }
        }
        showDialog(prompt)
    }

    private fun rememberScript(origin: String?, allow: Boolean, applied: () -> Unit = {}) {
        io.execute {
            val result = runCatching { content.changeScriptSites(origin, allow) }
            runOnUiThread {
                if (!foreground || !unlocked) return@runOnUiThread
                result.onFailure { message(R.string.private_data_unavailable) }.onSuccess {
                    live?.engine()?.setRememberedScripts(
                        if (prefs.getBoolean("rememberScripts", false)) it.toTypedArray() else emptyArray())
                    applied()
                }
            }
        }
    }

    private fun scriptSiteSettings() {
        io.execute {
            val entries = runCatching { content.scriptSites().sorted() }
            runOnUiThread {
                if (!foreground || !unlocked) return@runOnUiThread
                val sites = entries.getOrElse {
                    message(R.string.private_data_unavailable)
                    return@runOnUiThread
                }
                val enabled = prefs.getBoolean("rememberScripts", false)
                val choices = listOf(getString(
                    if (enabled) R.string.remember_scripts_off else R.string.remember_scripts_on)) + sites
                showDialog(AlertDialog.Builder(this).setTitle(R.string.script_sites)
                    .setItems(choices.toTypedArray()) { _, index ->
                        if (index == 0) {
                            if (enabled) {
                                prefs.edit().putBoolean("rememberScripts", false).apply()
                                updateScriptSites()
                            } else showDialog(AlertDialog.Builder(this).setMessage(R.string.scripts_remember_notice)
                                .setPositiveButton(R.string.remember_scripts_on) { _, _ ->
                                    prefs.edit().putBoolean("rememberScripts", true).apply()
                                    updateScriptSites()
                                }.setNegativeButton(R.string.cancel, null))
                        } else rememberScript(sites[index - 1], false)
                    }.setNeutralButton(R.string.clear_script_sites) { _, _ -> rememberScript(null, false) }
                    .setNegativeButton(R.string.cancel, null))
            }
        }
    }

    private fun setProtection(strict: Boolean) {
        strictProtection = strict
        prefs.edit().putBoolean("strictProtection", strict).apply()
        live?.enableStrict(strict)
        refreshBrowser()
    }

    private fun bridges() {
        val current = browserEngine() ?: return
        if (current.scope() != BrowserEngine.Scope.OFF || current.engine().scope() != BrowserEngine.Scope.OFF) {
            showDialog(AlertDialog.Builder(this).setTitle(R.string.bridges).setMessage(R.string.bridge_end_first)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.end_session) { _, _ ->
                    stopDownload()
                    current.end()
                    toast(R.string.bridge_after_end)
                })
            return
        }
        current.engine().readBridges { saved ->
            if (foreground && unlocked && page == Page.SETTINGS) {
                if (saved == null) toast(R.string.bridge_unavailable) else bridgeEditor(current.engine(), saved)
            }
        }
    }

    private fun bridgeEditor(engine: BrowserEngine, saved: Array<String>) {
        val field = edit(R.string.bridge_input, saved.joinToString("\n"), 2568).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
        }
        val wrapper = column().apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(text(getString(R.string.bridge_help), 15f, secondary))
            spacer(this, 12)
            addView(field)
        }
        val dialog = showDialog(AlertDialog.Builder(this).setTitle(R.string.bridges).setView(wrapper)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.save, null)
            .setNeutralButton(R.string.bridge_reset, null))
        fun apply(lines: Array<String>) {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled = false
            storeBridges(engine, lines, saved) result@ { success ->
                if (!dialog.isShowing || !foreground || !unlocked) return@result
                if (success) {
                    dialog.dismiss()
                    toast(R.string.bridge_saved)
                } else {
                    field.error = getString(R.string.bridge_unavailable)
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled = saved.isNotEmpty()
                }
            }
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val lines = field.text.toString().lines().map(String::trim).filter(String::isNotEmpty)
            if (lines.isEmpty() || lines.size > 8 || lines.any { line ->
                line.length > 320 || line.any { it.code !in 32..126 }
            }) field.error = getString(R.string.invalid_bridge)
            else apply(lines.toTypedArray())
        }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).apply {
            isEnabled = saved.isNotEmpty()
            setOnClickListener {
                dialog.dismiss()
                showDialog(AlertDialog.Builder(this@MainActivity).setMessage(R.string.bridge_reset_confirm)
                    .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.bridge_reset) { _, _ ->
                        storeBridges(engine, emptyArray(), saved) { success ->
                            toast(if (success) R.string.bridge_saved else R.string.bridge_unavailable)
                        }
                    })
            }
        }
    }

    private fun storeBridges(engine: BrowserEngine, lines: Array<String>, previous: Array<String>,
                             complete: (Boolean) -> Unit) {
        engine.bridges(lines, previous, { finished ->
            try {
                io.execute {
                    val saved = runCatching { content.saveBridges(lines) }.isSuccess
                    runOnUiThread { finished.accept(saved) }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                finished.accept(false)
            }
        }, complete)
    }

    private fun capture(address: String, limit: Int, collection: String) =
        capture(CrawlState.start(address, limit, collection))

    private fun capture(initial: CrawlState, newBatch: Boolean = false) {
        if (!admitNetwork()) return
        val current = browserEngine() ?: return
        if (crawlRunning) return
        val engine = current.engine()
        val ticket = ++captureVersion
        val checkpoint = initial.discovery || initial.limit > 1
        val tuning = CrawlTuning.from(prefs)
        crawlRunning = true
        archiveProgress = initial
        archiveStatus = R.string.archive_connecting
        archiveOwnsRoute = current.scope() != BrowserEngine.Scope.ONION
        engine.retry()
        engine.open(BrowserEngine.Scope.ONION)
        render()
        archiveIo.execute {
            var fetch: ArchiveFetcher? = null
            var discovery: DiscoveryCrawler? = null
            try {
                if (ticket != captureVersion) return@execute
                val prepared = if (initial.discovery) {
                    val now = content.readCrawl()?.takeIf { it.discovery } ?: initial
                    content.prepareDiscovery(if (newBatch) content.continueDiscovery(now,
                        CrawlPreferences.pageBudget(prefs)) else now, tuning)
                } else initial.also { if (checkpoint) content.saveCrawl(it) }
                val deadline = android.os.SystemClock.elapsedRealtime() + 110000
                while (!engine.ready() && engine.stage() != BrowserEngine.Stage.BLOCKED &&
                    android.os.SystemClock.elapsedRealtime() < deadline && ticket == captureVersion) Thread.sleep(175)
                if (ticket != captureVersion) return@execute
                check(engine.ready())
                val publish: (CrawlState) -> Unit = { progress ->
                    if (ticket == captureVersion) {
                        if (checkpoint && !progress.durable) {
                            content.saveCrawl(progress)
                        }
                        runOnUiThread {
                            if (ticket == captureVersion) {
                                archiveStatus = R.string.archive_working
                                archiveProgress = progress
                                if (page == Page.ARCHIVE) updateArchiveStatus()
                            }
                        }
                    }
                }
                val result = if (prepared.discovery) {
                    val crawler = DiscoveryCrawler(engine, content, tuning)
                    discovery = crawler
                    discoveryCrawl = crawler
                    if (ticket == captureVersion) crawler.crawl(prepared, publish = publish) else prepared
                } else {
                    val requester = ArchiveFetcher(engine, initial.seed)
                    fetch = requester
                    privateFetch = requester
                    if (ticket == captureVersion) ArchiveCrawler(requester, content).capture(initial, publish) else initial
                }
                if (ticket == captureVersion && checkpoint && result.done() && !result.durable) {
                    content.deleteCrawl()
                }
                finishCapture(ticket, when {
                    result.retryPending -> R.string.archive_retry_waiting
                    !result.done() && result.exhaustedBudget() -> R.string.crawl_budget_reached
                    !result.done() && result.discovery && engine.ready() -> R.string.crawl_queue_waiting
                    !result.done() -> R.string.archive_paused
                    result.saved > 0 -> R.string.archive_done
                    else -> R.string.archive_empty
                }, result)
            } catch (_: PrivateStorageFull) {
                finishCapture(ticket, R.string.private_storage_full, null)
            } catch (_: Exception) {
                finishCapture(ticket, R.string.archive_failed, null)
            } finally {
                fetch?.close()
                discovery?.close()
                if (privateFetch === fetch) privateFetch = null
                if (discoveryCrawl === discovery) discoveryCrawl = null
            }
        }
    }

    private fun finishCapture(ticket: Int, status: Int, progress: CrawlState?) = runOnUiThread {
        if (ticket == captureVersion) {
            if (archiveOwnsRoute && live?.scope() != BrowserEngine.Scope.ONION) live?.engine()?.pause()
            archiveOwnsRoute = false
            crawlRunning = false
            archiveStatus = status
            archiveProgress = progress ?: archiveProgress
            if (page == Page.ARCHIVE) render()
        }
    }

    private fun resumePausedCrawl() {
        archiveIo.execute {
            val pending = runCatching(content::readCrawl).getOrNull()
            runOnUiThread {
                if (pending != null && !pending.exhaustedBudget() && foreground && unlocked &&
                    !crawlRunning && !isFinishing && !prefs.getBoolean("crawlManuallyPaused", false)) capture(pending)
            }
        }
    }

    private fun updateArchiveStatus() {
        val counts = archiveProgress
        archiveStatusView?.text = if (counts == null) getString(archiveStatus)
        else buildString {
            appendLine(getString(archiveStatus))
            append(getString(R.string.archive_progress, counts.attempted, counts.saved, counts.skipped))
            if (counts.discovery) {
                appendLine()
                append(getString(R.string.crawl_queue_count, counts.pending))
            }
            if (counts.oversized > 0) {
                appendLine()
                append(getString(R.string.archive_oversized_count, counts.oversized))
            }
        }
    }

    private fun cancelCrawl() {
        captureVersion++
        privateFetch?.close()
        privateFetch = null
        discoveryCrawl?.close()
        discoveryCrawl = null
        if (archiveOwnsRoute && live?.scope() != BrowserEngine.Scope.ONION) live?.engine()?.pause()
        archiveOwnsRoute = false
        if (crawlRunning) archiveStatus = R.string.archive_paused
        crawlRunning = false
    }

    private fun cancelPrivateWork() {
        if (crawlRunning && archiveProgress?.let { it.discovery || it.limit > 1 } == true) resumeCrawlOnReturn = true
        cancelCrawl()
        clearArchiveSearch()
        stopDownload()
    }

    private fun clearArchiveSearch() {
        archiveSearchTask?.cancel(true)
        archiveSearchTask = null
        archiveMatches = null
    }

    private fun archive(body: LinearLayout) {
        title(body, getString(R.string.archive))
        archiveStatusView = text("", 15f, secondary).also(body::addView)
        updateArchiveStatus()
        spacer(body, 9)
        val actions = row()
        actions.addView(button(getString(if (crawlRunning) R.string.stop_crawl else R.string.start_crawl)) {
            if (crawlRunning) {
                resumeCrawlOnReturn = false
                prefs.edit().putBoolean("crawlManuallyPaused", true).apply()
                DiscoveryJob.configure(this)
                cancelCrawl()
                render()
            } else {
                crawlDialog()
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(actions)
        val archiveTools = row()
        archiveTools.addView(button(getString(R.string.discovery_sources)) { sourceOptions() },
            LinearLayout.LayoutParams(0, -2, 1f))
        archiveTools.addView(button(getString(R.string.crawl_activity)) { crawlActivity() },
            LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(archiveTools)
        body.addView(button(getString(R.string.search_links)) { searchLinks(archiveSearch) })
        body.addView(button(getString(R.string.archive_search_settings)) { archiveSearchSettings() })
        val resumeActions = row()
        body.addView(resumeActions)
        if (!crawlRunning) io.execute {
            val pending = runCatching(content::readCrawl)
            runOnUiThread {
                if (!unlocked || page != Page.ARCHIVE || !resumeActions.isAttachedToWindow || crawlRunning) return@runOnUiThread
                pending.onFailure { resumeActions.addView(text(getString(R.string.archive_checkpoint_error), 15f, secondary)) }
                pending.getOrNull()?.let { existing ->
                    val budgetReached = existing.discovery && existing.exhaustedBudget()
                    val label = if (budgetReached) R.string.crawl_continue_batch else R.string.resume_crawl
                    resumeActions.addView(button(getString(label), true) {
                        prefs.edit().putBoolean("crawlManuallyPaused", false).apply()
                        DiscoveryJob.configure(this)
                        capture(existing, newBatch = budgetReached || (existing.discovery &&
                            archiveStatus == R.string.crawl_queue_waiting))
                    },
                        LinearLayout.LayoutParams(0, -2, 1f))
                    resumeActions.addView(button(getString(R.string.discard_crawl)) {
                        showDialog(AlertDialog.Builder(this).setMessage(R.string.discard_crawl_confirm)
                            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.discard_crawl) { _, _ ->
                                archiveIo.execute {
                                    val removed = runCatching(content::deleteCrawl).isSuccess
                                    runOnUiThread {
                                        if (foreground && unlocked && page == Page.ARCHIVE) {
                                            if (removed) {
                                                archiveStatus = R.string.archive_manual
                                                archiveProgress = null
                                                render()
                                            } else message(R.string.archive_checkpoint_error)
                                        }
                                    }
                                }
                            })
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    if (existing.retryPending) {
                        val skip = button(getString(R.string.archive_skip_failed)) {
                            showDialog(AlertDialog.Builder(this).setMessage(R.string.archive_skip_confirm)
                                .setNegativeButton(R.string.cancel, null)
                                .setPositiveButton(R.string.archive_skip_failed) { _, _ ->
                                    if (crawlRunning) return@setPositiveButton
                                    val next = existing.skipFailed()
                                    archiveIo.execute {
                                        val saved = runCatching {
                                            if (next.done()) content.deleteCrawl() else content.saveCrawl(next)
                                        }
                                        runOnUiThread {
                                            if (!foreground || !unlocked || page != Page.ARCHIVE || crawlRunning) {
                                                return@runOnUiThread
                                            }
                                            if (saved.isFailure) message(R.string.archive_checkpoint_error)
                                            else {
                                                archiveProgress = next
                                                archiveStatus = when {
                                                    !next.done() -> R.string.archive_paused
                                                    next.saved > 0 -> R.string.archive_done
                                                    else -> R.string.archive_empty
                                                }
                                                render()
                                            }
                                        }
                                    }
                                })
                        }
                        body.addView(skip, body.indexOfChild(resumeActions) + 1)
                    }
                }
            }
        }
        spacer(body, 12)
        val search = edit(R.string.search_archive, archiveSearch, 240)
        val collection = edit(R.string.collection, archiveCollection, 60)
        val site = edit(R.string.filter_site, archiveSite, 250)
        listOf(search, collection, site).forEach { body.addView(it); spacer(body, 8) }
        body.addView(button(getString(R.string.search_button), true) {
            archiveSearch = search.text.toString()
            archiveCollection = collection.text.toString()
            archiveSite = site.text.toString()
            archiveOffset = 0
            val query = archiveSearch
            if (prefs.getBoolean("rememberArchiveSearches", false) && query.isNotBlank()) io.execute {
                if (prefs.getBoolean("rememberArchiveSearches", false)) runCatching { content.storeArchiveSearch(query) }
            }
            render()
        })
        spacer(body, 10)
        val matches = column()
        body.addView(matches)
        val filters = Triple(archiveSearch, archiveSite, archiveCollection)
        val revision = content.archiveRevision
        val cached = archiveMatches
        if (cached != null && cached.filters == filters && cached.revision == revision &&
            cached.sort == archiveSort && cached.savedOnly == archiveSavedOnly && cached.matches.offset == archiveOffset) {
            showArchivePage(matches, cached)
            return
        }
        archiveSearchTask?.cancel(true)
        val sort = archiveSort
        val savedOnly = archiveSavedOnly
        val offset = archiveOffset
        archiveSearchTask = searchIo.submit {
            val result = runCatching { content.searchPages(filters.first, filters.second, filters.third, sort, savedOnly, offset) }
            runOnUiThread {
                if (!foreground || !unlocked || page != Page.ARCHIVE || !matches.isAttachedToWindow) return@runOnUiThread
                result.onFailure { matches.addView(text(getString(R.string.private_data_unavailable), 15f, secondary)) }
                result.onSuccess { entries ->
                    val state = ArchiveSearch(filters, revision, sort, savedOnly, entries)
                    archiveMatches = state
                    showArchivePage(matches, state)
                }
            }
        }
    }

    private fun showArchivePage(body: LinearLayout, state: ArchiveSearch) {
        val pageSize = PrivateContent.ARCHIVE_PAGE_SIZE
        val total = state.matches.total
        body.removeAllViews()
        if (total == 0) {
            body.addView(text(getString(R.string.archive_empty), 15f, secondary))
            return
        }
        val offset = state.matches.offset
        archiveOffset = offset
        val entries = state.matches.entries
        body.addView(text(resources.getQuantityString(R.plurals.archive_results, total,
            offset + 1, offset + entries.size, total), 15f, secondary))
        val navigation = row()
        fun turn(newOffset: Int) {
            archiveOffset = newOffset
            render()
        }
        if (offset > 0) navigation.addView(button(getString(R.string.previous_results)) { turn(offset - pageSize) },
            LinearLayout.LayoutParams(0, -2, 1f))
        if (offset + entries.size < total) navigation.addView(button(getString(R.string.next_results)) { turn(offset + pageSize) },
            LinearLayout.LayoutParams(0, -2, 1f))
        if (navigation.childCount > 0) body.addView(navigation)
        for (match in entries) {
            val entry = match.page
            body.addView(button((if (entry.starred) "★ " else "") + entry.title) { openSavedPage(entry) })
            if (match.excerpt.isNotBlank()) body.addView(text(match.excerpt, 14f, secondary))
            val date = android.text.format.DateFormat.getDateFormat(this).format(java.util.Date(entry.saved))
            body.addView(text(listOf(entry.collection, date).filter { it.isNotEmpty() }.joinToString(" · "),
                13f, secondary))
            spacer(body, 7)
        }
    }

    private fun openSavedPage(entry: SavedPage) {
        io.execute {
            val result = runCatching { content.readPage(entry.id) }
            runOnUiThread {
                if (!foreground || !unlocked || page != Page.ARCHIVE) return@runOnUiThread
                result.onFailure { message(R.string.private_data_unavailable) }
                result.onSuccess { reading ->
                    val notice = if (entry.truncated) getString(R.string.archive_truncated) + "\n\n"
                        else if (reading.length == 300_000) getString(R.string.archive_legacy_length) + "\n\n" else ""
                    val parts = readingParts(entry.address + "\n\n" + notice + reading)
                    val scroll = ListView(this).apply {
                        divider = null
                        cacheColorHint = Color.TRANSPARENT
                        isVerticalScrollBarEnabled = true
                        isFastScrollEnabled = parts.size > 40
                        adapter = object : BaseAdapter() {
                            override fun getCount() = parts.size
                            override fun getItem(position: Int) = parts[position]
                            override fun getItemId(position: Int) = position.toLong()
                            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View =
                                ((convertView as? TextView) ?: text("", 16f, ivory).apply {
                                    setPadding(dp(20), 0, dp(20), 0)
                                }).apply {
                                    text = parts[position]
                                    setPadding(dp(20), if (position == 0) dp(14) else 0, dp(20),
                                        if (position == parts.size - 1) dp(14) else 0)
                                }
                        }
                        layoutParams = android.view.ViewGroup.LayoutParams(-1,
                            (resources.displayMetrics.heightPixels * .62f).toInt())
                    }
                    showDialog(AlertDialog.Builder(this).setTitle(entry.title).setView(scroll)
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.archive_page_actions) { _, _ -> archivePageActions(entry) })
                }
            }
        }
    }

    private fun archivePageActions(entry: SavedPage) {
        val choices = arrayListOf(getString(R.string.open_page), getString(
            if (entry.starred) R.string.unstar_archive else R.string.star_archive),
            getString(R.string.collection), getString(R.string.delete))
        if ('?' in entry.address) choices.add(getString(R.string.open_without_code))
        showDialog(AlertDialog.Builder(this).setTitle(entry.title).setItems(choices.toTypedArray()) { _, n ->
            when (n) {
                0 -> openOnion(entry.address)
                1 -> updatePrivateItem(Page.ARCHIVE) { content.markArchivedPage(entry.id, !entry.starred) }
                2 -> moveArchivedPage(entry)
                3 -> confirmDelete { updatePrivateItem(Page.ARCHIVE) { content.deletePage(entry.id) } }
                4 -> openOnion(entry.address.substringBefore('?'))
            }
        }.setNegativeButton(R.string.cancel, null))
    }

    private fun archiveSearchSettings() {
        val sorts = listOf("relevance", "newest", "title")
        val names = arrayOf(getString(R.string.sort_relevance), getString(R.string.sort_newest),
            getString(R.string.sort_title), getString(
                if (archiveSavedOnly) R.string.search_show_all else R.string.search_saved_only),
            getString(R.string.archive_search_history))
        showDialog(AlertDialog.Builder(this).setTitle(R.string.archive_search_settings)
            .setItems(names) { _, index ->
                when (index) {
                    in 0..2 -> { archiveSort = sorts[index]; archiveOffset = 0; render() }
                    3 -> { archiveSavedOnly = !archiveSavedOnly; archiveOffset = 0; render() }
                    4 -> archiveSearches()
                }
            }.setNegativeButton(R.string.cancel, null))
    }

    private fun archiveSearches() {
        io.execute {
            val history = runCatching(content::archiveSearchHistory)
            runOnUiThread {
                if (page != Page.ARCHIVE || !foreground || !unlocked) return@runOnUiThread
                val values = history.getOrElse {
                    message(R.string.private_data_unavailable)
                    return@runOnUiThread
                }
                val enabled = prefs.getBoolean("rememberArchiveSearches", false)
                showDialog(AlertDialog.Builder(this).setTitle(R.string.archive_search_history)
                    .setItems(values.toTypedArray()) { _, i -> archiveSearch = values[i]; archiveOffset = 0; render() }
                    .setNegativeButton(R.string.cancel, null).setNeutralButton(R.string.history_clear) { _, _ ->
                        confirmDelete { io.execute { runCatching(content::forgetArchiveSearches) } }
                    }.setPositiveButton(if (enabled) R.string.history_off else R.string.history_on) { _, _ ->
                        prefs.edit().putBoolean("rememberArchiveSearches", !enabled).apply()
                        if (enabled) io.execute { runCatching(content::forgetArchiveSearches) }
                    })
            }
        }
    }

    private fun readingParts(value: String): List<String> {
        val parts = ArrayList<String>()
        var start = 0
        while (start < value.length) {
            var end = minOf(start + 1500, value.length)
            if (end < value.length) {
                val newline = value.lastIndexOf('\n', end)
                val space = value.lastIndexOf(' ', end)
                end = when {
                    newline > start + 500 -> newline + 1
                    space > start + 500 -> space + 1
                    else -> end
                }
                if (end < value.length && Character.isLowSurrogate(value[end]) && end - 1 > start) end--
            }
            parts.add(value.substring(start, end))
            start = end
        }
        return parts.ifEmpty { listOf("") }
    }

    private fun moveArchivedPage(entry: SavedPage) {
        val field = edit(R.string.collection, entry.collection, 60)
        showDialog(AlertDialog.Builder(this).setTitle(R.string.collection).setView(field)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.save) { _, _ ->
                val value = field.text.toString()
                updatePrivateItem(Page.ARCHIVE) { content.movePage(entry.id, value) }
            })
    }

    private fun updatePrivateItem(destination: Page, action: () -> Unit) {
        io.execute {
            val result = runCatching(action)
            runOnUiThread {
                if (!foreground || !unlocked || page != destination) return@runOnUiThread
                render()
                result.onFailure { error ->
                    message(if (error is PrivateCleanupPending) R.string.private_cleanup_pending else R.string.private_change_failed)
                }
            }
        }
    }

    private fun startDiscovery(addresses: List<String>, collection: String = "", approved: Boolean = false, retry: Boolean = false) {
        val valid = addresses.mapNotNull { crawlAddress(it) }.distinct()
        if (valid.isEmpty()) {
            message(R.string.discovery_no_sources)
            return
        }
        if (!approved && valid.any { '?' in it }) {
            showDialog(AlertDialog.Builder(this).setTitle(R.string.crawl_sensitive_url_title)
                .setMessage(R.string.crawl_sensitive_url_description)
                .setNegativeButton(R.string.cancel, null)
                .setNeutralButton(R.string.crawl_include_parameters) { _, _ -> startDiscovery(valid, collection, true, retry) }
                .setPositiveButton(R.string.open_without_code) { _, _ ->
                    startDiscovery(valid.map { it.substringBefore('?') }, collection, true, retry)
                })
            return
        }
        io.execute {
            val result = runCatching {
                val linksOnly = content.linkOnlySources()
                content.addDiscoverySources(valid.map { CrawlLink(it, 0, it in linksOnly) },
                    CrawlPreferences.pageBudget(prefs), collection, retry = retry)
            }
            runOnUiThread {
                if (!foreground || !unlocked || page != Page.ARCHIVE) return@runOnUiThread
                result.onSuccess { state ->
                    prefs.edit().putBoolean("crawlManuallyPaused", false).apply()
                    DiscoveryJob.configure(this)
                    if (crawlRunning || state.exhaustedBudget()) {
                        toast(R.string.discovery_queued)
                        if (!crawlRunning) render()
                    } else capture(state)
                }.onFailure { message(R.string.archive_checkpoint_error) }
            }
        }
    }

    private fun crawlDialog() {
        val box = column().apply { setPadding(dp(20), dp(10), dp(20), 0) }
        val address = edit(R.string.onion_address, "", 4096)
        val collection = edit(R.string.collection, "", 60)
        box.addView(address)
        spacer(box, 8)
        box.addView(collection)
        spacer(box, 8)
        box.addView(text(getString(R.string.crawl_explanation), 14f, secondary))
        val dialog = showDialog(AlertDialog.Builder(this).setTitle(R.string.start_crawl).setView(box)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.start_crawl, null)
            .setNeutralButton(R.string.discovery_sources) { _, _ -> sourceDialog() })
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val destination = crawlAddress(address.text.toString())
            if (destination == null) address.error = getString(R.string.invalid_address)
            else {
                val name = collection.text.toString()
                dialog.dismiss()
                startDiscovery(listOf(destination), name)
            }
        }
    }

    private fun sourceDialog() {
        io.execute {
            val saved = runCatching(content::sources)
            runOnUiThread {
                if (!foreground || !unlocked || page != Page.ARCHIVE) return@runOnUiThread
                val addresses = saved.getOrElse {
                    message(R.string.private_data_unavailable)
                    return@runOnUiThread
                }
                val box = column().apply { setPadding(dp(20), dp(10), dp(20), dp(10)) }
                box.addView(text(getString(R.string.discovery_sources_help), 14f, secondary))
                val input = edit(R.string.discovery_sources, addresses.joinToString("\n"), 48_000)
                input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                input.minLines = 3
                input.maxLines = 8
                box.addView(input)
                box.addView(button(getString(R.string.add_starter_source)) {
                    val value = (input.text.toString().lineSequence() + STARTER_SOURCES.asSequence())
                        .filter(String::isNotBlank).distinct().joinToString("\n")
                    input.setText(value)
                })
                val dialog = showDialog(AlertDialog.Builder(this).setTitle(R.string.discovery_sources).setView(box)
                    .setNegativeButton(R.string.cancel, null).setNeutralButton(R.string.discovery_source_files) { _, _ ->
                        discoverySourceFiles()
                    }.setPositiveButton(R.string.save, null))
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val lines = input.text.toString().lineSequence().map(String::trim).filter(String::isNotBlank).toList()
                    val normal = lines.mapNotNull { crawlAddress(it) }.distinct()
                    if (normal.size > 500 || lines.any { crawlAddress(it) == null }) {
                        input.error = getString(R.string.invalid_address)
                        return@setOnClickListener
                    }
                    dialog.dismiss()
                    io.execute {
                        val result = runCatching { content.setSources(normal) }
                        runOnUiThread {
                            if (!foreground || !unlocked || page != Page.ARCHIVE) return@runOnUiThread
                            if (result.isFailure) message(R.string.private_data_unavailable)
                            else if (normal.isNotEmpty()) sourceOptions()
                        }
                    }
                }
            }
        }
    }

    private fun sourceOptions() {
        io.execute {
            val result = runCatching(content::sourceSettings)
            runOnUiThread {
                if (!foreground || !unlocked || page != Page.ARCHIVE) return@runOnUiThread
                val rows = result.getOrElse { message(R.string.private_data_unavailable); return@runOnUiThread }.toMutableList()
                if (rows.isEmpty()) { sourceDialog(); return@runOnUiThread }
                val list = column()
                val scroll = ScrollView(this).apply { addView(list) }
                for ((position, source) in rows.withIndex()) {
                    list.addView(text(source.address, 13f, secondary))
                    list.addView(android.widget.Switch(this).apply {
                        text = getString(R.string.crawl_source_enabled)
                        isChecked = source.enabled
                        setOnCheckedChangeListener { _, value -> rows[position] = rows[position].copy(enabled = value) }
                    })
                    list.addView(android.widget.Switch(this).apply {
                        text = getString(R.string.crawl_links_only)
                        isChecked = source.linksOnly
                        setOnCheckedChangeListener { _, value -> rows[position] = rows[position].copy(linksOnly = value) }
                    })
                }
                fun save(start: Boolean) {
                    io.execute {
                        val saved = runCatching { content.saveSourceSettings(rows) }
                        runOnUiThread {
                            if (saved.isFailure) message(R.string.private_data_unavailable)
                            else if (start && foreground && unlocked && page == Page.ARCHIVE) {
                                startDiscovery(rows.filter { it.enabled }.map { it.address })
                            }
                        }
                    }
                }
                showDialog(AlertDialog.Builder(this).setTitle(R.string.discovery_sources).setView(scroll)
                    .setNeutralButton(R.string.edit_source_addresses) { _, _ -> sourceDialog() }
                    .setNegativeButton(R.string.save) { _, _ -> save(false) }
                    .setPositiveButton(R.string.start_crawl) { _, _ -> save(true) })
            }
        }
    }

    private fun queueSettings() {
        io.execute {
            val result = runCatching { content.queuedDiscovery() }
            runOnUiThread {
                if (!foreground || !unlocked || page != Page.ARCHIVE) return@runOnUiThread
                val rows = result.getOrElse { message(R.string.private_data_unavailable); return@runOnUiThread }
                if (rows.isEmpty()) { message(R.string.crawl_queue_empty); return@runOnUiThread }
                val list = column()
                val scroll = ScrollView(this).apply { addView(list) }
                fun update(action: () -> Unit) {
                    activeDialog?.dismiss()
                    io.execute {
                        val saved = runCatching(action)
                        runOnUiThread {
                            if (saved.isFailure) message(R.string.private_data_unavailable)
                            else if (foreground && unlocked && page == Page.ARCHIVE) queueSettings()
                        }
                    }
                }
                for (item in rows) {
                    val row = row()
                    val handle = button("☰") { update { content.changeQueue(item.key, QueueAction.PRIORITISE) } }
                    handle.contentDescription = getString(R.string.crawl_prioritise)
                    handle.setOnLongClickListener {
                        it.startDragAndDrop(android.content.ClipData.newPlainText("", ""), View.DragShadowBuilder(it), item.key, 0)
                    }
                    row.addView(handle)
                    row.addView(button((if (item.paused) getString(R.string.crawl_paused_prefix) else "") + item.link.address) {
                        showDialog(AlertDialog.Builder(this).setTitle(R.string.crawl_queue)
                            .setItems(arrayOf(getString(if (item.paused) R.string.resume_crawl else R.string.pause_crawl),
                                getString(R.string.crawl_prioritise), getString(R.string.remove_source))) { _, n ->
                                val action = when (n) {
                                    0 -> if (item.paused) QueueAction.RESUME else QueueAction.PAUSE
                                    1 -> QueueAction.PRIORITISE
                                    else -> QueueAction.REMOVE
                                }
                                update { content.changeQueue(item.key, action) }
                            }.setNegativeButton(R.string.cancel) { _, _ -> queueSettings() })
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    row.setOnDragListener { _, event ->
                        val moving = event.localState as? String
                        if (moving == null) false else {
                            if (event.action == android.view.DragEvent.ACTION_DROP) {
                                update { content.moveQueuedBefore(moving, item.key) }
                            }
                            true
                        }
                    }
                    list.addView(row)
                }
                showDialog(AlertDialog.Builder(this).setTitle(R.string.crawl_queue).setView(scroll)
                    .setNegativeButton(R.string.cancel, null))
            }
        }
    }

    private fun searchLinks(initial: String) {
        val box = column().apply { setPadding(dp(20), dp(5), dp(20), dp(5)) }
        val input = edit(R.string.search_links, initial, 240)
        box.addView(input)
        val dialog = showDialog(AlertDialog.Builder(this).setTitle(R.string.search_links).setView(box)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.search_button, null))
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val words = input.text.toString().trim().split(Regex("""\s+""")).filter(String::isNotEmpty)
            dialog.dismiss()
            linkResults(words, 0)
        }
    }

    private fun linkResults(words: List<String>, offset: Int) {
        searchIo.execute {
            val result = runCatching { content.searchDiscovered(words, offset) }
            runOnUiThread {
                if (!foreground || !unlocked || page != Page.ARCHIVE) return@runOnUiThread
                result.onSuccess { showLinkResults(words, it) }
                    .onFailure { message(R.string.private_data_unavailable) }
            }
        }
    }

    private fun showLinkResults(words: List<String>, results: PrivateContent.SearchSlice<DiscoveredLink>) {
        if (results.entries.isEmpty()) {
            message(R.string.no_discovered_links)
            return
        }
        val offset = results.offset
        val visible = results.entries
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.discovery_results, offset + 1, offset + visible.size, results.total))
            .setItems(visible.map { it.label.ifBlank { it.address } + "\n" + it.address }.toTypedArray()) { _, n ->
                val link = visible[n]
                val target = link.address
                val actions = AlertDialog.Builder(this).setTitle(link.label.ifBlank { getString(R.string.onion_address) })
                    .setMessage(target).setPositiveButton(R.string.open_page) { _, _ -> openOnion(target) }
                    .setNegativeButton(R.string.cancel, null)
                if ('?' in target) actions.setNeutralButton(R.string.open_without_code) { _, _ ->
                    openOnion(target.substringBefore('?'))
                }
                showDialog(actions)
            }
            .setNegativeButton(R.string.cancel, null)
        if (offset > 0) dialog.setNeutralButton(R.string.previous_results) { _, _ -> linkResults(words, offset - 30) }
        if (offset + visible.size < results.total) {
            dialog.setPositiveButton(R.string.next_results) { _, _ -> linkResults(words, offset + 30) }
        }
        showDialog(dialog)
    }

    private fun crawlActivity() {
        io.execute {
            val data = runCatching { Pair(content.archiveStats(), content.failedLinks()) }
            runOnUiThread {
                if (!foreground || !unlocked || page != Page.ARCHIVE) return@runOnUiThread
                val (stats, failed) = data.getOrElse {
                    message(R.string.private_data_unavailable)
                    return@runOnUiThread
                }
                val (links, pages, storedBytes) = stats
                val summary = getString(R.string.crawl_dashboard, links, pages, failed.size,
                    android.text.format.Formatter.formatShortFileSize(this, storedBytes))
                val choices = arrayOf(getString(R.string.refresh_index), getString(R.string.failed_addresses),
                    getString(R.string.crawl_limits), getString(R.string.manage_index), getString(R.string.crawl_queue),
                    getString(R.string.copy_crawl_diagnostics), getString(R.string.clear_saved_text))
                showDialog(AlertDialog.Builder(this).setTitle(summary)
                    .setItems(choices) { _, n ->
                        when (n) {
                            0 -> io.execute {
                                val batch = runCatching {
                                    (content.enabledSources() + content.discoveredLinks(DISCOVERY_QUEUE_LIMIT)
                                        .map { it.address.substringBefore('?') }).distinct().take(DISCOVERY_QUEUE_LIMIT)
                                }
                                runOnUiThread {
                                    if (!foreground || !unlocked || page != Page.ARCHIVE) return@runOnUiThread
                                    batch.onSuccess { startDiscovery(it, retry = true) }
                                        .onFailure { message(R.string.private_data_unavailable) }
                                }
                            }
                            1 -> if (failed.isEmpty()) message(R.string.no_failed_addresses) else showDialog(
                                AlertDialog.Builder(this).setTitle(R.string.failed_addresses)
                                    .setItems(failed.take(30).map { (address, reason) ->
                                        "${address.substringBefore('?')} · ${crawlFailureLabel(reason)}"
                                    }.toTypedArray()) { _, index ->
                                        startDiscovery(listOf(failed[index].first), retry = true)
                                    }.setPositiveButton(R.string.retry_action) { _, _ ->
                                        startDiscovery(failed.map { it.first }, retry = true)
                                    }
                                    .setNegativeButton(R.string.cancel, null))
                            2 -> crawlLimits()
                            3 -> manageIndex()
                            4 -> queueSettings()
                            5 -> {
                                val status = listOf(summary, getString(connectionLabel()), getString(archiveStatus),
                                    getString(R.string.crawl_queue_count, archiveProgress?.pending ?: 0),
                                    BuildConfig.VERSION_NAME).joinToString("\n")
                                copySensitive(getString(R.string.copy_crawl_diagnostics), status)
                            }
                            6 -> showDialog(AlertDialog.Builder(this).setMessage(R.string.clear_saved_text_confirm)
                                .setNegativeButton(R.string.cancel, null)
                                .setPositiveButton(R.string.delete) { _, _ ->
                                    if (crawlRunning) cancelCrawl()
                                    updatePrivateItem(Page.ARCHIVE, content::clearPageText)
                                })
                        }
                    }.setNegativeButton(R.string.cancel, null))
            }
        }
    }

    private fun crawlFailureLabel(reason: String): String = when {
        reason == "robots" -> getString(R.string.crawl_failure_robots)
        reason == "size" -> getString(R.string.crawl_failure_size)
        reason.startsWith("robots-http:") -> getString(R.string.crawl_failure_policy_http, reason.substringAfter(':'))
        reason.startsWith("http:") -> getString(R.string.crawl_failure_http, reason.substringAfter(':'))
        reason == "connection" -> getString(R.string.crawl_failure_connection)
        else -> getString(R.string.crawl_failure_unknown)
    }

    private fun manageIndex() {
        io.execute {
            val sites = runCatching(content::indexSites)
            runOnUiThread {
                if (!foreground || !unlocked || page != Page.ARCHIVE) return@runOnUiThread
                val list = sites.getOrElse {
                    message(R.string.private_data_unavailable)
                    return@runOnUiThread
                }.take(300)
                showDialog(AlertDialog.Builder(this).setTitle(R.string.manage_index)
                    .setItems(list.map { (host, count) -> "$host · $count" }.toTypedArray()) { _, i ->
                        confirmIndexRemoval(list[i].first)
                    }.setPositiveButton(R.string.check_index) { _, _ ->
                        io.execute {
                            val valid = runCatching(content::checkIndex).isSuccess
                            runOnUiThread { message(if (valid) R.string.index_valid else R.string.private_data_unavailable) }
                        }
                    }.setNeutralButton(R.string.clear_index) { _, _ -> confirmIndexRemoval(null) }
                    .setNegativeButton(R.string.cancel, null))
            }
        }
    }

    private fun confirmIndexRemoval(host: String?) {
        showDialog(AlertDialog.Builder(this).setTitle(host ?: getString(R.string.clear_index))
            .setMessage(if (host == null) R.string.clear_index_confirm else R.string.clear_index_site_confirm)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.delete) { _, _ ->
                if (crawlRunning) cancelCrawl()
                updatePrivateItem(Page.ARCHIVE) { content.removeIndexedSite(host) }
            })
    }

    private enum class FileTask { IMPORT_SOURCES, EXPORT_SOURCES, EXPORT_DOWNLOAD }
    private var fileTask: FileTask? = null
    private var fileDownloadId: String? = null
    private var fileResult: android.net.Uri? = null
    @Volatile private var fileAccess = false

    private fun discoverySourceFiles() {
        val actions = arrayOf(getString(R.string.import_sources), getString(R.string.export_sources))
        showDialog(AlertDialog.Builder(this).setTitle(R.string.discovery_source_files)
            .setItems(actions) { _, index ->
                if (index == 0) pickDocument(FileTask.IMPORT_SOURCES, "application/json", null)
                else showDialog(AlertDialog.Builder(this).setMessage(R.string.export_sources_warning)
                    .setPositiveButton(R.string.export_sources) { _, _ ->
                        pickDocument(FileTask.EXPORT_SOURCES, "application/json", "OnionzPro_sources.json")
                    }.setNegativeButton(R.string.cancel, null))
            }.setNegativeButton(R.string.cancel, null))
    }

    @Suppress("DEPRECATION")
    private fun pickDocument(task: FileTask, type: String, name: String?, downloadId: String? = null) {
        val action = if (task == FileTask.IMPORT_SOURCES) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_CREATE_DOCUMENT
        val picker = Intent(action).addCategory(Intent.CATEGORY_OPENABLE).setType(type)
            .apply { if (name != null) putExtra(Intent.EXTRA_TITLE, name) }
        fileTask = task
        fileDownloadId = downloadId
        runCatching { startActivityForResult(picker, 105) }.onFailure {
            fileTask = null
            fileDownloadId = null
            message(R.string.private_data_unavailable)
        }
    }

    @Deprecated("Uses the Android system document picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 105) return
        fileResult = data?.data?.takeIf { resultCode == RESULT_OK && it.scheme == "content" }
        if (fileResult == null) {
            fileTask = null
            fileDownloadId = null
        }
        runDocumentTask()
    }

    private fun runDocumentTask() {
        if (!foreground || !unlocked) return
        val task = fileTask ?: return
        val uri = fileResult ?: return
        val id = fileDownloadId
        fileTask = null
        fileResult = null
        fileDownloadId = null
        fileAccess = true
        io.execute {
            val result = runCatching {
                when (task) {
                    FileTask.IMPORT_SOURCES -> {
                        val text = requireNotNull(contentResolver.openInputStream(uri)).use { stream ->
                            val bytes = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            while (true) {
                                val n = stream.read(buffer)
                                if (n < 0) break
                                require(bytes.size() + n <= 2_000_000)
                                bytes.write(buffer, 0, n)
                            }
                            bytes.toString("UTF-8")
                        }
                        val rows = org.json.JSONArray(text)
                        val imported = (0 until rows.length()).mapNotNull { index ->
                            val row = rows.optJSONObject(index)
                            val raw = row?.optString("url") ?: rows.optString(index)
                            crawlAddress(raw)?.let { address ->
                                PrivateContent.CrawlSource(address, row?.optBoolean("enabled", true) ?: true,
                                    row?.optBoolean("linksOnly", false) ?: false)
                            }
                        }
                        val combined = (content.sourceSettings() + imported).distinctBy(PrivateContent.CrawlSource::address)
                        require(fileAccess && imported.isNotEmpty() && combined.size <= 500)
                        content.saveSourceSettings(combined)
                    }
                    FileTask.EXPORT_SOURCES -> {
                        val rows = org.json.JSONArray()
                        for (source in content.sourceSettings()) {
                            rows.put(org.json.JSONObject().put("url", source.address).put("enabled", source.enabled)
                                .put("linksOnly", source.linksOnly))
                        }
                        check(fileAccess)
                        requireNotNull(contentResolver.openOutputStream(uri, "wt")).use {
                            it.write(rows.toString(2).toByteArray(Charsets.UTF_8))
                        }
                    }
                    FileTask.EXPORT_DOWNLOAD -> {
                        check(prefs.getBoolean("externalDownloads", false))
                        content.exportDownload(requireNotNull(id), {
                            requireNotNull(contentResolver.openOutputStream(uri, "wt"))
                        }) { fileAccess && prefs.getBoolean("externalDownloads", false) }
                    }
                }
            }
            if (result.isFailure && task != FileTask.IMPORT_SOURCES) {
                runCatching { android.provider.DocumentsContract.deleteDocument(contentResolver, uri) }
            }
            runOnUiThread {
                message(if (result.isSuccess) R.string.document_task_done else R.string.document_task_failed)
                if (page == Page.ARCHIVE && task == FileTask.IMPORT_SOURCES && result.isSuccess &&
                    foreground && unlocked) sourceDialog()
            }
        }
    }

    private fun crawlLimits() {
        val box = column().apply { setPadding(dp(20), dp(10), dp(20), dp(10)) }
        fun slider(title: Int, choices: IntArray, current: Int, format: (Int) -> String = Int::toString):
                Pair<android.widget.SeekBar, TextView> {
            val heading = text("", 15f, ivory, true)
            val control = android.widget.SeekBar(this).apply {
                max = choices.lastIndex
                progress = nearestSliderIndex(choices, current)
                contentDescription = getString(title)
            }
            fun label(position: Int) {
                val value = format(choices[position])
                heading.text = getString(R.string.crawl_slider_label, getString(title), value)
                control.stateDescription = value
            }
            label(control.progress)
            control.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) = Unit
                override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                    label(progress)
                }
            })
            box.addView(heading)
            box.addView(control)
            return control to heading
        }
        fun unlimited(label: Int, key: String, control: Pair<android.widget.SeekBar, TextView>): android.widget.Switch =
            android.widget.Switch(this).apply {
                text = getString(label)
                isChecked = prefs.getBoolean(key, false)
                control.first.isEnabled = !isChecked
                control.second.isEnabled = !isChecked
                setOnCheckedChangeListener { _, active ->
                    control.first.isEnabled = !active
                    control.second.isEnabled = !active
                }
                box.addView(this)
            }
        val limits = CrawlTuning.from(prefs)
        val pages = slider(R.string.crawl_pages_slider, CrawlPreferences.pageScale,
            prefs.getInt("crawlLimit", CrawlPreferences.defaultPages))
        val unlimitedPages = unlimited(R.string.crawl_unlimited_pages, "crawlUnlimited", pages)
        val workerRange = IntArray(CrawlPreferences.maxWorkers) { it + 1 }
        val workers = slider(R.string.crawl_sites_slider, workerRange, limits.workers)
        val speed = slider(R.string.crawl_delay_slider, CrawlPreferences.delayScale, limits.delayMs.toInt()) {
            getString(R.string.crawl_milliseconds, it)
        }
        val perSite = slider(R.string.crawl_per_site_slider, CrawlPreferences.siteScale, limits.sitePages)
        val storage = slider(R.string.crawl_storage_slider, CrawlPreferences.storageScale,
            prefs.getInt("archiveCapMb", CrawlPreferences.defaultStorageMb)) { getString(R.string.crawl_megabytes, it) }
        val unlimitedStorage = unlimited(R.string.crawl_unlimited_storage, "archiveUnlimitedStorage", storage)
        val memory = slider(R.string.crawl_memory_slider, CrawlPreferences.memoryScale, limits.memoryMb) {
            getString(R.string.crawl_megabytes, it)
        }
        box.addView(text(getString(R.string.crawl_profile_explanation), 14f, secondary))
        val scroll = ScrollView(this).apply { addView(box) }
        showDialog(AlertDialog.Builder(this).setTitle(R.string.crawl_limits).setView(scroll)
            .setNegativeButton(R.string.cancel, null).setNeutralButton(R.string.crawl_high_performance) { _, _ ->
                showDialog(AlertDialog.Builder(this).setMessage(R.string.crawl_high_performance_confirmation)
                    .setNegativeButton(R.string.cancel) { _, _ -> crawlLimits() }
                    .setPositiveButton(R.string.crawl_high_performance) { _, _ ->
                        prefs.edit().putInt("crawlWorkers", CrawlPreferences.maxWorkers).putInt("crawlDelayMs", 250)
                            .putInt("crawlMemoryMb", 256).apply()
                        crawlLimits()
                    })
            }.setPositiveButton(R.string.save) { _, _ ->
                prefs.edit().putInt("crawlLimit", CrawlPreferences.pageScale[pages.first.progress])
                    .putBoolean("crawlUnlimited", unlimitedPages.isChecked)
                    .putInt("crawlWorkers", workerRange[workers.first.progress])
                    .putInt("crawlDelayMs", CrawlPreferences.delayScale[speed.first.progress])
                    .putInt("crawlSitePages", CrawlPreferences.siteScale[perSite.first.progress])
                    .putInt("archiveCapMb", CrawlPreferences.storageScale[storage.first.progress])
                    .putBoolean("archiveUnlimitedStorage", unlimitedStorage.isChecked)
                    .putInt("crawlMemoryMb", CrawlPreferences.memoryScale[memory.first.progress]).apply()
            })
    }

    private fun confirmDownload(response: WebResponse, generation: Long) {
        val stream = response.body ?: return
        val address = DestinationPolicy.onion(response.uri)
        if (!foreground || !unlocked || activeBody != null || address == null) {
            closeDownloadStream(stream)
            if (activeBody != null) toast(R.string.download_busy)
            return
        }
        downloadGeneration = generation
        activeBody = stream
        val commit = DownloadCommit()
        downloadCommit = commit
        val name = ResponseMetadata.attachmentName(ArchiveFetcher.header(response, "content-disposition"),
            address.path.substringAfterLast('/')).ifBlank { getString(R.string.downloads) }
        val mime = ArchiveFetcher.header(response, "content-type").take(512)
        val encoding = ArchiveFetcher.header(response, "content-encoding")
        val length = if (encoding.isBlank() || encoding.equals("identity", true)) {
            ArchiveFetcher.header(response, "content-length").toLongOrNull()?.coerceAtLeast(0) ?: 0L
        } else 0L
        if (length > PrivateContent.MAX_DOWNLOAD) {
            stopDownload()
            toast(R.string.download_too_large)
            return
        }
        var accepted = false
        val consentDeadline = android.os.SystemClock.elapsedRealtime() + 30_000L
        val previewNotice = if (ResponseMetadata.canPreview(mime, length)) R.string.download_preview_limits
            else R.string.download_type_unavailable
        val dialog = showDialog(AlertDialog.Builder(this).setTitle(R.string.download_confirm)
            .setMessage(name + "\n\n" + getString(R.string.download_private_explanation) +
                "\n\n" + getString(previewNotice))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                val engine = live?.engine()
                if (activeBody !== stream || engine?.ready() != true || engine.generation() != generation ||
                    !foreground || android.os.SystemClock.elapsedRealtime() >= consentDeadline) {
                    stopDownload()
                    toast(R.string.download_approval_expired)
                    return@setPositiveButton
                }
                accepted = true
                transferName = name
                transferBytes = 0L
                transferTotal = length
                if (page == Page.DOWNLOADS) render()
                val limit = 300_000L
                val deadline = android.os.SystemClock.elapsedRealtime() + limit
                val expired = java.util.concurrent.atomic.AtomicBoolean()
                val timeout = Runnable {
                    if (activeBody === stream && commit.cancel()) {
                        expired.set(true)
                        closeDownloadStream(stream)
                    }
                }
                handler.postDelayed(timeout, limit)
                transferIo.execute {
                    var lastUpdate = 0L
                    val saved = runCatching {
                        response.setReadTimeoutMillis(25000)
                        content.keepDownload(stream, name, mime, length, commit, {
                            activeBody === stream && engine?.ready() == true &&
                                engine.scope() == BrowserEngine.Scope.ONION && engine.generation() == generation &&
                                android.os.SystemClock.elapsedRealtime() < deadline
                        }) { bytes ->
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - lastUpdate >= 250L) {
                                lastUpdate = now
                                runOnUiThread {
                                    if (activeBody === stream) {
                                        transferBytes = bytes
                                        updateTransfer()
                                    }
                                }
                            }
                        }
                    }
                    runCatching(stream::close)
                    runOnUiThread {
                        handler.removeCallbacks(timeout)
                        if (activeBody === stream) {
                            activeBody = null
                            downloadCommit = null
                            downloadGeneration = -1L
                            transferName = null
                            if (unlocked && foreground) {
                                toast(when {
                                    saved.isSuccess -> R.string.download_done
                                    saved.exceptionOrNull() is PrivateStorageFull -> R.string.private_storage_full
                                    expired.get() || android.os.SystemClock.elapsedRealtime() >= deadline ->
                                        R.string.download_timed_out
                                    else -> R.string.download_failed
                                })
                                if (page == Page.DOWNLOADS) render()
                            }
                        }
                    }
                }
            })
        downloadConsent = dialog
        val pendingExpiry = Runnable {
            if (downloadConsent === dialog && !accepted && activeBody === stream) {
                stopDownload()
                toast(R.string.download_approval_expired)
            }
        }
        handler.postDelayed(pendingExpiry, 30_000L)
        dialog.setOnDismissListener {
            handler.removeCallbacks(pendingExpiry)
            if (activeDialog === dialog) activeDialog = null
            if (downloadConsent === dialog) downloadConsent = null
            if (!accepted && activeBody === stream) stopDownload()
        }
    }

    private fun updateTransfer() {
        val name = transferName ?: return
        val received = android.text.format.Formatter.formatShortFileSize(this, transferBytes)
        val expected = if (transferTotal > 0) android.text.format.Formatter.formatShortFileSize(this, transferTotal) else null
        transferLabel?.text = if (expected == null) getString(R.string.download_progress, name, received)
        else getString(R.string.download_progress_total, name, received, expected)
    }

    private fun stopDownload(): Boolean {
        val stream = activeBody
        if (stream == null || downloadCommit?.cancel() == false) return false
        activeBody = null
        downloadCommit = null
        downloadGeneration = -1L
        transferName = null
        transferCard?.visibility = View.GONE
        val pending = downloadConsent
        downloadConsent = null
        pending?.dismiss()
        closeDownloadStream(stream)
        return true
    }

    private fun closeDownloadStream(input: java.io.InputStream) {
        Thread({ runCatching(input::close) }, "private-download-stop").apply { isDaemon = true }.start()
    }

    private fun confirmDelete(action: () -> Unit) {
        showDialog(AlertDialog.Builder(this).setMessage(R.string.delete_item)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.delete) { _, _ -> action() })
    }

    private fun historySettings() {
        val enabled = prefs.getBoolean("keepHistory", false)
        val items = listOf(getString(if (enabled) R.string.history_off else R.string.history_on),
            getString(R.string.history_recent), getString(R.string.history_clear))
        showDialog(AlertDialog.Builder(this).setTitle(R.string.history_controls)
            .setItems(items.toTypedArray()) { _, selected ->
                when (selected) {
                    0 -> {
                        prefs.edit().putBoolean("keepHistory", !enabled).apply()
                        if (enabled) clearPrivateHistory()
                    }
                    1 -> io.execute {
                        val result = runCatching(content::history)
                        runOnUiThread {
                            if (!foreground || !unlocked || page != Page.SETTINGS) return@runOnUiThread
                            result.onFailure { message(R.string.history_unavailable) }
                            result.onSuccess { records ->
                                if (records.isEmpty()) message(R.string.history_empty)
                                else showDialog(AlertDialog.Builder(this).setTitle(R.string.history_recent)
                                    .setItems(records.map { it.second.ifBlank { it.first } }.toTypedArray()) { _, n ->
                                        openOnion(records[n].first)
                                    })
                            }
                        }
                    }
                    2 -> confirmDelete { clearPrivateHistory() }
                }
            })
    }

    private fun clearPrivateHistory() {
        historyGeneration++
        io.execute {
            val cleared = runCatching(content::clearHistory).isSuccess
            runOnUiThread {
                if (foreground && unlocked && !isDestroyed) {
                    if (cleared) toast(R.string.history_cleared)
                    else showDialog(AlertDialog.Builder(this).setMessage(R.string.history_clear_error)
                        .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.retry_action) { _, _ ->
                            clearPrivateHistory()
                        })
                }
            }
        }
    }

    private fun backupSettings() {
        val items = arrayOf(getString(R.string.create_backup), getString(R.string.restore_backup))
        showDialog(AlertDialog.Builder(this).setTitle(R.string.local_backup)
            .setItems(items) { _, selected ->
                if (selected == 0) backupAction(false)
                else showDialog(AlertDialog.Builder(this).setTitle(R.string.restore_backup)
                    .setMessage(R.string.backup_replace).setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok) { _, _ -> backupAction(true) })
            })
    }

    private fun backupAction(restore: Boolean) {
        io.execute {
            val result = runCatching {
                if (restore) library.restore(content.readBackup())
                else content.backUp(library.snapshot())
            }
            runOnUiThread {
                if (unlocked && foreground) toast(if (result.isSuccess) R.string.backup_done else R.string.backup_unavailable)
            }
        }
    }

    private fun downloads(body: LinearLayout) {
        title(body, getString(R.string.downloads))
        if (transferName != null) {
            val transfer = card()
            transferCard = transfer
            transferLabel = text("", 15f, ivory).also(transfer::addView)
            updateTransfer()
            spacer(transfer, 8)
            transfer.addView(button(getString(R.string.cancel_download)) {
                if (stopDownload()) render() else toast(R.string.download_finishing)
            })
            body.addView(transfer)
            spacer(body, 10)
        }
        val list = column()
        body.addView(list)
        val loading = text(getString(R.string.loading_downloads), 16f, secondary).also(list::addView)
        io.execute {
            val result = runCatching(content::downloads)
            runOnUiThread {
                if (!foreground || !unlocked || page != Page.DOWNLOADS || !list.isAttachedToWindow) return@runOnUiThread
                list.removeView(loading)
                result.onFailure { list.addView(text(getString(R.string.private_data_unavailable), 16f, secondary)) }
                result.onSuccess { items -> showDownloads(list, items) }
            }
        }
    }

    private fun showDownloads(body: LinearLayout, items: List<PrivateDownload>) {
        if (items.isEmpty()) body.addView(text(getString(R.string.download_empty), 16f, secondary))
        items.forEach { item ->
            body.addView(button(item.name) {
                val size = android.text.format.Formatter.formatShortFileSize(this, item.bytes)
                val actions = arrayListOf(getString(R.string.preview), getString(R.string.delete))
                val external = prefs.getBoolean("externalDownloads", false)
                if (external) actions.add(getString(R.string.export_download))
                showDialog(AlertDialog.Builder(this).setTitle(item.name + " · " + size)
                    .setItems(actions.toTypedArray()) { _, selection ->
                        when (selection) {
                            0 -> preview(item)
                            1 -> confirmDelete { updatePrivateItem(Page.DOWNLOADS) { content.deleteDownload(item.id) } }
                            2 -> showDialog(AlertDialog.Builder(this).setMessage(R.string.export_download_warning)
                                .setPositiveButton(R.string.export_download) { _, _ ->
                                    pickDocument(FileTask.EXPORT_DOWNLOAD, "application/octet-stream", item.name, item.id)
                                }.setNegativeButton(R.string.cancel, null))
                        }
                    }.setNegativeButton(R.string.cancel, null))
            })
            spacer(body, 8)
        }
    }

    private fun preview(item: PrivateDownload) {
        val type = ResponseMetadata.mediaType(item.type)
        val textType = type in setOf("text/plain", "text/csv", "application/json") && item.bytes <= 1_000_000
        val imageType = type in setOf("image/png", "image/jpeg", "image/webp", "image/gif")
        if (item.bytes > 8_000_000 || (!textType && !imageType)) {
            message(R.string.preview_unavailable)
            return
        }
        io.execute {
            val value = runCatching {
                val data = content.downloadPreview(item)
                try {
                    // Pictures from onion sites are decoded in a separate isolated process, away from the vault key.
                    if (textType) ResponseMetadata.decodedText(data, item.type) else ImageDecodeService.decode(this, data)
                } finally {
                    data.fill(0)
                }
            }
            runOnUiThread {
                if (!foreground || !unlocked || page != Page.DOWNLOADS) return@runOnUiThread
                value.onFailure { message(R.string.preview_unavailable) }
                value.onSuccess { display ->
                    val preview = if (display is String) ScrollView(this).apply {
                        addView(text(display, 16f, ivory).apply { setPadding(dp(20), dp(12), dp(20), dp(12)) })
                    } else ImageView(this).apply {
                        adjustViewBounds = true
                        setImageBitmap(display as android.graphics.Bitmap)
                    }
                    showDialog(AlertDialog.Builder(this).setTitle(item.name).setView(preview)
                        .setPositiveButton(android.R.string.ok, null))
                }
            }
        }
    }

    private fun pinField(password: Boolean = false) = edit(
        if (password) R.string.private_password else R.string.private_pin, "", if (password) 120 else 16
    ).apply {
        inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            else InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
        setSingleLine()
    }

    private fun strengthMeter(field: EditText, password: Boolean): LinearLayout {
        val box = column()
        val meter = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 3
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val label = text("", 14f, secondary).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        box.addView(meter)
        box.addView(label)
        fun update(value: CharSequence) {
            val rating = lockStrength(value, password)
            meter.progress = when (rating) {
                LockStrength.INCOMPLETE -> 0
                LockStrength.COMMON_PATTERN -> 1
                LockStrength.FAIR -> 2
                LockStrength.STRONG -> 3
            }
            label.text = getString(when (rating) {
                LockStrength.INCOMPLETE -> if (password) R.string.password_rules else R.string.pin_rules
                LockStrength.COMMON_PATTERN -> R.string.strength_common
                LockStrength.FAIR -> if (password) R.string.strength_password_hint else R.string.strength_pin_hint
                LockStrength.STRONG -> R.string.strength_strong
            })
        }
        field.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { update(s ?: "") }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        update(field.text)
        return box
    }

    /** Seals or opens the data key with a Keystore key that needs a strong fingerprint or the Android screen lock. */
    private fun vaultDeviceLock(enrol: Boolean, done: (Boolean) -> Unit) {
        if (promptCancellation != null) return
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        if (getSystemService(BiometricManager::class.java).canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            message(R.string.lock_unavailable)
            done(false)
            return
        }
        val prepared = runCatching { vault.prepareAuthLock(enrol) }.getOrElse {
            message(R.string.private_data_unavailable)
            done(false)
            return
        }
        val cancellation = CancellationSignal()
        promptCancellation = cancellation
        BiometricPrompt.Builder(this).setTitle(getString(R.string.lock_title))
            .apply { if (enrol) setSubtitle(getString(R.string.lock_authenticate)) }
            .setAllowedAuthenticators(authenticators).build()
            .authenticate(BiometricPrompt.CryptoObject(prepared), cancellation, mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (promptCancellation === cancellation) promptCancellation = null
                        if (enrol) vault.abandonAuthLock(prepared)
                        done(false)
                    }
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (promptCancellation !== cancellation || !foreground || isDestroyed) {
                            if (enrol) vault.abandonAuthLock(prepared)
                            return
                        }
                        promptCancellation = null
                        val cipher = result.cryptoObject?.cipher
                        if (cipher != null && runCatching { vault.completeAuthLock(cipher, enrol) }.isSuccess) {
                            done(true)
                        } else {
                            if (enrol) vault.abandonAuthLock(prepared)
                            message(R.string.private_data_unavailable)
                            done(false)
                        }
                    }
                })
    }

    private fun vaultBiometrics(enrol: Boolean) {
        if (promptCancellation != null) return
        val strength = BiometricManager.Authenticators.BIOMETRIC_STRONG
        if (getSystemService(BiometricManager::class.java).canAuthenticate(strength) != BiometricManager.BIOMETRIC_SUCCESS) {
            message(R.string.lock_unavailable)
            return
        }
        val prepared = runCatching { vault.prepareBiometrics(enrol) }.getOrElse {
            message(R.string.lock_unavailable)
            return
        }
        val cancellation = CancellationSignal()
        promptCancellation = cancellation
        BiometricPrompt.Builder(this).setTitle(getString(R.string.biometric_unlock))
            .setAllowedAuthenticators(strength)
            .setNegativeButton(getString(R.string.cancel), mainExecutor) { _, _ -> cancellation.cancel() }
            .build().authenticate(BiometricPrompt.CryptoObject(prepared), cancellation, mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (promptCancellation === cancellation) promptCancellation = null
                        if (enrol) vault.abandonBiometrics(prepared)
                    }
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (promptCancellation !== cancellation || !foreground || isDestroyed) {
                            if (enrol) vault.abandonBiometrics(prepared)
                            return
                        }
                        promptCancellation = null
                        val cipher = result.cryptoObject?.cipher ?: run {
                            if (enrol) vault.abandonBiometrics(prepared)
                            message(R.string.lock_unavailable)
                            return
                        }
                        if (runCatching { vault.completeBiometrics(cipher, enrol) }.isSuccess) {
                            unlocked = true
                            render()
                        } else {
                            if (enrol) vault.abandonBiometrics(prepared)
                            message(R.string.lock_unavailable)
                        }
                    }
                })
    }

    private fun enrolPin(password: Boolean) {
        val first = pinField(password).apply { tag = true }
        val confirmation = pinField(password).apply {
            hint = getString(if (password) R.string.password_confirm else R.string.pin_confirm)
        }
        val box = column().apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(text(getString(if (password) R.string.password_rules else R.string.pin_rules), 15f, secondary))
            spacer(this, 8)
            addView(first)
            addView(strengthMeter(first, password))
            spacer(this, 6)
            addView(confirmation)
        }
        val dialog = showDialog(AlertDialog.Builder(this).setTitle(if (password) R.string.set_password else R.string.set_pin).setView(box)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.save, null))
        val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        button.setOnClickListener {
            val pin = first.text.toString().toCharArray()
            val repeated = confirmation.text.toString().toCharArray()
            val valid = PrivateVault.accepted(pin, password) && pin.contentEquals(repeated)
            repeated.fill(0.toChar())
            if (!valid) {
                pin.fill(0.toChar())
                confirmation.error = getString(if (password) R.string.password_rules else R.string.pin_rules)
                return@setOnClickListener
            }
            first.text.clear()
            confirmation.text.clear()
            button.isEnabled = false
            io.execute {
                val result = try {
                    runCatching {
                        library.migrateLegacy()
                        vault.preparePin(pin, password)
                    }
                } finally {
                    pin.fill(0.toChar())
                }
                runOnUiThread {
                    if (!foreground || !unlocked || isDestroyed || !dialog.isShowing || activeDialog !== dialog) {
                        return@runOnUiThread
                    }
                    val saved = result.mapCatching(vault::enablePreparedPin)
                    if (saved.isSuccess) {
                        dialog.dismiss()
                        render()
                    } else {
                        button.isEnabled = true
                        confirmation.error = getString(R.string.private_data_unavailable)
                    }
                }
            }
        }
    }

    private fun pinDialog(remove: Boolean, revokeBiometrics: Boolean = false) {
        val password = runCatching(vault::usesPassword).getOrDefault(false)
        val field = pinField(password)
        val dialog = showDialog(AlertDialog.Builder(this)
            .setTitle(when {
                remove -> if (password) R.string.remove_password else R.string.remove_pin
                revokeBiometrics -> R.string.revoke_biometric
                else -> R.string.lock_title
            })
            .setView(field).setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.unlock, null))
        val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        button.setOnClickListener {
            val pin = field.text.toString().toCharArray()
            if (!PrivateVault.accepted(pin, password)) {
                pin.fill(0.toChar())
                field.error = getString(if (password) R.string.password_rules else R.string.pin_rules)
                return@setOnClickListener
            }
            button.isEnabled = false
            field.text.clear()
            io.execute {
                val result = try {
                    runCatching { vault.verifyPin(pin) }
                } finally {
                    pin.fill(0.toChar())
                }
                runOnUiThread {
                    val verified = result.getOrNull() as? PrivateVault.Attempt.Verified
                    try {
                        if (!foreground || isDestroyed || !dialog.isShowing || activeDialog !== dialog) {
                            return@runOnUiThread
                        }
                        button.isEnabled = true
                        result.onSuccess { outcome ->
                            when (outcome) {
                                is PrivateVault.Attempt.Verified -> {
                                    if (runCatching { vault.applyVerifiedPin(outcome, remove, revokeBiometrics) }.isSuccess) {
                                        unlocked = true
                                        dialog.dismiss()
                                        render()
                                        if (remove && prefs.getBoolean("appLock", false)) {
                                            // Keep device authentication meaningful once the PIN no longer seals the data.
                                            vaultDeviceLock(enrol = true) { sealed ->
                                                if (!sealed) {
                                                    prefs.edit().putBoolean("appLock", false).apply()
                                                    render()
                                                }
                                            }
                                        }
                                    } else {
                                        lockInterface()
                                        if (!unlocked) render()
                                        message(R.string.private_data_unavailable)
                                    }
                                }
                                PrivateVault.Attempt.Incorrect -> field.error = getString(if (password) R.string.password_wrong else R.string.pin_wrong)
                                is PrivateVault.Attempt.Delayed -> field.error = resources.getQuantityString(
                                    R.plurals.pin_wait, outcome.seconds.toInt(), outcome.seconds)
                            }
                        }.onFailure { field.error = getString(R.string.private_data_unavailable) }
                    } finally {
                        verified?.close()
                    }
                }
            }
        }
    }

    private fun toast(id: Int) {
        if (foreground && !isFinishing) Toast.makeText(this, id, Toast.LENGTH_SHORT).show()
    }

    private fun message(id: Int) {
        if (!foreground || isDestroyed || isFinishing) return
        showDialog(AlertDialog.Builder(this).setMessage(id).setPositiveButton(android.R.string.ok, null))
    }

    private fun showDialog(builder: AlertDialog.Builder): AlertDialog = builder.create().also { dialog ->
        privateKeyboard?.dismiss()
        activeDialog?.dismiss()
        activeDialog = dialog
        dialog.setOnDismissListener { if (activeDialog === dialog) activeDialog = null }
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.window?.decorView?.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        dialog.window?.decorView?.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
    }

    private fun open(destination: Page) {
        if (page != destination) {
            if (page == Page.ABOUT_WEB || destination == Page.ABOUT_WEB) {
                stopDownload()
                live?.end()
            }
            if (page == Page.ABOUT_WEB || destination == Page.ABOUT_WEB) cancelCrawl()
            if (page == Page.ARCHIVE) clearArchiveSearch()
        }
        page = destination
        render()
    }

    private fun card(): LinearLayout = column().apply {
        setPadding(dp(18), dp(18), dp(18), dp(18))
        background = shape(panel, 19, edge)
    }

    private fun section(parent: LinearLayout, title: String, description: String) {
        val box = card()
        box.addView(text(title, 20f, ivory, true))
        spacer(box, 8)
        box.addView(text(description, 16f, secondary))
        parent.addView(box)
        spacer(parent, 12)
    }

    private fun title(parent: LinearLayout, value: String) {
        parent.addView(text(value, 30f, ivory, true).apply { letterSpacing = -.028f })
        spacer(parent, 14)
    }

    private fun button(value: String, primary: Boolean = false, click: () -> Unit): TextView =
        text(value, 16f, if (primary) ink else gold, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(54)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = RippleDrawable(
                ColorStateList.valueOf(if (primary) 0x300B0804 else 0x28F6CD64),
                shape(if (primary) gold else panel, 13, if (primary) null else edge),
                null
            )
            isFocusable = true
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = android.widget.Button::class.java.name
                }
            }
            setOnClickListener { click() }
        }

    private class LocalEdit(context: Context) : EditText(context) {
        override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? = null
        override fun onCheckIsTextEditor(): Boolean = false
        override fun onTextContextMenuItem(id: Int): Boolean = false
        override fun onDragEvent(event: android.view.DragEvent): Boolean = false
    }

    private fun edit(label: Int, value: String, max: Int, showKeypad: Boolean = true): EditText {
        return LocalEdit(this).apply {
            hint = getString(label)
            setText(value)
            filters = arrayOf(android.text.InputFilter.LengthFilter(max))
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            isSaveEnabled = false
            setTextColor(ivory)
            setHintTextColor(secondary)
            textSize = 16f
            minHeight = dp(54)
            setPadding(dp(13), dp(8), dp(13), dp(8))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            background = shape(panel, 12, edge)
            setCustomSelectionActionModeCallback(NoSharing)
            setCustomInsertionActionModeCallback(NoSharing)
            showSoftInputOnFocus = false
            if (showKeypad) {
                setOnClickListener { privateKeys(this, label, max) }
                // The first tap on an unfocused box only focuses it, so open the keypad on that tap too.
                setOnTouchListener { view, event ->
                    if (event.actionMasked == android.view.MotionEvent.ACTION_UP && view.isEnabled && !view.isFocused &&
                        event.x >= 0 && event.y >= 0 && event.x <= view.width && event.y <= view.height) {
                        view.performClick()
                    }
                    false
                }
            }
        }
    }

    private fun privateKeys(target: EditText, label: Int, maximum: Int) {
        if (privateKeyboard?.isShowing == true) return
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(target.windowToken, 0)
        openPrivateKeys(label, target.text.toString(), maximum, showStrength = target.tag == true) { value ->
            if (target.isAttachedToWindow && foreground && (unlocked || label == R.string.private_pin ||
                    label == R.string.private_password)) {
                target.setText(value)
                target.setSelection(target.text.length)
                target.requestFocus()
            }
        }
    }

    private fun openPrivateKeys(label: Int, initial: String, maximum: Int, showStrength: Boolean = false,
                                accept: (String) -> Unit) {
        if (!foreground || privateKeyboard?.isShowing == true) return
        val digits = label == R.string.private_pin
        val password = label == R.string.private_password
        val url = label == R.string.onion_address
        val multi = label in setOf(R.string.bridge_input, R.string.note, R.string.web_private_input,
            R.string.discovery_sources)
        val editor = edit(label, initial, maximum, false).apply {
            inputType = when {
                digits -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                multi -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                url -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                else -> InputType.TYPE_CLASS_TEXT
            }
            if (multi) maxLines = 4 else setSingleLine()
            if (digits || password) transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
            selectAll()
        }
        val box = column().apply {
            setPadding(dp(12), dp(7), dp(12), 0)
            addView(editor)
            if (showStrength) addView(strengthMeter(editor, password))
        }
        val keys = column()
        spacer(box, 8)
        box.addView(keys)
        val candidates = column()
        box.addView(candidates)
        var symbols = false
        var capital = false
        var chinese = false
        var unicode = false
        var composition = ""
        fun replace(value: String, erase: Boolean = false) {
            val contents = editor.text
            var begin = minOf(editor.selectionStart, editor.selectionEnd).coerceIn(0, contents.length)
            var end = maxOf(editor.selectionStart, editor.selectionEnd).coerceIn(0, contents.length)
            if (contents.isNotEmpty()) {
                val boundaries = android.icu.text.BreakIterator.getCharacterInstance().apply {
                    setText(contents.toString())
                }
                if (!boundaries.isBoundary(end)) end = boundaries.following(end)
                if (!boundaries.isBoundary(begin) || erase && begin == end && begin > 0) {
                    begin = boundaries.preceding(begin)
                }
            }
            if (contents.length - (end - begin) + value.length <= maximum) {
                contents.replace(begin, end, value)
            } else {
                editor.error = getString(R.string.private_input_maximum)
            }
        }
        fun keyRow(labels: List<Pair<String, () -> Unit>>, parent: LinearLayout = keys, keyWidth: Int? = null) {
            val line = row().apply { gravity = Gravity.CENTER_HORIZONTAL }
            val scroll = android.widget.HorizontalScrollView(this).apply {
                isFillViewport = true
                isHorizontalScrollBarEnabled = false
                addView(line, FrameLayout.LayoutParams(-2, -2))
            }
            labels.forEach { (value, click) ->
                val width = keyWidth ?: if (value.length > 3) 78 else 48
                line.addView(button(value, click = click).apply {
                    minHeight = dp(48)
                    setPadding(0, dp(4), 0, dp(4))
                    maxLines = 1
                    contentDescription = when (value) {
                        "⌫" -> getString(R.string.key_delete)
                        "⇧" -> getString(R.string.key_shift)
                        "↵" -> getString(R.string.key_newline)
                        "123+" -> getString(R.string.key_symbols)
                        "ABC" -> getString(R.string.key_letters)
                        "U+" -> getString(R.string.key_unicode)
                        else -> value
                    }
                }, LinearLayout.LayoutParams(dp(width), -2).apply {
                    setMargins(dp(1), dp(1), dp(1), dp(1))
                })
            }
            parent.addView(scroll)
        }
        fun refreshCandidates() {
            candidates.removeAllViews()
            if (!unicode && !chinese) return
            val instruction = when {
                unicode && composition.isEmpty() -> getString(R.string.key_unicode_hint)
                chinese && composition.isEmpty() -> getString(R.string.key_pinyin_hint)
                unicode -> "U+" + composition
                else -> composition
            }
            candidates.addView(text(instruction, 15f, ivory).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            })
            if (chinese && composition.isNotEmpty()) {
                val options = pinyin[composition].orEmpty()
                if (options.isEmpty()) {
                    candidates.addView(text(getString(R.string.key_pinyin_no_candidates), 14f, secondary))
                } else {
                    keyRow(options.codePoints().toArray().map { point ->
                        val character = String(Character.toChars(point))
                        character to {
                            replace(character)
                            composition = ""
                            refreshCandidates()
                        }
                    }, candidates)
                }
            }
        }
        fun refreshKeys() {
            keys.removeAllViews()
            val columns = ((resources.configuration.screenWidthDp - 56) / 50).coerceIn(3, 12)
            // Ten keys a row, sized to fit the keypad's width, in the usual keyboard order.
            val unit = ((resources.configuration.screenWidthDp - 56) / 10 - 2).coerceIn(26, 48)
            val rows = when {
                digits -> listOf("123", "456", "789", "0")
                unicode -> listOf("0123456789", "ABCDEF")
                chinese -> listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
                symbols -> ".:/?#&=+%_-@~!$'()*;,[]{}<>\"^|`".chunked(10)
                else -> listOf("1234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm.")
            }
            for (letters in rows) {
                keyRow(letters.map { char ->
                    val value = if (capital && !chinese) char.uppercaseChar().toString() else char.toString()
                    value to {
                        if (unicode || chinese) {
                            if (composition.length < 6) composition += value
                            refreshCandidates()
                        } else replace(value)
                    }
                }, keys, if (digits) null else unit)
            }
            val commands = buildList<Pair<String, () -> Unit>> {
                if (unicode || chinese) {
                    add("ABC" to {
                        composition = ""
                        unicode = false
                        chinese = false
                        symbols = false
                        refreshKeys()
                    })
                    if (unicode) add(getString(R.string.key_insert) to {
                        val value = PrivateText.literalCodePoint(composition)
                        if (value == null) {
                            editor.error = getString(R.string.key_unicode_hint)
                        } else {
                            editor.error = null
                            replace(value)
                            composition = ""
                            unicode = false
                            refreshKeys()
                        }
                    })
                } else if (!digits) {
                    add((if (symbols) "ABC" else "123+") to { symbols = !symbols; refreshKeys() })
                    if (!symbols) add("⇧" to { capital = !capital; refreshKeys() })
                    if (!url) add(getString(R.string.key_space) to { replace(" ") })
                    add(getString(R.string.key_pinyin) to { chinese = true; refreshKeys() })
                    if (symbols) add("U+" to { unicode = true; refreshKeys() })
                    if (multi) add("↵" to { replace("\n") })
                }
                add("⌫" to {
                    if (unicode || chinese) {
                        composition = composition.dropLast(1)
                        refreshCandidates()
                    } else replace("", true)
                })
            }
            commands.chunked(columns).forEach { keyRow(it) }
            refreshCandidates()
        }
        refreshKeys()
        val container = ScrollView(this).apply { addView(box) }
        val dialog = AlertDialog.Builder(this).setTitle(R.string.private_keyboard).setView(container)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(android.R.string.ok, null).create()
        val window = dialog.window ?: return
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        privateKeyboard = dialog
        dialog.setOnDismissListener {
            composition = ""
            editor.text.clear()
            if (privateKeyboard === dialog) privateKeyboard = null
        }
        dialog.show()
        window.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (composition.isNotEmpty()) {
                editor.error = getString(R.string.key_finish_composition)
            } else if (foreground && !isDestroyed && PrivateText.wellFormed(editor.text)) {
                accept(editor.text.toString())
                dialog.dismiss()
            }
        }
        editor.requestFocus()
    }

    private fun mark(width: Int, height: Int): ImageView = ImageView(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(width), dp(height))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        setImageResource(R.drawable.onionz_mark)
        scaleType = ImageView.ScaleType.FIT_CENTER
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            setLineSpacing(dp(2).toFloat(), 1f)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }

    private fun spacer(parent: LinearLayout, height: Int) {
        parent.addView(View(this), LinearLayout.LayoutParams(1, dp(height)))
    }

    private fun shape(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        stroke?.let { setStroke(dp(1), it) }
    }

    private fun column() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        isFocusableInTouchMode = true
    }

    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + .5f).toInt()

    private companion object {
        val LIVE_PAGES = setOf(Page.BROWSER, Page.ABOUT_WEB)
        const val CLIPBOARD_CLEAR_MS = 60_000L
        const val TOR_PROJECT_ONION =
            "http://2gzyxa5ihm7nsggfxnu52rck2vv4rvmdlkiu3zzui5du4xyclen53wid.onion/"
        val STARTER_SOURCES = listOf(
            "http://xao2lxsmia2edq2n5zxg6uahx6xox2t7bfjw6b5vdzsxi7ezmqob6qid.onion/",
            "http://juhanurmihxlp77nkq76byazcldy2hlmovfu2epvl5ankdibsot4csyd.onion/onions/",
            "http://sdolvtfhatvsysc6l34d65ymdwxcujausv7k5jk4cy5ttzhjoi6fzvyd.onion/directory/"
        )
    }

    private object NoSharing : android.view.ActionMode.Callback {
        override fun onCreateActionMode(mode: android.view.ActionMode, menu: android.view.Menu): Boolean = false
        override fun onPrepareActionMode(mode: android.view.ActionMode, menu: android.view.Menu): Boolean = false
        override fun onActionItemClicked(mode: android.view.ActionMode, item: android.view.MenuItem): Boolean = false
        override fun onDestroyActionMode(mode: android.view.ActionMode) = Unit
    }

    private class IntroLight(context: Context, private val base: Int, private val accent: Int) : View(context) {
        private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
        private val movement = Matrix()
        private var gradient: LinearGradient? = null
        var progress: Float = 0f
            set(value) { field = value; invalidate() }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w == 0 || h == 0) return
            val y = h * .44f
            gradient = LinearGradient(-w / 2f, y - h / 3f, w / 2f, y + h / 3f,
                intArrayOf(accent and 0xFFFFFF, accent, accent and 0xFFFFFF),
                floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
            brush.shader = gradient
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(base)
            movement.setTranslate(width * (-.8f + 2.4f * progress), 0f)
            gradient?.setLocalMatrix(movement)
            brush.alpha = (48 * kotlin.math.sin(Math.PI * progress)).toInt().coerceIn(0, 48)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), brush)
        }
    }
}
