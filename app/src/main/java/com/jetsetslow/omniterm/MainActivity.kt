package com.jetsetslow.omniterm

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.jetsetslow.omniterm.incoming.Incoming
import com.jetsetslow.omniterm.ui.AppLockGrace
import com.jetsetslow.omniterm.ui.AppLockLeave
import com.jetsetslow.omniterm.ui.AppViewModel
import com.jetsetslow.omniterm.ui.ExternalLaunchRequest
import com.jetsetslow.omniterm.ui.MainAppScreen
import com.jetsetslow.omniterm.ui.appLockLeaveOf
import com.jetsetslow.omniterm.ui.flavorRequestInAppReview
import com.jetsetslow.omniterm.ui.theme.MyApplicationTheme
import java.util.concurrent.atomic.AtomicBoolean
import androidx.compose.ui.res.stringResource

class MainActivity : AppCompatActivity() {
  private var appViewModel: AppViewModel? = null
  companion object {
    const val EXTRA_E2E_FORCE_STARTUP_CRASH = "com.jetsetslow.omniterm.extra.E2E_FORCE_STARTUP_CRASH"
    const val crashPrefsName = "startup_crash_report"
    const val crashKey = "last_crash"
    const val crashTimeKey = "last_crash_time"
    const val crashTtlMs = 7 * 24 * 60 * 60 * 1000L
    val crashRecorderInstalled = AtomicBoolean(false)

    // The navigation bar's scrims under three-button navigation, as enableEdgeToEdge() draws them.
    private val NAVIGATION_BAR_LIGHT_SCRIM = android.graphics.Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
    private val NAVIGATION_BAR_DARK_SCRIM = android.graphics.Color.argb(0x80, 0x1b, 0x1b, 0x1b)

    fun crashEnvironment(): String =
      "App version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), ${BuildConfig.DISTRIBUTION_NAME}\n" +
        "Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})"
  }
  // Where "Report on GitHub" sends users — a prefilled new-issue form they can review before
  // submitting (nothing is sent automatically; they choose what to share).
  private val issuesUrl = "https://github.com/jetsetslow-dev/OmniTerm/issues/new"

  override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
    val vm = appViewModel
    if (vm != null && event.action == android.view.KeyEvent.ACTION_DOWN &&
        vm.currentScreen == com.jetsetslow.omniterm.ui.Screen.Shell && vm.isTerminalConnected) {
      when (event.keyCode) {
        android.view.KeyEvent.KEYCODE_VOLUME_UP -> { vm.adjustTerminalFontSize(1); return true }
        android.view.KeyEvent.KEYCODE_VOLUME_DOWN -> { vm.adjustTerminalFontSize(-1); return true }
      }
    }
    return super.dispatchKeyEvent(event)
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    installCrashRecorder()

    val prefs = getSharedPreferences(crashPrefsName, Context.MODE_PRIVATE)
    val previousCrash = prefs.getString(crashKey, null)
    val crashAge = System.currentTimeMillis() - prefs.getLong(crashTimeKey, 0L)
    if (!previousCrash.isNullOrBlank() && crashAge < crashTtlMs) {
      showCrashReport(previousCrash)
      return
    } else if (!previousCrash.isNullOrBlank()) {
      // Stale report — clear it silently and proceed normally
      prefs.edit().remove(crashKey).remove(crashTimeKey).apply()
    }

