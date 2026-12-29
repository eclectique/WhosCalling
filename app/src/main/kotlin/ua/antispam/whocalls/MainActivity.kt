package ua.antispam.whocalls

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * Home screen: status, a number search, entries to history / statistics / scan / diagnostics / demo, the setup checklist
 * while something is missing, and the settings categories. Each category opens this activity again on its own [Page].
 */
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newSingleThreadExecutor()

    /** Number lookups have their own thread: a search must not wait until an update has been downloaded. */
    private val lookups = Executors.newSingleThreadExecutor()
    private var checkToken = 0
    private lateinit var appliedLanguage: String
    private lateinit var appliedTheme: String

    /** Which screen this is: the home screen, or one settings category opened from it. */
    private val page: Page by lazy {
        intent?.getStringExtra(EXTRA_PAGE)?.let { name -> Page.entries.firstOrNull { it.name == name } } ?: Page.HOME
    }
    private lateinit var hero: View
    private var setupTitle: View? = null
    private val categorySummaries = HashMap<Page, TextView>()
    private var missingAccess = 0
    private lateinit var heroPillDot: View
    private lateinit var heroPillText: TextView
    private lateinit var heroStatusLine: TextView
    private lateinit var historyCount: TextView
    private lateinit var setupBox: LinearLayout
    private lateinit var blockRoleNote: LinearLayout
    private lateinit var blockContactsNote: TextView
    private lateinit var ignoreContactsNote: LinearLayout
    private lateinit var pauseStatus: TextView
    private lateinit var pauseButton: TextView
    private var pauseShown = false
    private lateinit var updateBanner: LinearLayout
    private lateinit var updateBannerTitle: TextView
    private lateinit var updateBannerStatus: TextView
    private lateinit var updateStatus: TextView
    private lateinit var updateNotes: TextView
    private lateinit var updateCheckButton: TextView
    private lateinit var updateInstallButton: TextView
    private var updateBusy = false
    private lateinit var previewBackdrop: FrameLayout
    private var previewCard: ResultCardView? = null
    private lateinit var input: EditText
    private lateinit var resultHolder: LinearLayout
    private lateinit var manualActions: LinearLayout
    private var manualNumber: String? = null
    private var card: ResultCardView? = null
    private var proxy: ProxySection? = null // App page only

    override fun attachBaseContext(newBase: Context) {
        appliedLanguage = AppPrefs.language(newBase)
        appliedTheme = AppPrefs.themeMode(newBase)
        super.attachBaseContext(AppConfig.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Every section is built on every page, so the refresh functions always have their views; a page shows only its own.
        hero = buildHero()
        val banner = buildUpdateBanner()
        setupBox = section()
        val notifications = buildNotificationSection()
        val appearance = buildAppearanceSection()
        val blocklist = buildBlockSection()
        val automatic = buildAutoSection()
        val exceptions = buildIgnoreSection()
        val language = buildAppSection()
        val backup = buildBackupSection()
        val updates = buildUpdateSection()
        val manual = buildManualSection()

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun titled(icon: Int, title: Int, content: View, first: Boolean = false) {
            root.addView(sectionTitle(icon, title), lp(top = if (first) 20 else 28))
            root.addView(content, lp(top = 10))
        }
        when (page) {
            Page.HOME -> {
                root.addView(hero)
                root.addView(banner, lp(top = 14))
                root.addView(manual, lp(top = 14))
                root.addView(resultHolder, lp(top = 0))
                root.addView(tileRow(
                    tile(R.drawable.ic_history, R.string.history_title, R.string.tile_history_desc, HistoryActivity::class.java, withCount = true),
                    tile(R.drawable.ic_shield, R.string.stats_title, R.string.tile_stats_short, StatsActivity::class.java, withCount = false),
                ), lp(top = 12))
                root.addView(tileRow(
                    tile(R.drawable.ic_call_missed, R.string.scan_title, R.string.tile_scan_short, ScanActivity::class.java, withCount = false),
                    tile(R.drawable.ic_check_circle, R.string.diag_title, R.string.tile_diag_short, DiagnosticsActivity::class.java, withCount = false),
                ), lp(top = 12))
                root.addView(wideTile(R.drawable.ic_play, R.string.demo_title, R.string.tile_demo_desc, DemoActivity::class.java), lp(top = 12))
                // Until the app can work, the checklist stays right here; afterwards it lives under "Access and permissions".
                setupTitle = sectionTitle(R.drawable.ic_layers, R.string.setup_title)
                root.addView(setupTitle, lp(top = 28))
                root.addView(setupBox, lp(top = 10))
                root.addView(sectionTitle(R.drawable.ic_tune, R.string.settings_title), lp(top = 28))
                root.addView(buildCategories(), lp(top = 10))
                root.addView(label(getString(R.string.privacy_note), 12f, R.color.text_secondary), lp(top = 24))
            }
            Page.BLOCKING -> {
                root.addView(topBar(page.title), MATCH_PARENT, WRAP_CONTENT)
                titled(R.drawable.ic_block, R.string.block_title, blocklist, first = true)
                titled(R.drawable.ic_shield, R.string.auto_title, automatic)
                titled(R.drawable.ic_filter, R.string.ignore_title, exceptions)
            }
            Page.CARD -> {
                root.addView(topBar(page.title), MATCH_PARENT, WRAP_CONTENT)
                root.addView(appearance, lp(top = 20))
            }
            Page.NOTIFICATIONS -> {
                root.addView(topBar(page.title), MATCH_PARENT, WRAP_CONTENT)
                root.addView(notifications, lp(top = 20))
            }
            Page.ACCESS -> {
                root.addView(topBar(page.title), MATCH_PARENT, WRAP_CONTENT)
                root.addView(setupBox, lp(top = 20))
            }
            Page.APP -> {
                root.addView(topBar(page.title), MATCH_PARENT, WRAP_CONTENT)
                titled(R.drawable.ic_palette, R.string.settings_app_title, language, first = true)
                titled(R.drawable.ic_download, R.string.update_title, updates)
                titled(R.drawable.ic_proxy, R.string.proxy_title, ProxySection(this, savedInstanceState).also { proxy = it }.view)
                titled(R.drawable.ic_backup, R.string.backup_title, backup)
            }
        }

        setContentView(scrollScreen(root))
        if (page == Page.HOME) {
            MaintenanceScheduler.sync(this)
            ProxyScheduler.sync(this)
            showWhatsNewIfAny()
        }
    }

    override fun onResume() {
        super.onResume()
        if (appliedLanguage != AppPrefs.language(this) || appliedTheme != AppPrefs.themeMode(this)) {
            recreate()
            return
        }
        refreshSetup()
        refreshPause()
        refreshHistoryCount()
        refreshUpdate()
        refreshCategories()
        refreshManualActions()
        if (page == Page.HOME) maybeAutoCheckForUpdates()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode == RESULT_OK && uri != null) {
            when (requestCode) {
                REQ_EXPORT -> exportSettingsTo(uri)
                REQ_IMPORT -> importSettingsFrom(uri)
                REQ_EXPORT_CSV -> exportBlocklistTo(uri)
                REQ_IMPORT_CSV -> importBlocklistFrom(uri)
            }
        }
        refreshSetup()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        proxy?.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        pool.shutdown() // Finish pending file operations and installs, then release the worker.
        lookups.shutdown()
        proxy?.destroy()
        super.onDestroy()
    }

    private fun postToScreen(action: () -> Unit) {
        main.post { if (!isFinishing && !isDestroyed) action() }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshSetup()
    }

    // ---- header and entry tiles ------------------------------------------------------------

    /** Gradient card with the app mark, a tagline and the live "all set / setup needed" status. */
    private fun buildHero(): View {
        val hero = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(color(R.color.hero_start), color(R.color.hero_mid), color(R.color.hero_end)),
            ).apply { cornerRadius = dpF(28f) }
            setPadding(dp(20), dp(20), dp(20), dp(18))
        }
        // Faint oversized shield as a watermark on the right.
        hero.addView(
            ImageView(this).apply {
                setImageResource(R.drawable.ic_shield)
                setColorFilter(Color.WHITE)
                alpha = 0.08f
            },
            FrameLayout.LayoutParams(dp(150), dp(150), Gravity.END or Gravity.CENTER_VERTICAL),
        )

        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(
            ImageView(this).apply {
                setImageResource(R.drawable.ic_logo)
                background = roundedRect(withAlpha(Color.WHITE, 0x2E), dpF(16f))
                setPadding(dp(10), dp(10), dp(10), dp(10))
            },
            LinearLayout.LayoutParams(dp(52), dp(52)),
        )
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(Color.WHITE)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 26f)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
        })
        titles.addView(
            TextView(this).apply {
                text = getString(R.string.hero_tagline)
                setTextColor(withAlpha(Color.WHITE, 0xCC))
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13.5f)
            },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(2) },
        )
        top.addView(titles, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginStart = dp(14)
            marginEnd = dp(56)
        })
        column.addView(top)

        val pillRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedRect(withAlpha(Color.WHITE, 0x29), dpF(20f))
            setPadding(dp(12), dp(7), dp(14), dp(7))
        }
        heroPillDot = View(this)
        pill.addView(heroPillDot, LinearLayout.LayoutParams(dp(9), dp(9)).apply { marginEnd = dp(8) })
        heroPillText = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
        }
        pill.addView(heroPillText)
        pillRow.addView(pill)
        pillRow.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))
        pillRow.addView(TextView(this).apply {
            text = getString(R.string.version_format, versionName())
            setTextColor(withAlpha(Color.WHITE, 0x99))
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
        })
        column.addView(pillRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(20) })

        heroStatusLine = TextView(this).apply {
            setTextColor(withAlpha(Color.WHITE, 0xD9))
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
        }
        column.addView(heroStatusLine, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        hero.addView(column, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        return hero
    }

    private fun tile(iconRes: Int, title: Int, description: Int, target: Class<*>, withCount: Boolean): LinearLayout {
        val tile = section().apply {
            background = pressable(roundedRect(color(R.color.surface), dpF(20f), color(R.color.stroke), dp(1)))
            setOnClickListener { startActivity(Intent(this@MainActivity, target)) }
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(iconChip(iconRes, color(R.color.primary), color(R.color.primary_soft)))
        top.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))
        if (withCount) {
            historyCount = label("", 13f, R.color.on_primary, bold = true).apply {
                background = roundedRect(color(R.color.primary), dpF(12f))
                setPadding(dp(10), dp(3), dp(10), dp(3))
                visibility = View.GONE
            }
            top.addView(historyCount)
        }
        tile.addView(top, MATCH_PARENT, WRAP_CONTENT)
        tile.addView(label(getString(title), 16f, R.color.text_primary, bold = true), lp(top = 14))
        tile.addView(label(getString(description), 12.5f, R.color.text_secondary), lp(top = 2))
        return tile
    }

    /** Full-width entry: icon on the left, title and description beside it. */
    private fun wideTile(iconRes: Int, title: Int, description: Int, target: Class<*>): LinearLayout {
        val tile = section().apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pressable(roundedRect(color(R.color.surface), dpF(20f), color(R.color.stroke), dp(1)))
            setOnClickListener { startActivity(Intent(this@MainActivity, target)) }
        }
        tile.addView(iconChip(iconRes, color(R.color.primary), color(R.color.primary_soft)))
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(label(getString(title), 16f, R.color.text_primary, bold = true))
        texts.addView(label(getString(description), 12.5f, R.color.text_secondary), lp(top = 2))
        tile.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(14) })
        return tile
    }

    private fun tileRow(left: View, right: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(left, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginEnd = dp(6) })
        addView(right, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginStart = dp(6) })
    }

    // ---- settings categories ---------------------------------------------------------------

    /** One row per settings category: icon, title, a short summary of what is set, and a chevron. */
    private fun buildCategories(): LinearLayout {
        val box = section().apply { setPadding(dp(16), dp(4), dp(16), dp(4)) }
        Page.entries.filter { it != Page.HOME }.forEachIndexed { i, category ->
            if (i > 0) box.addView(divider(startMarginDp = 54))
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(12), 0, dp(12))
                background = pressable(roundedRect(Color.TRANSPARENT, dpF(12f)))
                setOnClickListener { startActivity(pageIntent(this@MainActivity, category)) }
            }
            row.addView(iconChip(category.icon, color(R.color.primary), color(R.color.primary_soft)))
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(label(getString(category.title), 15.5f, R.color.text_primary, bold = true))
            val summary = label("", 12.5f, R.color.text_secondary)
            categorySummaries[category] = summary
            texts.addView(summary, lp(top = 2))
            row.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(14) })
            row.addView(
                ImageView(this).apply {
                    setImageResource(R.drawable.ic_chevron_right)
                    setColorFilter(color(R.color.text_secondary))
                },
                LinearLayout.LayoutParams(dp(20), dp(20)),
            )
            box.addView(row, MATCH_PARENT, WRAP_CONTENT)
        }
        return box
    }

    /** The summaries under the category rows (home screen only). */
    private fun refreshCategories() {
        if (categorySummaries.isEmpty()) return
        val rules = listOf(AppPrefs.autoBlockDangerous(this), AppPrefs.blockUnknown(this)).count { it }
        categorySummaries[Page.BLOCKING]?.text = getString(
            R.string.cat_blocking_summary, AppPrefs.blockedNumbers(this).size, AppPrefs.blockedPrefixes(this).size, rules,
        )
        categorySummaries[Page.CARD]?.text = getString(R.string.cat_card_desc)
        categorySummaries[Page.NOTIFICATIONS]?.text = getString(R.string.cat_notif_desc)
        categorySummaries[Page.ACCESS]?.apply {
            text = if (missingAccess == 0) getString(R.string.cat_access_ok) else getString(R.string.cat_access_missing, missingAccess)
            setTextColor(color(if (missingAccess == 0) R.color.ok else R.color.warn))
        }
        categorySummaries[Page.APP]?.text = getString(R.string.cat_app_desc)
    }

    private fun refreshHistoryCount() {
        if (!::historyCount.isInitialized) return // a category page has no history tile
        val count = HistoryStore.list(this).size
        historyCount.text = java.text.NumberFormat.getIntegerInstance(resources.configuration.locales[0]).format(count)
        historyCount.visibility = if (count > 0) View.VISIBLE else View.GONE
    }

    // ---- setup checklist -------------------------------------------------------------------

    private fun refreshSetup() {
        val overlayOk = Settings.canDrawOverlays(this)
        val phoneOk = granted(Manifest.permission.READ_PHONE_STATE) && granted(Manifest.permission.READ_CALL_LOG)
        val roleOk = roleHeld()
        val contactsOk = granted(Manifest.permission.READ_CONTACTS)
        val notificationsOk = MissedCallNotifier.areEnabled(this)
        val batteryOk = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

        blockRoleNote.visibility = if (roleOk) View.GONE else View.VISIBLE
        blockContactsNote.visibility = if (automaticRulesOn() && !contactsOk) View.VISIBLE else View.GONE
        ignoreContactsNote.visibility = if (AppPrefs.ignoreContacts(this) && !contactsOk) View.VISIBLE else View.GONE
        val ready = overlayOk && (phoneOk || roleOk)
        heroPillDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (ready) 0xFF4ADE80.toInt() else 0xFFFBBF24.toInt())
        }
        heroPillText.text = getString(if (ready) R.string.status_ready_short else R.string.status_not_ready_short)
        heroStatusLine.text = getString(if (ready) R.string.status_ready else R.string.status_not_ready)

        if (page == Page.HOME) {
            setupTitle?.visibility = if (ready) View.GONE else View.VISIBLE
            setupBox.visibility = if (ready) View.GONE else View.VISIBLE
        }
        missingAccess = listOf(overlayOk, phoneOk, roleOk, contactsOk, notificationsOk, batteryOk).count { !it }
        refreshCategories()

        setupBox.removeAllViews()
        addRow(R.drawable.ic_layers, R.string.setup_overlay_title, R.string.setup_overlay_desc, overlayOk, R.string.action_allow) {
            openOrSay(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")), appDetails())
        }
        addRow(R.drawable.ic_phone, R.string.setup_phone_title, R.string.setup_phone_desc, phoneOk, R.string.action_allow) {
            askPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG), "asked_phone")
        }
        addRow(R.drawable.ic_shield, R.string.setup_role_title, R.string.setup_role_desc, roleOk, R.string.action_assign) { requestCallerIdRole() }
        addRow(R.drawable.ic_person, R.string.setup_contacts_title, R.string.setup_contacts_desc, contactsOk, R.string.action_allow) {
            askPermissions(arrayOf(Manifest.permission.READ_CONTACTS), "asked_contacts")
        }
        addRow(R.drawable.ic_bell, R.string.setup_notif_title, R.string.setup_notif_desc, notificationsOk, R.string.action_allow) { askNotifications() }
        addRow(R.drawable.ic_battery, R.string.setup_battery_title, R.string.setup_battery_desc, batteryOk, R.string.action_configure, last = true) {
            openOrSay(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), appDetails())
        }
    }

    /** Icon chip, title and description, a status mark at the right and (until it is done) a pill button underneath. */
    private fun addRow(icon: Int, title: Int, description: Int, ok: Boolean, action: Int, last: Boolean = false, onClick: () -> Unit) {
        val tone = color(if (ok) R.color.ok else R.color.warn)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, dp(12))
        }
        row.addView(iconChip(icon, tone, withAlpha(tone, 0x26)))
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(label(getString(title), 15.5f, R.color.text_primary, bold = true))
        texts.addView(label(getString(description), 12.5f, R.color.text_secondary), lp(top = 2))
        if (!ok) {
            texts.addView(
                button(getString(action), filled = true) { onClick() }.apply { setPadding(dp(16), dp(9), dp(16), dp(9)) },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(10) },
            )
        }
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginStart = dp(12)
            marginEnd = dp(8)
        })
        row.addView(
            ImageView(this).apply {
                setImageResource(if (ok) R.drawable.ic_check_circle else R.drawable.ic_alert_circle)
                setColorFilter(tone)
                contentDescription = getString(if (ok) R.string.row_done else R.string.row_needs_action)
            },
            LinearLayout.LayoutParams(dp(22), dp(22)).apply { topMargin = dp(9) },
        )
        setupBox.addView(row, MATCH_PARENT, WRAP_CONTENT)
        if (!last) setupBox.addView(divider(startMarginDp = 52))
    }

    /** The system page of this app: every permission can be reached from it. */
    private fun appDetails() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))

    private fun roleHeld(): Boolean {
        val roles = getSystemService(RoleManager::class.java)
        return roles.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) && roles.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
    }

    private fun requestCallerIdRole() {
        val roles = getSystemService(RoleManager::class.java)
        if (!roles.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING)) {
            toast(R.string.toast_role_unavailable)
            return
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING), REQ_ROLE)
        } catch (_: ActivityNotFoundException) {
            toast(R.string.toast_role_unavailable)
        }
    }

    private fun askPermissions(permissions: Array<String>, askedKey: String) {
        val prefs = getSharedPreferences("setup", Context.MODE_PRIVATE)
        val missing = permissions.filter { !granted(it) }
        val permanentlyDenied = prefs.getBoolean(askedKey, false) && missing.none { shouldShowRequestPermissionRationale(it) }
        if (permanentlyDenied) {
            openOrSay(appDetails())
            toast(R.string.toast_open_permissions)
        } else {
            prefs.edit().putBoolean(askedKey, true).apply()
            requestPermissions(missing.toTypedArray(), REQ_PERMS)
        }
    }

    /** Android 13+ asks once in a dialog; after that (and below Android 13) the app's notification settings open. */
    private fun askNotifications() {
        val prefs = getSharedPreferences("setup", Context.MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS) && !prefs.getBoolean("asked_notifications", false)) {
            prefs.edit().putBoolean("asked_notifications", true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_PERMS)
        } else {
            openOrSay(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName), appDetails())
        }
    }

    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    // ---- notifications ---------------------------------------------------------------------

    private fun buildNotificationSection(): LinearLayout {
        val box = section()
        box.addView(
            switchRow(R.string.notif_switch_title, R.string.notif_switch_desc, AppPrefs.missedNotifications(this)) {
                AppPrefs.setMissedNotifications(this, it)
            },
        )
        box.addView(
            switchRow(R.string.notif_blocked_switch_title, R.string.notif_blocked_switch_desc, AppPrefs.blockedNotifications(this)) {
                AppPrefs.setBlockedNotifications(this, it)
            },
            lp(top = 14),
        )
        return box
    }

    // ---- popup appearance ------------------------------------------------------------------

    private fun buildAppearanceSection(): LinearLayout {
        val box = section()

        box.addView(label(getString(R.string.preview_caption), 12.5f, R.color.text_secondary))
        previewBackdrop = callScreenBackdrop(170)
        rebuildPreview(expanded = !AppPrefs.compactWhileInUse(this))
        box.addView(previewBackdrop, lp(top = 10))

        box.addView(
            sliderRow(R.string.opacity_label, AppPrefs.MIN_OPACITY, AppPrefs.MAX_OPACITY, AppPrefs.opacityPercent(this)) {
                AppPrefs.setOpacityPercent(this, it)
                previewCard?.setBackgroundOpacity(it)
                CallMonitor.refreshAppearance(this)
            },
            lp(top = 18),
        )
        box.addView(label(getString(R.string.opacity_hint), 12f, R.color.text_secondary), lp(top = 2))

        box.addView(
            sliderRow(R.string.text_size_label, AppPrefs.MIN_TEXT_SCALE, AppPrefs.MAX_TEXT_SCALE, AppPrefs.textScalePercent(this)) {
                AppPrefs.setTextScalePercent(this, it)
                rebuildPreview()
            },
            lp(top = 16),
        )
        box.addView(
            sliderRow(R.string.comments_limit_label, AppPrefs.MIN_COMMENTS, AppPrefs.MAX_COMMENTS, AppPrefs.commentsLimit(this)) {
                AppPrefs.setCommentsLimit(this, it)
                rebuildPreview()
            },
            lp(top = 16),
        )
        box.addView(
            sliderRow(R.string.position_label, AppPrefs.MIN_POSITION, AppPrefs.MAX_POSITION, AppPrefs.positionPercent(this)) {
                AppPrefs.setPositionPercent(this, it)
                CallMonitor.refreshAppearance(this)
            },
            lp(top = 16),
        )
        box.addView(label(getString(R.string.position_hint), 12f, R.color.text_secondary), lp(top = 2))

        box.addView(divider(topMarginDp = 18))
        box.addView(
            switchRow(R.string.compact_title, R.string.compact_desc, AppPrefs.compactWhileInUse(this)) {
                AppPrefs.setCompactWhileInUse(this, it)
                rebuildPreview(expanded = !it)
            },
            lp(top = 16),
        )
        box.addView(centeredTitle(getString(R.string.compact_style_title)), lp(top = 16))
        box.addView(
            segmentedRow(
                listOf(
                    AppPrefs.COMPACT_LINE to getString(R.string.compact_style_line),
                    AppPrefs.COMPACT_STRIP to getString(R.string.compact_style_strip),
                ),
                AppPrefs.compactStyle(this),
            ) {
                AppPrefs.setCompactStyle(this, it)
                rebuildPreview(expanded = false)
            },
            lp(top = 10),
        )
        return box
    }

    /** Re-creates the sample card with the current settings; keeps its folded / unfolded state unless told otherwise. */
    private fun rebuildPreview(expanded: Boolean = previewCard?.isExpanded ?: true) {
        previewCard?.let { previewBackdrop.removeView(it) }
        val sample = ResultCardView(this, dp(200), onClose = null, onRetry = {}, onOpenSite = {}, style = CardStyle.fromPrefs(this)).apply {
            setBackgroundOpacity(AppPrefs.opacityPercent(this@MainActivity))
            setExpanded(expanded)
            render(CardState.Done(DemoData.SAMPLE_NUMBER, LookupOutcome.Found(DemoData.sampleInfo(this@MainActivity))))
        }
        previewCard = sample
        previewBackdrop.addView(sample, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
    }

    /** Label with the current value ("Text size: 100 %") above a slider. */
    private fun sliderRow(labelRes: Int, min: Int, max: Int, value: Int, onChange: (Int) -> Unit): LinearLayout {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val labelView = label(getString(labelRes, value), 14.5f, R.color.text_primary, bold = true)
        box.addView(labelView)
        val accent = ColorStateList.valueOf(color(R.color.primary))
        box.addView(
            SeekBar(this).apply {
                this.min = min
                this.max = max
                progress = value
                progressTintList = accent
                thumbTintList = accent
                progressBackgroundTintList = ColorStateList.valueOf(withAlpha(color(R.color.text_secondary), 0x55))
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                        labelView.text = getString(labelRes, progress)
                        onChange(progress)
                    }

                    override fun onStartTrackingTouch(bar: SeekBar) = Unit
                    override fun onStopTrackingTouch(bar: SeekBar) = Unit
                })
            },
            lp(top = 6),
        )
        return box
    }

    /** Title and description on the left, a switch on the right. */
    private fun switchRow(title: Int, description: Int, checked: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(label(getString(title), 15.5f, R.color.text_primary, bold = true))
        texts.addView(label(getString(description), 12.5f, R.color.text_secondary), lp(top = 2))
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(14) })
        row.addView(styledSwitch(checked, getString(title), onChange))
        return row
    }

    // ---- language and theme ----------------------------------------------------------------

    private fun buildAppSection(): LinearLayout {
        val box = section()
        box.addView(centeredTitle(getString(R.string.language_title)))
        box.addView(
            segmentedRow(
                listOf(
                    AppPrefs.LANG_SYSTEM to getString(R.string.lang_system),
                    AppPrefs.LANG_UK to "Українська",
                    AppPrefs.LANG_EN to "English",
                ),
                AppPrefs.language(this),
            ) {
                AppPrefs.setLanguage(this, it)
                if (Build.VERSION.SDK_INT < 33) recreate()
            },
            lp(top = 10),
        )
        box.addView(centeredTitle(getString(R.string.theme_title)), lp(top = 20))
        box.addView(
            segmentedRow(
                listOf(
                    AppPrefs.THEME_SYSTEM to getString(R.string.theme_system),
                    AppPrefs.THEME_LIGHT to getString(R.string.theme_light),
                    AppPrefs.THEME_DARK to getString(R.string.theme_dark),
                ),
                AppPrefs.themeMode(this),
            ) {
                AppPrefs.setThemeMode(this, it)
                recreate()
            },
            lp(top = 10),
        )
        return box
    }

    // ---- exceptions and blocklist ----------------------------------------------------------

    private fun buildIgnoreSection(): LinearLayout {
        val box = section()
        box.addView(
            switchRow(R.string.ignore_contacts_title, R.string.ignore_contacts_desc, AppPrefs.ignoreContacts(this)) {
                AppPrefs.setIgnoreContacts(this, it)
                if (it && !granted(Manifest.permission.READ_CONTACTS)) {
                    askPermissions(arrayOf(Manifest.permission.READ_CONTACTS), "asked_contacts")
                }
                refreshSetup()
            },
        )
        ignoreContactsNote = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(getString(R.string.ignore_contacts_need_permission), 12.5f, R.color.warn), lp(top = 10))
            addView(button(getString(R.string.action_allow), filled = true) {
                askPermissions(arrayOf(Manifest.permission.READ_CONTACTS), "asked_contacts")
            }, lp(top = 10))
        }
        box.addView(ignoreContactsNote)
        box.addView(divider(topMarginDp = 16))
        box.addView(
            numbersEditor(
                R.string.ignore_numbers_title, R.string.ignore_numbers_desc, R.string.ignore_hint,
                items = { AppPrefs.ignoredNumbers(this) },
                add = { AppPrefs.addIgnoredNumber(this, it) },
                remove = { AppPrefs.removeIgnoredNumber(this, it) },
            ),
            lp(top = 16),
        )
        return box
    }

    /** The user's own blocklist: calls from these numbers are rejected by the call-screening service. */
    private fun buildBlockSection(): LinearLayout {
        val box = section()
        box.addView(
            numbersEditor(
                R.string.block_numbers_title, R.string.block_numbers_desc, R.string.block_hint,
                items = { AppPrefs.blockedNumbers(this) },
                add = { AppPrefs.addBlockedNumber(this, it) },
                remove = { AppPrefs.removeBlockedNumber(this, it) },
            ),
        )
        // The blocklist as a CSV file: keep it, edit it in a spreadsheet, move it to another phone.
        val csvButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        csvButtons.addView(
            iconButton(R.drawable.ic_upload, getString(R.string.csv_export), filled = false) { chooseCsvExportFile() },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6) },
        )
        csvButtons.addView(
            iconButton(R.drawable.ic_download, getString(R.string.csv_import), filled = false, outlined = true) { chooseCsvImportFile() },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) },
        )
        box.addView(csvButtons, lp(top = 14))

        blockRoleNote = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(divider(topMarginDp = 16))
            addView(label(getString(R.string.block_role_missing), 12.5f, R.color.warn), lp(top = 14))
            addView(
                button(getString(R.string.action_assign), filled = true) { requestCallerIdRole() }
                    .apply { setPadding(dp(16), dp(9), dp(16), dp(9)) },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(10) },
            )
        }
        box.addView(blockRoleNote)
        return box
    }

    // ---- automatic blocking ----------------------------------------------------------------

    /** Asks for the Contacts permission the first time an automatic rule is switched on (they all need it to spare contacts). */
    private fun needContactsFor(on: Boolean) {
        if (on && !granted(Manifest.permission.READ_CONTACTS)) {
            toast(R.string.toast_block_unknown_need_contacts)
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), REQ_PERMS)
        }
        refreshSetup()
    }

    private fun timeText(minuteOfDay: Int) = String.format(java.util.Locale.ROOT, "%02d:%02d", minuteOfDay / 60, minuteOfDay % 60)

    /**
     * Rules that turn calls away without the user touching anything: the quick pause, "only contacts and exceptions"
     * (optionally only at night, with numbers I called lately let through), blocked country codes and the rating rule.
     * Contacts and exceptions are never hit by these; the own blocklist is not paused.
     */
    private fun buildAutoSection(): LinearLayout {
        val box = section()

        // Pause: one tap switches every automatic rule off for an hour.
        box.addView(label(getString(R.string.auto_pause_title), 15.5f, R.color.text_primary, bold = true))
        box.addView(label(getString(R.string.auto_pause_desc), 12.5f, R.color.text_secondary), lp(top = 2))
        pauseStatus = label("", 13.5f, R.color.text_primary, bold = true)
        box.addView(pauseStatus, lp(top = 10))
        pauseButton = button("", filled = false) {
            Protection.setPaused(this, !pauseShown) // what the button says, even if the pause has run out meanwhile
            refreshPause()
        }
        box.addView(pauseButton, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        refreshPause()

        // Allow-list mode.
        box.addView(divider(topMarginDp = 18))
        val unknownAction = actionRow(CallPolicy.Verdict.NOT_IN_CONTACTS, AppPrefs.blockUnknown(this))
        val hiddenAction = actionRow(CallPolicy.Verdict.HIDDEN_NUMBER, AppPrefs.blockHidden(this))
        box.addView(
            switchRow(R.string.block_unknown_title, R.string.block_unknown_desc, AppPrefs.blockUnknown(this)) { on ->
                AppPrefs.setBlockUnknown(this, on)
                unknownAction.visibility = if (on) View.VISIBLE else View.GONE
                needContactsFor(on)
            },
            lp(top = 16),
        )
        box.addView(unknownAction, lp(top = 8))
        box.addView(
            switchRow(R.string.block_hidden_title, R.string.block_hidden_desc, AppPrefs.blockHidden(this)) {
                AppPrefs.setBlockHidden(this, it)
                hiddenAction.visibility = if (it) View.VISIBLE else View.GONE
            },
            lp(top = 14),
        )
        box.addView(hiddenAction, lp(top = 8))
        box.addView(
            switchRow(R.string.recent_outgoing_title, R.string.recent_outgoing_desc, AppPrefs.allowRecentOutgoing(this)) {
                AppPrefs.setAllowRecentOutgoing(this, it)
            },
            lp(top = 14),
        )
        // Schedule: the mode applies only between two times (default 22:00 - 08:00).
        val scheduleTimes = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        fun timeButton(prefix: Int, current: () -> Int, save: (Int) -> Unit): TextView {
            lateinit var view: TextView
            view = button("", filled = false) {
                android.app.TimePickerDialog(this, { _, h, m ->
                    save(h * 60 + m)
                    view.text = getString(prefix, timeText(current()))
                }, current() / 60, current() % 60, true).show()
            }
            view.text = getString(prefix, timeText(current()))
            return view
        }
        scheduleTimes.addView(
            timeButton(R.string.schedule_from, { AppPrefs.scheduleStart(this) }) { AppPrefs.setSchedule(this, it, AppPrefs.scheduleEnd(this)) },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6) },
        )
        scheduleTimes.addView(
            timeButton(R.string.schedule_to, { AppPrefs.scheduleEnd(this) }) { AppPrefs.setSchedule(this, AppPrefs.scheduleStart(this), it) },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) },
        )
        scheduleTimes.visibility = if (AppPrefs.blockUnknownScheduled(this)) View.VISIBLE else View.GONE
        box.addView(
            switchRow(R.string.schedule_title, R.string.schedule_desc, AppPrefs.blockUnknownScheduled(this)) { on ->
                AppPrefs.setBlockUnknownScheduled(this, on)
                scheduleTimes.visibility = if (on) View.VISIBLE else View.GONE
            },
            lp(top = 14),
        )
        box.addView(scheduleTimes, lp(top = 10))

        // Rating rule.
        box.addView(divider(topMarginDp = 18))
        val ratingAction = actionRow(CallPolicy.Verdict.DANGEROUS_RATING, AppPrefs.autoBlockDangerous(this))
        box.addView(
            switchRow(R.string.auto_rating_title, R.string.auto_rating_desc, AppPrefs.autoBlockDangerous(this)) { on ->
                AppPrefs.setAutoBlockDangerous(this, on)
                ratingAction.visibility = if (on) View.VISIBLE else View.GONE
                needContactsFor(on)
            },
            lp(top = 16),
        )
        box.addView(ratingAction, lp(top = 8))
        box.addView(
            sliderRow(R.string.auto_rating_threshold, AppPrefs.MIN_AUTO_BLOCK_THRESHOLD, AppPrefs.MAX_AUTO_BLOCK_THRESHOLD, AppPrefs.autoBlockThreshold(this)) {
                AppPrefs.setAutoBlockThreshold(this, it)
            },
            lp(top = 14),
        )


        // Country codes / prefixes.
        box.addView(divider(topMarginDp = 18))
        box.addView(
            numbersEditor(
                R.string.prefix_title, R.string.prefix_desc, R.string.prefix_hint,
                items = { AppPrefs.blockedPrefixes(this) },
                add = { raw ->
                    AppPrefs.addBlockedPrefix(this, raw).also { if (it) needContactsFor(true) }
                },
                remove = { AppPrefs.removeBlockedPrefix(this, it) },
                parse = { AppPrefs.normalizePrefix(it) },
                show = { AppPrefs.describeEntry(it) }, // 38044 is shown as 044…, a pattern as typed
                invalidRes = R.string.toast_bad_prefix,
                inputType = android.text.InputType.TYPE_CLASS_PHONE,
            ),
            lp(top = 16),
        )
        box.addView(actionRow(CallPolicy.Verdict.PREFIX, true), lp(top = 10))

        blockContactsNote = label(getString(R.string.block_unknown_need_contacts), 12.5f, R.color.warn)
        box.addView(blockContactsNote, lp(top = 14))
        return box
    }

    /** "What to do: Reject | Silence" for the rule behind [verdict]; hidden while that rule is off. */
    private fun actionRow(verdict: CallPolicy.Verdict, visible: Boolean): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (visible) View.VISIBLE else View.GONE
        }
        row.addView(label(getString(R.string.action_row_title), 12.5f, R.color.text_secondary).apply { gravity = Gravity.CENTER_HORIZONTAL })
        row.addView(
            segmentedRow(
                listOf(RuleAction.REJECT.name to getString(R.string.action_reject), RuleAction.SILENCE.name to getString(R.string.action_silence)),
                AppPrefs.ruleAction(this, verdict).name,
            ) { AppPrefs.setRuleAction(this, verdict, RuleAction.valueOf(it)) },
            lp(top = 6),
        )
        return row
    }

    /** Any rule that needs to know who is a contact (they all fail open without the Contacts permission). */
    private fun automaticRulesOn() =
        AppPrefs.blockUnknown(this) || AppPrefs.autoBlockDangerous(this) || AppPrefs.blockedPrefixes(this).isNotEmpty()

    /** "Paused until 21:30" with a resume button, or "Active" with a pause button. */
    private fun refreshPause() {
        val paused = AppPrefs.isPaused(this)
        pauseShown = paused
        pauseStatus.text = if (paused) getString(R.string.auto_pause_until, timeText(minuteOfDay(AppPrefs.pausedUntil(this)))) else getString(R.string.auto_pause_active)
        pauseStatus.setTextColor(color(if (paused) R.color.warn else R.color.ok))
        pauseButton.text = getString(if (paused) R.string.auto_pause_resume else R.string.auto_pause_start)
        styleButton(pauseButton, filled = paused)
    }

    private fun minuteOfDay(millis: Long): Int =
        java.util.Calendar.getInstance().apply { timeInMillis = millis }.let { it.get(java.util.Calendar.HOUR_OF_DAY) * 60 + it.get(java.util.Calendar.MINUTE) }

    /**
     * Title, description, a list of numbers with a remove cross each, and a field to add one. Numbers are shown
     * in readable form and stored in canonical form, so any spelling of the same number is the same entry.
     */
    private fun numbersEditor(
        titleRes: Int,
        descriptionRes: Int,
        hintRes: Int,
        items: () -> List<String>,
        add: (String) -> Boolean,
        remove: (String) -> Unit,
        /** Canonical form of what the user typed, or null when it is not valid. */
        parse: (String) -> String? = NumberNormalizer::key,
        /** How an entry is shown in the list. */
        show: (String) -> String = NumberNormalizer::pretty,
        invalidRes: Int = R.string.toast_enter_number,
        inputType: Int = android.text.InputType.TYPE_CLASS_PHONE,
    ): LinearLayout {
        val editor = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        editor.addView(label(getString(titleRes), 15.5f, R.color.text_primary, bold = true))
        editor.addView(label(getString(descriptionRes), 12.5f, R.color.text_secondary), lp(top = 2))

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var page = 0
        fun refresh() {
            list.removeAllViews()
            val numbers = items()
            if (numbers.isEmpty()) {
                list.addView(label(getString(R.string.ignore_empty), 13f, R.color.text_secondary), lp(top = 6))
                return
            }
            val pages = pageCount(numbers.size)
            page = page.coerceIn(0, pages - 1)
            for (key in pageItems(numbers, page)) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                row.addView(
                    label(show(key), 16f, R.color.text_primary).apply { setOnLongClickListener { copyToClipboard("number", show(key)) } },
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
                )
                row.addView(ImageView(this).apply {
                    setImageResource(R.drawable.ic_close)
                    setColorFilter(color(R.color.text_secondary))
                    contentDescription = getString(R.string.ignore_remove)
                    setPadding(dp(12), dp(10), dp(4), dp(10))
                    setOnClickListener {
                        remove(key)
                        refresh()
                    }
                })
                list.addView(row, MATCH_PARENT, WRAP_CONTENT)
            }
            if (pages > 1) {
                list.addView(
                    pagerBar(page, pages) {
                        page = it
                        refresh()
                    },
                    lp(top = 10),
                )
            }
        }

        val input = editText(getString(hintRes)).apply { this.inputType = inputType }
        val addRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        addRow.addView(input, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        addRow.addView(button(getString(R.string.ignore_add), filled = true) {
            val raw = input.text.toString().trim()
            when {
                parse(raw) == null -> toast(invalidRes)
                !add(raw) -> toast(R.string.toast_ignore_duplicate)
                else -> {
                    input.setText("")
                    hideKeyboard(input)
                    // The list is sorted: go to the page the new number landed on.
                    page = items().indexOf(parse(raw)).coerceAtLeast(0) / LIST_PAGE_SIZE
                    refresh()
                }
            }
        })
        editor.addView(addRow, lp(top = 12))
        editor.addView(list, lp(top = 6))
        refresh()
        return editor
    }

    // ---- backup ----------------------------------------------------------------------------

    /** Export / import of the settings as a JSON file picked through the system file chooser (no storage permission). */
    private fun buildBackupSection(): LinearLayout {
        val box = section()
        box.addView(label(getString(R.string.backup_desc), 12.5f, R.color.text_secondary).apply { gravity = Gravity.CENTER_HORIZONTAL })
        // Two compact buttons, centred as a pair.
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        buttons.addView(
            iconButton(R.drawable.ic_upload, getString(R.string.backup_export), filled = true) { chooseExportFile() },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6) },
        )
        buttons.addView(
            iconButton(R.drawable.ic_download, getString(R.string.backup_import), filled = false, outlined = true) { confirmImport() },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) },
        )
        box.addView(buttons, lp(top = 16))
        return box
    }

    private fun chooseExportFile() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(SettingsBackup.MIME)
            .putExtra(Intent.EXTRA_TITLE, SettingsBackup.fileName())
        try {
            startActivityForResult(intent, REQ_EXPORT)
        } catch (_: ActivityNotFoundException) {
            toast(R.string.backup_export_failed)
        }
    }

    /** Import overwrites the current settings, so ask first. */
    private fun confirmImport() {
        AlertDialog.Builder(this)
            .setTitle(R.string.backup_import_confirm_title)
            .setMessage(R.string.backup_import_confirm_message)
            .setPositiveButton(R.string.backup_import) { _, _ ->
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                try {
                    startActivityForResult(intent, REQ_IMPORT)
                } catch (_: ActivityNotFoundException) {
                    toast(R.string.backup_import_failed)
                }
            }
            .setNegativeButton(R.string.history_cancel, null)
            .show()
    }

    // ---- blocklist as CSV ------------------------------------------------------------------

    private fun chooseCsvExportFile() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(BlocklistCsv.MIME)
            .putExtra(Intent.EXTRA_TITLE, BlocklistCsv.fileName())
        try {
            startActivityForResult(intent, REQ_EXPORT_CSV)
        } catch (_: ActivityNotFoundException) {
            toast(R.string.csv_export_failed)
        }
    }

    private fun chooseCsvImportFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        try {
            startActivityForResult(intent, REQ_IMPORT_CSV)
        } catch (_: ActivityNotFoundException) {
            toast(R.string.csv_import_failed)
        }
    }

    private fun exportBlocklistTo(uri: Uri) {
        pool.execute {
            val text = BlocklistCsv.export(AppPrefs.blockedNumbers(applicationContext))
            val saved = try {
                contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) } != null
            } catch (_: Exception) {
                false
            }
            postToScreen { toast(if (saved) R.string.csv_export_ok else R.string.csv_export_failed) }
        }
    }

    private fun importBlocklistFrom(uri: Uri) {
        pool.execute {
            val text = try {
                contentResolver.openInputStream(uri)?.use { SettingsBackup.readText(it) }
            } catch (_: SettingsBackup.FileTooLarge) {
                postToScreen { toast(R.string.backup_file_too_large) }
                return@execute
            } catch (_: Exception) {
                null
            }
            val parsed = text?.let(BlocklistCsv::parse)
            val added = parsed?.let { AppPrefs.mergeBlockedNumbers(applicationContext, it.numbers) } ?: 0
            postToScreen {
                when {
                    parsed == null -> toast(R.string.csv_import_failed)
                    parsed.numbers.isEmpty() -> toast(R.string.csv_import_empty)
                    else -> {
                        val message = if (parsed.limitReached) R.string.csv_import_limit else R.string.csv_import_ok
                        toast(getString(message, added, parsed.numbers.size - added + parsed.skipped))
                        recreate() // the lists on this screen show the new numbers
                    }
                }
            }
        }
    }

    private fun exportSettingsTo(uri: Uri) {
        pool.execute {
            val saved = try {
                val text = SettingsBackup.export(applicationContext, versionName())
                contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) } != null
            } catch (_: SettingsBackup.FileTooLarge) {
                postToScreen { toast(R.string.backup_file_too_large) }
                return@execute
            } catch (_: Exception) {
                false
            }
            postToScreen { toast(if (saved) R.string.backup_export_ok else R.string.backup_export_failed) }
        }
    }

    private fun importSettingsFrom(uri: Uri) {
        pool.execute {
            val text = try {
                contentResolver.openInputStream(uri)?.use { SettingsBackup.readText(it) }
            } catch (_: SettingsBackup.FileTooLarge) {
                postToScreen { toast(R.string.backup_file_too_large) }
                return@execute
            } catch (_: Exception) {
                null
            }
            val result = text?.let { SettingsBackup.import(applicationContext, it) }
            if (result is SettingsBackup.Result.Imported) CallMonitor.refreshAppearance(applicationContext)
            postToScreen {
                when (result) {
                    null -> toast(R.string.backup_import_failed)
                    SettingsBackup.Result.NotABackup -> toast(R.string.backup_import_invalid)
                    SettingsBackup.Result.TooNew -> toast(R.string.backup_import_too_new)
                    is SettingsBackup.Result.Imported -> {
                        val message = getString(R.string.backup_import_ok, result.blocked, result.exceptions)
                        toast(if (result.skipped == 0) message else "$message · " + getString(R.string.backup_skipped, result.skipped))
                        recreate() // language and theme may have changed; every section reads the new values
                    }
                }
            }
        }
    }

    // ---- app updates -----------------------------------------------------------------------

    /** A card at the top that shows only while a newer release is published. */
    private fun buildUpdateBanner(): LinearLayout {
        updateBanner = section().apply { visibility = View.GONE }
        updateBannerTitle = label("", 15.5f, R.color.primary, bold = true)
        updateBannerStatus = label("", 12.5f, R.color.text_secondary)
        updateBanner.addView(updateBannerTitle)
        updateBanner.addView(updateBannerStatus, lp(top = 2))
        updateBanner.addView(
            button(getString(R.string.update_banner_action), filled = true) { startUpdate() },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(12) },
        )
        return updateBanner
    }

    private fun buildUpdateSection(): LinearLayout {
        val box = section()
        box.addView(label(getString(R.string.update_version, versionName()), 15.5f, R.color.text_primary, bold = true))
        updateStatus = label("", 13f, R.color.text_secondary)
        box.addView(updateStatus, lp(top = 4))
        updateNotes = label("", 12.5f, R.color.text_secondary).apply { visibility = View.GONE }
        box.addView(updateNotes, lp(top = 10))
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        updateCheckButton = button(getString(R.string.update_check), filled = false) { checkForUpdates() }
        updateInstallButton = button(getString(R.string.update_install), filled = true) { startUpdate() }.apply { visibility = View.GONE }
        buttons.addView(updateCheckButton, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6) })
        buttons.addView(updateInstallButton, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) })
        box.addView(buttons, lp(top = 14))
        box.addView(divider(topMarginDp = 16))
        box.addView(
            switchRow(R.string.update_auto_title, R.string.update_auto_desc, AppPrefs.autoUpdateCheck(this)) {
                AppPrefs.setAutoUpdateCheck(this, it)
                MaintenanceScheduler.sync(this)
            },
            lp(top = 16),
        )
        refreshUpdate()
        return box
    }

    /** The published release that is newer than the installed one, from the last check (null if none). */
    private fun newerRelease(): ReleaseInfo? =
        AppPrefs.updateRelease(this)?.takeIf { UpdateChecker.compareVersions(it.version, versionName()) > 0 }

    private fun setUpdateStatus(text: String) {
        updateStatus.text = text
        updateBannerStatus.text = text
    }

    /** Shows what the last check found (no request): status line, notes, buttons and the banner. */
    private fun refreshUpdate() {
        if (updateBusy) return
        val release = newerRelease()
        val last = AppPrefs.updateLastCheck(this)
        val error = AppPrefs.updateLastError(this)
        val text = when {
            release != null -> getString(R.string.update_status_available, release.version)
            error.isNotEmpty() -> getString(
                when (error) {
                    UpdateOutcome.Failure.Reason.NO_CONNECTION.name -> R.string.update_fail_connection
                    UpdateOutcome.Failure.Reason.RATE_LIMITED.name -> R.string.update_fail_rate
                    UpdateOutcome.Failure.Reason.NOT_PUBLISHED.name -> R.string.update_fail_none
                    else -> R.string.update_fail_answer
                },
            )
            last == 0L -> getString(R.string.update_status_never)
            else -> getString(
                R.string.update_status_uptodate,
                HistoryFormat.whenText(System.currentTimeMillis(), last, java.util.TimeZone.getDefault(), getString(R.string.history_today), getString(R.string.history_yesterday)),
            )
        }
        updateStatus.text = text
        updateStatus.setTextColor(color(if (release != null) R.color.ok else if (error.isNotEmpty()) R.color.warn else R.color.text_secondary))
        updateNotes.text = release?.let { "${getString(R.string.update_notes_title)}\n${it.notes.take(700)}" }.orEmpty()
        updateNotes.visibility = if (release != null && release.notes.isNotBlank()) View.VISIBLE else View.GONE
        updateInstallButton.visibility = if (release != null) View.VISIBLE else View.GONE
        updateBanner.visibility = if (release != null) View.VISIBLE else View.GONE
        if (release != null) {
            updateBannerTitle.text = getString(R.string.update_banner_title, release.version)
            updateBannerStatus.text = release.notes.lineSequence().firstOrNull { it.isNotBlank() }?.removePrefix("- ").orEmpty()
        }
    }

    /** After an in-app update the app restarts on the new version: show its release notes once. */
    private fun showWhatsNewIfAny() {
        val (version, notes) = AppPrefs.pendingNotes(this) ?: return
        val order = UpdateChecker.compareVersions(versionName(), version)
        if (order < 0) return // not installed (yet): keep the notes for when it is
        AppPrefs.clearPendingNotes(this)
        if (order > 0 || notes.isBlank()) return // already past that version: nothing to say
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.whatsnew_title, version))
            .setMessage(notes.take(1_500))
            .setPositiveButton(R.string.whatsnew_ok, null)
            .show()
    }

    /** A check on the user's tap. */
    private fun checkForUpdates() {
        if (updateBusy) return
        updateBusy = true
        setUpdateStatus(getString(R.string.update_checking))
        pool.execute {
            val outcome = UpdateChecker.check(versionName())
            AppPrefs.recordUpdateOutcome(applicationContext, outcome)
            postToScreen {
                updateBusy = false
                refreshUpdate()
            }
        }
    }

    /** At most once a day, only while the app is open and only if the user left the switch on (never in unit tests). */
    private fun maybeAutoCheckForUpdates() {
        if (UpdateChecker.networkBlocked || !AppPrefs.autoUpdateCheck(this)) return
        if (System.currentTimeMillis() - AppPrefs.updateLastCheck(this) < UPDATE_CHECK_INTERVAL_MS) return
        checkForUpdates()
    }

    /** Download, verify, then hand over to Android's installer, which asks the user to confirm. */
    private fun startUpdate() {
        val release = newerRelease() ?: return
        if (updateBusy) return
        if (!UpdateInstaller.canInstall(this)) {
            toast(R.string.update_allow_install)
            openOrSay(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")), appDetails())
            return
        }
        updateBusy = true
        setUpdateStatus(getString(R.string.update_downloading, 0))
        val app = applicationContext
        pool.execute {
            var shown = -1
            val result = UpdateInstaller.download(app, release, { done, total ->
                val percent = (done * 100 / total).toInt()
                if (percent != shown) {
                    shown = percent
                    postToScreen { setUpdateStatus(getString(R.string.update_downloading, percent)) }
                }
            })
            val message: String = when (result) {
                is UpdateInstaller.Download.Failed -> getString(R.string.update_download_failed, result.reason.name)
                is UpdateInstaller.Download.Ok -> result.use {
                    postToScreen { setUpdateStatus(getString(R.string.update_verifying)) }
                    try {
                        val problem = UpdateInstaller.verify(app, result.file, result.sha256, release)
                        if (problem != null) {
                            getString(R.string.update_problem, problem.name)
                        } else {
                            AppPrefs.setPendingNotes(app, release.version, release.notes) // shown once, after the app restarts on the new version
                            UpdateInstaller.install(app, result.file)
                            getString(R.string.update_ready)
                        }
                    } catch (e: Exception) {
                        getString(R.string.update_install_failed, e.javaClass.simpleName)
                    }
                }
            }
            postToScreen {
                updateBusy = false
                refreshUpdate()
                if (message == getString(R.string.update_ready)) setUpdateStatus(message) else toast(message)
            }
        }
    }

    // ---- manual check ----------------------------------------------------------------------

    /**
     * Compact search row at the top of the home screen: the field and a round search button. The card goes into
     * [resultHolder], which the home page places under this row on its own (not inside this frame).
     */
    private fun buildManualSection(): LinearLayout {
        val box = section().apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        input = editText(getString(R.string.manual_hint)).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, _, _ -> check(); true }
        }
        box.addView(input, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        box.addView(
            FrameLayout(this).apply {
                background = pressable(roundedRect(color(R.color.primary), dpF(21f)))
                contentDescription = getString(R.string.manual_check)
                setOnClickListener { check() }
                addView(
                    ImageView(this@MainActivity).apply {
                        setImageResource(R.drawable.ic_search)
                        setColorFilter(color(R.color.on_primary))
                    },
                    FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER),
                )
            },
            LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginStart = dp(8) },
        )
        resultHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        manualActions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        return box
    }

    private fun check() {
        val raw = input.text.toString().trim()
        if (NumberNormalizer.candidates(raw).isEmpty()) {
            toast(R.string.toast_enter_number)
            return
        }
        hideKeyboard(input)
        val token = ++checkToken
        val pretty = NumberNormalizer.pretty(raw)
        showCard(CardState.Loading(pretty))
        lookups.execute {
            val outcome = LookupClient.lookup(raw)
            postToScreen { if (token == checkToken) showCard(CardState.Done(pretty, outcome)) }
        }
    }

    private fun showCard(state: CardState) {
        val view = card ?: ResultCardView(
            context = this,
            // A compact card: smaller type and a short comment list that scrolls on its own inside the screen.
            maxCommentsHeightPx = dp(MANUAL_COMMENTS_HEIGHT_DP),
            onClose = null,
            onRetry = { check() },
            onOpenSite = { url -> CallMonitor.openUrl(applicationContext, url) },
            style = CardStyle.EVERYTHING.copy(textScale = MANUAL_TEXT_SCALE),
        ).also {
            it.elevation = 0f // flat inside the screen: the overlay's shadow drew a cut-off dark band here
            card = it
            resultHolder.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
            resultHolder.addView(manualActions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        }
        // Bind to the displayed result, never to an input that may have been edited since the check started.
        manualNumber = when (state) {
            is CardState.Loading -> state.number
            is CardState.Done -> state.number
            CardState.Hidden -> null
        }
        refreshManualActions()
        view.render(state)
        // Every comment of the number, not just the first page: the rest is loaded as the card appears.
        val info = ((state as? CardState.Done)?.outcome as? LookupOutcome.Found)?.info
        if (info != null) {
            val mine = checkToken
            CommentPager.loadRest(view, info) { mine == checkToken && !isFinishing && !isDestroyed }
        }
    }

    private fun refreshManualActions() {
        manualActions.removeAllViews()
        numberBlockButton(manualNumber, onChanged = { refreshCategories() })?.let {
            manualActions.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        manualActions.visibility = if (manualActions.childCount > 0) View.VISIBLE else View.GONE
    }

    private fun versionName(): String =
        try {
            packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        } catch (_: PackageManager.NameNotFoundException) {
            ""
        }

    /** The home screen and the settings categories it leads to (each opens this activity on its own page). */
    enum class Page(val title: Int, val icon: Int) {
        HOME(R.string.app_name, R.drawable.ic_shield),
        BLOCKING(R.string.cat_blocking_title, R.drawable.ic_block),
        CARD(R.string.cat_card_title, R.drawable.ic_tune),
        NOTIFICATIONS(R.string.notif_title, R.drawable.ic_bell),
        ACCESS(R.string.setup_title, R.drawable.ic_layers),
        APP(R.string.cat_app_title, R.drawable.ic_palette),
    }

    companion object {
        const val EXTRA_PAGE = "page"

        fun pageIntent(context: Context, page: Page): Intent = Intent(context, MainActivity::class.java).putExtra(EXTRA_PAGE, page.name)

        private const val MANUAL_COMMENTS_HEIGHT_DP = 220
        private const val MANUAL_TEXT_SCALE = 0.85f
        private const val REQ_PERMS = 100
        private const val REQ_ROLE = 101
        private const val UPDATE_CHECK_INTERVAL_MS = 24 * 60 * 60_000L
        private const val REQ_EXPORT = 102
        private const val REQ_IMPORT = 103
        private const val REQ_EXPORT_CSV = 104
        private const val REQ_IMPORT_CSV = 105
    }
}