    try {
      enableEdgeToEdge()
      if (BuildConfig.DEBUG && intent?.getBooleanExtra(EXTRA_E2E_FORCE_STARTUP_CRASH, false) == true) {
        // Opt-in instrumentation hook: exercises the real startup recovery UI without shipping a
        // crash button or killing the instrumentation process that must verify the result.
        throw IllegalStateException(
          "Controlled E2E startup crash: password=hunter2 Authorization: Bearer e2e-token host=192.0.2.123 /home/omnitermlab/private",
        )
      }
      // Acquire ViewModel before setContent so handleIntent can set the correct initial
      // screen (e.g. Shell from a notification tap) before the first frame is rendered.
      if (appViewModel == null) {
        appViewModel = androidx.lifecycle.ViewModelProvider(
          this,
          androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.getInstance(application)
        )[AppViewModel::class.java]
        handleIntent(intent)
      }
      showAppContent()
    } catch (t: Throwable) {
      val report = com.jetsetslow.omniterm.data.CrashLog.redactSensitive(
        "${crashEnvironment()}\nThread: main\n${formatCrash(t)}",
      )
      prefs.edit().putString(crashKey, report).putLong(crashTimeKey, System.currentTimeMillis()).apply()
      runCatching { com.jetsetslow.omniterm.data.CrashLog.record(this, report) }
      showCrashReport(report)
    }
  }

  override fun onNewIntent(intent: android.content.Intent) {
    super.onNewIntent(intent)
    setIntent(intent) // Keep getIntent() in sync for composables that observe it
    // onStart normally evaluates the background timeout first. Keep the same security ordering for
    // launch modes where Android can deliver an intent to an already-created Activity directly.
    appViewModel?.relockIfNeeded()
    handleIntent(intent)
  }

  override fun onStart() {
    super.onStart()
    appViewModel?.relockIfNeeded()
  }

  override fun onResume() {
    super.onResume()
    // On screen: Android now gives the Wi-Fi's name it withholds from an app in the background.
    com.jetsetslow.omniterm.data.tunnel.CurrentWifi.refreshIfWithheld()
  }

  override fun onStop() {
    super.onStop()
    // Rotation/theme recreation must not count as leaving the app. A stop on the way out (Back
    // twice) closes App Lock's window; any other stop opens it (AppLockGrace), and a later screen
    // or process in that window takes it over.
    when (appLockLeaveOf(isFinishing, isChangingConfigurations)) {
      AppLockLeave.LEFT -> appViewModel?.noteAppBackgrounded()
      AppLockLeave.USER_EXIT -> AppLockGrace.noteUserExit(this)
      AppLockLeave.NONE -> Unit
    }
    // Clear focus from whatever text field is active before the activity stops. Backgrounding (e.g.
    // tapping a notification) tears down the IME text-input session; if a Compose text field is still
    // focused on resume it re-reports its position through the legacy cursor-anchor path against the
    // now-null session and crashes at draw time (LegacyCursorAnchorInfoController NPE). Dropping focus
    // app-wide here removes that stale session for ALL fields — terminal, editors, dialogs — at once.
    runCatching {
      currentFocus?.let { focused ->
        val imm = getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(focused.windowToken, 0)
        focused.clearFocus()
      }
    }
  }

  override fun onDestroy() {
    super.onDestroy()
    // A finishing destroy takes any bound system biometric prompt with it and its callback may
    // never fire; release the single-flight claim so the next launch can prompt again. Config
    // changes skip this — androidx restores the live prompt and its retained callback across them.
    if (isFinishing) {
      com.jetsetslow.omniterm.data.BiometricCryptoGate.onHostActivityFinished()
    }
    // Finishing for good is the user closing OmniTerm: Back twice, or a swipe out of Recents while
    // the process lives on (the keep-alive service). The next open asks for App Lock even inside
    // its window. A stop that came first, as Recents makes, had opened the window.
    if (appLockLeaveOf(isFinishing, isChangingConfigurations) == AppLockLeave.USER_EXIT) {
      AppLockGrace.noteUserExit(this)
    }
  }

  private fun handleIntent(intent: android.content.Intent?) {
    intent ?: return
    val requests = buildList {
      intent.getStringExtra(SessionService.EXTRA_SESSION_ID)
        ?.let { add(ExternalLaunchRequest.ResumeSession(it)) }

      when (intent.action) {
        "com.jetsetslow.omniterm.action.NEW_HOST" -> add(ExternalLaunchRequest.AddServer)
        "com.jetsetslow.omniterm.action.SFTP" -> add(ExternalLaunchRequest.OpenSftp)
        "com.jetsetslow.omniterm.action.NETWORK_TOOLS" -> add(ExternalLaunchRequest.OpenNetworkTools)
      }
      if (intent.data?.scheme == "omniterm" && intent.data?.host == "notification") {
        // An alert's "Run" action (NotificationLinks.runbook).
        intent.data?.pathSegments?.let(com.jetsetslow.omniterm.ui.NotificationLinks::parseRunbook)?.let { (ruleId, serverId) ->
          add(ExternalLaunchRequest.OpenRunbook(ruleId, serverId))
        }
        // A run another app or an AI assistant started (NotificationLinks.fleetRun).
        intent.data?.pathSegments?.let(com.jetsetslow.omniterm.ui.NotificationLinks::parseFleetRun)?.let { runKey ->
          add(ExternalLaunchRequest.OpenFleetRun(runKey))
        }
        when (intent.data?.lastPathSegment) {
          "transfers" -> add(ExternalLaunchRequest.OpenTransfers)
          "network" -> add(ExternalLaunchRequest.OpenNetworkTools)
          "fleet" -> add(ExternalLaunchRequest.OpenFleet)
          com.jetsetslow.omniterm.ui.NotificationLinks.FLEET_SCHEDULES -> add(ExternalLaunchRequest.OpenFleetSchedules)
          com.jetsetslow.omniterm.ui.NotificationLinks.ALERTS -> add(ExternalLaunchRequest.OpenAlerts)
          "infra" -> add(ExternalLaunchRequest.OpenInfra)
          "backup" -> add(ExternalLaunchRequest.OpenBackup)
        }
      }

      intent.getIntExtra("shortcut_server_id", 0)
        .takeIf { intent.hasExtra("shortcut_server_id") && it > 0 }
        ?.let { add(ExternalLaunchRequest.ConnectServer(it)) }

      val splitId1 = intent.getIntExtra("shortcut_split_server1_id", 0)
      val splitId2 = intent.getIntExtra("shortcut_split_server2_id", 0)
      if (
        intent.hasExtra("shortcut_split_server1_id") &&
        intent.hasExtra("shortcut_split_server2_id") &&
        splitId1 > 0 &&
        splitId2 > 0
      ) {
        add(ExternalLaunchRequest.OpenSplit(splitId1, splitId2))
      }

      intent.getIntExtra("shortcut_share_id", 0)
        .takeIf { intent.hasExtra("shortcut_share_id") && it > 0 }
        ?.let { add(ExternalLaunchRequest.OpenShare(it)) }

      // A link or share, usually passed on by IncomingActivity. This activity is exported, so it
      // applies the same rules again rather than trusting whoever started it.
      when (val incoming = Incoming.read(this@MainActivity, intent)) {
        null -> Unit
        is Incoming.Unusable -> android.widget.Toast.makeText(this@MainActivity, incoming.reason, android.widget.Toast.LENGTH_LONG).show()
        else -> add(ExternalLaunchRequest.FromApp(incoming))
      }
    }

    // Notification disconnect actions are handled by the non-exported SessionService. The exported
    // launcher Activity only honors resume/navigation intents. Consume every launch value before
    // dispatch: the Activity's Intent survives configuration changes, and leaving these extras in
    // place reconnects or reopens the target on every rotation.
    intent.removeExtra(SessionService.EXTRA_SESSION_ID)
    intent.removeExtra("shortcut_server_id")
    intent.removeExtra("shortcut_split_server1_id")
    intent.removeExtra("shortcut_split_server2_id")
    intent.removeExtra("shortcut_share_id")
    if (intent.data?.scheme == "omniterm" && intent.data?.host == "notification") {
      intent.data = null
    }
    if (intent.action?.startsWith("com.jetsetslow.omniterm.action.") == true) {
      intent.action = Intent.ACTION_MAIN
    }
    Incoming.consume(intent)

    val vm = appViewModel ?: return
    requests.forEach(vm::handleExternalLaunch)
  }

  private fun showAppContent() {
    setContent {
      val viewModel: AppViewModel = androidx.lifecycle.viewmodel.compose.viewModel(
          factory = androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.getInstance(application)
      )
      appViewModel = viewModel

      val keepOn = viewModel.isKeepScreenOnEnabled
      val window = this.window
      androidx.compose.runtime.LaunchedEffect(keepOn) {
        if (keepOn) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
          }
      }
      // Play in-app review nudge (no-op on the openSource flavor). Play decides whether the
      // sheet actually shows, so consuming the flag immediately is safe.
      val reviewDue = viewModel.reviewPromptDue
      androidx.compose.runtime.LaunchedEffect(reviewDue) {
        if (reviewDue) {
          viewModel.onReviewPromptLaunched()
          flavorRequestInAppReview(this@MainActivity)
        }
      }
      // Blocks screenshots and hides terminal/credential content from the task switcher.
      val flagSecure = viewModel.isFlagSecureEnabled
      androidx.compose.runtime.LaunchedEffect(flagSecure) {
        if (flagSecure) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
      }

      val isSysDark = androidx.compose.foundation.isSystemInDarkTheme()
      val isDark = viewModel.isDarkModeEnabled ?: isSysDark
      // The bars' icons follow the theme chosen here, not the phone's: a dark app theme on a light
      // phone otherwise drew dark icons on its dark bar, and a light one white icons on white.
      androidx.compose.runtime.DisposableEffect(isDark) {
        enableEdgeToEdge(
          statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { isDark },
          navigationBarStyle = SystemBarStyle.auto(NAVIGATION_BAR_LIGHT_SCRIM, NAVIGATION_BAR_DARK_SCRIM) { isDark },
        )
        onDispose { }
      }

      val textFontScale = when (viewModel.textScale) {
        "small" -> 0.8f
        "large" -> 1.1f
        else -> 0.92f
      }
      MyApplicationTheme(darkTheme = isDark, highContrast = viewModel.isAccessibilityEnabled, amoled = viewModel.isAmoledEnabled, fontScale = textFontScale) {
        Surface(modifier = Modifier.fillMaxSize()) {
          MainAppScreen(viewModel = viewModel)
        }
      }
    }
  }

  @android.annotation.SuppressLint("ApplySharedPref") // uncaught-exception state must be synchronous
  private fun installCrashRecorder() {
    if (!crashRecorderInstalled.compareAndSet(false, true)) return
    val appContext = applicationContext
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
      // Prepend version/build/device: release traces are obfuscated, and deobfuscating one needs
      // the mapping.txt from this exact build — so the version (= which mapping) must travel with
      // every report the user copies or shares.
      val report = com.jetsetslow.omniterm.data.CrashLog.redactSensitive(
        "${crashEnvironment()}\nThread: ${thread.name}\n${com.jetsetslow.omniterm.data.CrashLog.formatThrowable(throwable)}",
      )
      // The single key drives the on-launch crash screen; the history (About → Crash history) keeps
      // the last N so a non-startup crash like a draw NPE can still be reviewed and sent later.
      appContext.getSharedPreferences(crashPrefsName, Context.MODE_PRIVATE)
        .edit()
        .putString(crashKey, report)
        .putLong(crashTimeKey, System.currentTimeMillis())
        .commit()
      runCatching { com.jetsetslow.omniterm.data.CrashLog.record(appContext, report) }
      // A crash never leaves App Lock's window open for the next start.
      com.jetsetslow.omniterm.ui.AppLockGrace.forgetAfterCrash(appContext)
      previous?.uncaughtException(thread, throwable)
    }
  }

  private fun formatCrash(t: Throwable): String = com.jetsetslow.omniterm.data.CrashLog.formatThrowable(t)

  /**
   * Open a prefilled GitHub "new issue" form for [report]. Nothing is submitted automatically — the
   * user lands on GitHub's editor and can review/redact before posting. GitHub's URL form can't
   * carry file attachments, so the body keeps a short headline + environment and points the user at
   * "Share full report" (and Copy report) for the complete trace, which avoids silently dropping the
   * most useful lines. Falls back to copying the URL if no browser can handle the intent.
   */
  private fun openGitHubIssue(report: String) {
    val headline = report.lineSequence().firstOrNull { it.isNotBlank() }?.take(160).orEmpty()
    val body = buildString {
      append("**Describe what you were doing when this happened:**\n\n\n")
      append("---\n")
      append(crashEnvironment()).append("\n\n")
      append("Crash:\n```\n").append(headline).append("\n```\n\n")
      append("_Attach the full report: tap \"Share full report\" on the crash screen (or paste from \"Copy report\")._\n")
    }
    val uri = Uri.parse(issuesUrl).buildUpon()
      .appendQueryParameter("title", "Crash: ${headline.take(120)}")
      .appendQueryParameter("body", body)
      .build()
    val intent = Intent(Intent.ACTION_VIEW, uri)
    if (intent.resolveActivity(packageManager) != null) {
      startActivity(intent)
    } else {
      // No browser available — hand the user the link so they can still file it elsewhere.
      val clipboard = getSystemService(android.content.ClipboardManager::class.java)
      clipboard.setPrimaryClip(android.content.ClipData.newPlainText("OmniTerm issue link", uri.toString()))
      android.widget.Toast.makeText(this, this.getString(R.string.no_browser_found_issue_link_copied), android.widget.Toast.LENGTH_LONG).show()
    }
  }

  /**
   * Write the full [report] (plus environment) to a private cache file and open the Android share
   * sheet with it attached, so the complete trace can go to a GitHub issue, email, or Drive without
   * truncation. The user picks the destination — nothing is sent automatically. Exposed only through
   * the app's own FileProvider (see file_paths.xml).
   */
  private fun shareFullReport(report: String) {
    // `report` already begins with crashEnvironment() (see installCrashRecorder).
    runCatching { com.jetsetslow.omniterm.data.CrashLog.shareReport(this, report) }.onFailure { e ->
      android.widget.Toast.makeText(this, this.getString(R.string.couldn_t_share_the_report, e.message), android.widget.Toast.LENGTH_LONG).show()
    }
  }

  private fun showCrashReport(report: String) {
    val content = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(32, 32, 32, 32)
    }
    content.addView(TextView(this).apply {
      text = getString(R.string.crash_start_title)
      textSize = 20f
      setTypeface(typeface, android.graphics.Typeface.BOLD)
    })
    content.addView(TextView(this).apply {
      text = if (BuildConfig.DEBUG)
        "The crash report below was saved on this device. Clear it, then try opening the app again."
      else
        "A crash report was saved on this device. Clear it and try opening the app again. " +
          "To help fix this, tap Report on GitHub to open a prefilled issue (you can review and " +
          "edit it before posting), then Share full report to attach the complete log — or Copy " +
          "report to paste it yourself. Nothing is sent automatically."
      textSize = 14f
      setPadding(0, 16, 0, 16)
    })
    // Stack actions vertically so four buttons never overflow on a narrow screen.
    val buttonRow = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(0, 0, 0, 0)
    }
    buttonRow.addView(Button(this).apply {
      text = getString(R.string.crash_clear_retry)
      setOnClickListener {
        getSharedPreferences(crashPrefsName, Context.MODE_PRIVATE)
          .edit().remove(crashKey).remove(crashTimeKey).apply()
        intent?.removeExtra(EXTRA_E2E_FORCE_STARTUP_CRASH)
        recreate()
      }
    })
    buttonRow.addView(Button(this).apply {
      text = getString(R.string.crash_report_github)
      setOnClickListener { openGitHubIssue(report) }
    })
    buttonRow.addView(Button(this).apply {
      text = getString(R.string.crash_share_full)
      setOnClickListener { shareFullReport(report) }
    })
    buttonRow.addView(Button(this).apply {
      text = getString(R.string.crash_copy)
      setOnClickListener {
        val clipboard = getSystemService(android.content.ClipboardManager::class.java)
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("OmniTerm crash report", report))
        // Android 13+ shows its own copy confirmation; on older versions this is the only feedback.
        android.widget.Toast.makeText(this@MainActivity, this@MainActivity.getString(R.string.crash_report_copied_to_clipboard), android.widget.Toast.LENGTH_SHORT).show()
      }
    })
    content.addView(buttonRow)
    // Release builds show only the headline (exception type + message); the raw stack trace —
    // class names, line numbers, device paths — stays out of the UI but remains in the clipboard
    // export above so users can still send actionable reports.
    val visibleReport = if (BuildConfig.DEBUG) {
      report
    } else {
      // Keep the env + "Thread: …" prefix and the exception line(s); cut at the first stack frame.
      // (6 lines covers: 2 environment lines, the Thread line, and the exception/"Caused by" lines.)
      val headline = report.lines().takeWhile { !it.trimStart().startsWith("at ") }.take(6)
      val hiddenLines = (report.lines().size - headline.size).coerceAtLeast(0)
      headline.joinToString("\n") +
        "\n\n($hiddenLines more lines hidden — tap Copy report for the full trace)"
    }
    content.addView(TextView(this).apply {
      text = visibleReport
      textSize = 12f
      setTextIsSelectable(true)
      setPadding(0, 24, 0, 0)
    })
    setContentView(ScrollView(this).apply { addView(content) })
  }

}
