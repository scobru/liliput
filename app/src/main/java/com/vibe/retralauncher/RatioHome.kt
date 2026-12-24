package com.vibe.retralauncher

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.AlertDialog
import android.app.Dialog
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Scroller
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** Zero-dependency horizontal snap pager for Tree <-> Root <-> Tiles. */
class RatioPagerView(context: Context) : ViewGroup(context) {
    private val scroller = Scroller(context)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var velocityTracker: VelocityTracker? = null
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false

    var currentPage: Int = 0
        private set
    var onPageChanged: ((Int) -> Unit)? = null

    fun setPages(views: List<View>, initialPage: Int) {
        removeAllViews()
        views.forEach { addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) }
        currentPage = initialPage.coerceIn(0, (childCount - 1).coerceAtLeast(0))
        post { snapToPage(currentPage, animate = false) }
    }

    fun snapToPage(page: Int, animate: Boolean = true) {
        if (childCount == 0) return
        val target = page.coerceIn(0, childCount - 1)
        val changed = target != currentPage
        currentPage = target
        val dx = target * width - scrollX
        if (animate && width > 0) {
            scroller.startScroll(scrollX, 0, dx, 0, 260)
            invalidate()
        } else {
            scroller.abortAnimation()
            scrollTo(target * width, 0)
        }
        if (changed) onPageChanged?.invoke(currentPage)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val childW = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
        val childH = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) {
            getChildAt(i).measure(childW, childH)
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        for (i in 0 until childCount) {
            getChildAt(i).layout(i * w, 0, (i + 1) * w, h)
        }
        if (changed && w > 0) {
            scrollTo(currentPage * w, 0)
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (childCount <= 1) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = ev.x
                lastY = ev.y
                dragging = !scroller.isFinished
                if (dragging) scroller.abortAnimation()
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(ev.x - lastX)
                val dy = abs(ev.y - lastY)
                if (dx > touchSlop && dx > dy * 1.15f) {
                    dragging = true
                    lastX = ev.x
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return dragging
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (childCount <= 1) return false
        if (velocityTracker == null) velocityTracker = VelocityTracker.obtain()
        velocityTracker?.addMovement(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!scroller.isFinished) scroller.abortAnimation()
                lastX = event.x
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (lastX - event.x).toInt()
                lastX = event.x
                val maxScroll = ((childCount - 1) * width).coerceAtLeast(0)
                val targetX = (scrollX + dx).coerceIn(0, maxScroll)
                scrollTo(targetX, 0)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val vt = velocityTracker
                vt?.computeCurrentVelocity(1000)
                val vx = vt?.xVelocity ?: 0f
                val target = when {
                    vx < -500f && currentPage < childCount - 1 -> currentPage + 1
                    vx > 500f && currentPage > 0 -> currentPage - 1
                    width > 0 -> ((scrollX + width / 2) / width).coerceIn(0, childCount - 1)
                    else -> 0
                }
                snapToPage(target, animate = true)
                dragging = false
                velocityTracker?.recycle()
                velocityTracker = null
            }
        }
        return true
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollTo(scroller.currX, scroller.currY)
            postInvalidateOnAnimation()
        }
    }
}

/** Ratio Tiles app drawer: search bar + collapsible categories + 4-column tile grid. */
class RatioTilesView(
    private val activity: Activity,
    private val onAppsChanged: () -> Unit,
    private val onOpenSettings: (() -> Unit)? = null
) : LinearLayout(activity) {

    private class ContactEntry(val name: String, val detail: String, val radicaKey: String? = null)
    private class ChatEntry(
        val chatKey: String,
        val title: String,
        val appName: String,
        val last: Long,
        val msgs: List<ChatMsg>,
        val freenetPeer: String? = null
    )

    private var apps: List<AppInfo> = emptyList()
    private var badges: Map<String, Int> = emptyMap()
    private var query: String = ""
    private var p = ThemeManager.current(activity)
    private var lastSignature: String = ""
    private var cachedContacts: List<ContactEntry> = emptyList()
    private var cachedChats: List<ChatEntry> = emptyList()
    private var cachedEvents: List<SearchMath.Event> = emptyList()
    private var searchCacheAt: Long = 0L
    private var searchLoading: Boolean = false
    private val listContainer = LinearLayout(activity).apply { orientation = VERTICAL }
    private lateinit var searchInput: EditText
    private lateinit var clearBtn: TextView

    init {
        orientation = VERTICAL
        buildShell()
    }

    fun update(newApps: List<AppInfo>, force: Boolean = false) {
        apps = newApps
        badges = BadgeCounts.snapshot(activity)
        p = ThemeManager.current(activity)
        val sig = buildString {
            append(p.bg).append('|').append(p.fg).append('|').append(p.accent).append('|')
            append(ThemeManager.retro(activity)).append('|')
            append(I18n.activeCode(activity)).append('|')
            append(ThemeManager.themedIcons(activity)).append('|')
            append(RatioPrefs.tilesColumns(activity)).append('|')
            append(RatioPrefs.hiddenApps(activity).sorted()).append('|')
            append(RatioPrefs.customCategories(activity).entries.sortedBy { it.key }).append('|')
            append(RatioPrefs.categoryOrder(activity)).append('|')
            append(newApps.map { it.pkg }.hashCode()).append('|')
            append(badges.hashCode())
        }
        if (!force && sig == lastSignature) return
        lastSignature = sig
        setBackgroundColor(p.bg)
        rebuildShellColors()
        rebuildList()
    }

    fun clearSearch() {
        query = ""
        if (::searchInput.isInitialized && searchInput.text.isNotEmpty()) {
            searchInput.setText("")
        }
        rebuildList()
    }

    fun focusSearch() {
        refreshSearchIndex(force = true)
        if (!::searchInput.isInitialized) return
        searchInput.requestFocus()
        searchInput.postDelayed({
            val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
            imm?.showSoftInput(searchInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }, 180)
    }

    /** Off-screen, a search field that kept focus would bring the keyboard up over the other pages. */
    fun leaveSearch() {
        searchInput.clearFocus()
        val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
        imm?.hideSoftInputFromWindow(searchInput.windowToken, 0)
    }

    private fun buildShell() {
        val topPad = Lcd.dp(activity, 14)
        val sidePad = Lcd.dp(activity, 16)

        val searchRow = LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = Lcd.dpF(activity, 22f)
                setColor(p.card)
                setStroke(maxOf(1, Lcd.dpF(activity, 0.75f).toInt()), p.divider)
            }
            setPadding(Lcd.dp(activity, 14), 0, Lcd.dp(activity, 8), 0)
        }

        searchRow.addView(RatioIconView(activity, RatioIconKind.SEARCH, p.tertiary, 16),
            LayoutParams(Lcd.dp(activity, 16), Lcd.dp(activity, 16)).apply { marginEnd = Lcd.dp(activity, 10) })

        searchInput = EditText(activity).apply {
            hint = activity.t("Search apps, contacts, notes…")
            setSingleLine()
            background = null
            typeface = LcdTextView.interLight(activity)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(p.fg)
            setHintTextColor(p.tertiary)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                    query = s?.toString().orEmpty()
                    clearBtn.visibility = if (query.isNotEmpty()) VISIBLE else GONE
                    if (query.isNotBlank()) refreshSearchIndex()
                    rebuildList()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        searchRow.addView(searchInput, LayoutParams(0, Lcd.dp(activity, 44), 1f))

        clearBtn = TextView(activity).apply {
            text = "×"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(p.dim)
            gravity = Gravity.CENTER
            visibility = GONE
            setPadding(Lcd.dp(activity, 8), 0, Lcd.dp(activity, 8), 0)
            setOnClickListener { clearSearch() }
        }
        searchRow.addView(clearBtn)

        val menuBtn = FrameLayout(activity).apply {
            setPadding(Lcd.dp(activity, 8), Lcd.dp(activity, 8), Lcd.dp(activity, 8), Lcd.dp(activity, 8))
            contentDescription = activity.t("Drawer settings")
            setOnClickListener { showDrawerMenu() }
            addView(RatioIconView(activity, RatioIconKind.SETTINGS, p.dim, 18),
                FrameLayout.LayoutParams(Lcd.dp(activity, 18), Lcd.dp(activity, 18), Gravity.CENTER))
        }
        searchRow.addView(menuBtn, LayoutParams(Lcd.dp(activity, 36), Lcd.dp(activity, 36)))

        addView(searchRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = topPad
            marginStart = sidePad
            marginEnd = sidePad
            bottomMargin = Lcd.dp(activity, 8)
        })

        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            addView(listContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        listContainer.setPadding(Lcd.dp(activity, 12), 0, Lcd.dp(activity, 12), Lcd.dp(activity, 32))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun rebuildShellColors() {
        searchInput.hint = activity.t("Search apps, contacts, notes…")
        searchInput.setTextColor(p.fg)
        searchInput.setHintTextColor(p.tertiary)
        clearBtn.setTextColor(p.dim)
    }

    private fun refreshSearchIndex(force: Boolean = false) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (searchLoading || (!force && now - searchCacheAt < 15_000L)) return
        searchLoading = true
        val app = activity.applicationContext
        Net.async({
            val contacts = ArrayList<ContactEntry>()
            if (Calls.allowed(app, Manifest.permission.READ_CONTACTS)) {
                val seen = HashSet<String>()
                runCatching {
                    app.contentResolver.query(
                        ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                        arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                        null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
                    )?.use { c ->
                        while (c.moveToNext()) {
                            val num = c.getString(1)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                            val name = c.getString(0)?.trim()?.takeIf { it.isNotEmpty() } ?: num
                            val key = "$name|${num.filter { it.isDigit() || it == '+' }}"
                            if (seen.add(key)) contacts += ContactEntry(name, num)
                        }
                    }
                }
            }
            CallLog.savedRadicaPeople(app).forEach { (key, name) ->
                contacts += ContactEntry(name, RadicaMath.short(key), radicaKey = key)
            }

            val pm = app.packageManager
            val allChats = ChatStore.load(app)
            val chats = allChats.keys().asSequence().mapNotNull { k ->
                val obj = allChats.optJSONObject(k) ?: return@mapNotNull null
                val pkg = obj.optString("pkg")
                val title = obj.optString("title")
                if (title.isBlank()) return@mapNotNull null
                val appName = runCatching {
                    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                }.getOrDefault(pkg)
                ChatEntry(k, title, appName, obj.optLong("last"), ChatStore.messages(obj))
            }.toMutableList()

            val radicaNames = CallLog.savedRadicaPeople(app).toMap()
            val freenetCache = MessagesCache.loadRaw(app, MessagesKey.number(app))
            val convs = freenetCache.optJSONArray("convs") ?: JSONArray()
            val fThreads = freenetCache.optJSONObject("threads") ?: org.json.JSONObject()
            val seenPeers = HashSet<String>()
            for (i in 0 until convs.length()) {
                val c = convs.optJSONObject(i) ?: continue
                val peer = c.optString("peer").takeIf { it.isNotBlank() } ?: continue
                seenPeers += peer
                val name = c.optString("name").takeIf { it.isNotBlank() } ?: radicaNames[peer] ?: RadicaMath.short(peer)
                val tArr = fThreads.optJSONArray(peer) ?: JSONArray()
                val msgs = (0 until tArr.length()).mapNotNull { idx ->
                    val m = tArr.optJSONObject(idx) ?: return@mapNotNull null
                    ChatMsg(m.optLong("ts"), if (m.optBoolean("mine")) "me" else name, m.optString("text"))
                }
                chats += ChatEntry(peer, name, "Freenet", c.optLong("ts"), msgs, freenetPeer = peer)
            }
            fThreads.keys().forEach { peer ->
                if (peer !in seenPeers) {
                    val name = radicaNames[peer] ?: RadicaMath.short(peer)
                    val tArr = fThreads.optJSONArray(peer) ?: JSONArray()
                    val msgs = (0 until tArr.length()).mapNotNull { idx ->
                        val m = tArr.optJSONObject(idx) ?: return@mapNotNull null
                        ChatMsg(m.optLong("ts"), if (m.optBoolean("mine")) "me" else name, m.optString("text"))
                    }
                    if (msgs.isNotEmpty()) chats += ChatEntry(peer, name, "Freenet", msgs.last().t, msgs, freenetPeer = peer)
                }
            }
            chats.sortByDescending { it.last }

            Triple(contacts, chats, CalendarIndex.events(app))
        }) { res ->
            searchLoading = false
            res.onSuccess { (c, ch, ev) ->
                cachedContacts = c
                cachedChats = ch
                cachedEvents = ev
                searchCacheAt = android.os.SystemClock.elapsedRealtime()
                if (query.isNotBlank()) rebuildList()
            }
        }
    }

    private fun rebuildList() {
        listContainer.removeAllViews()
        val hidden = RatioPrefs.hiddenApps(activity)
        val customCats = RatioPrefs.customCategories(activity)
        val q = query.trim().lowercase()

        val visibleApps = apps.filter { it.pkg !in hidden }
            .filter { q.isEmpty() || it.label.lowercase().contains(q) }

        val contactHits = if (q.isEmpty()) emptyList() else cachedContacts.filter {
            it.name.lowercase().contains(q) || it.detail.lowercase().contains(q) ||
                (it.radicaKey?.lowercase()?.contains(q) == true)
        }.take(8)

        val messageHits = if (q.isEmpty()) emptyList() else cachedChats.mapNotNull { ch ->
            val msgMatch = ch.msgs.lastOrNull {
                it.text.lowercase().contains(q) || it.from.lowercase().contains(q)
            }
            val titleMatch = ch.title.lowercase().contains(q) || ch.appName.lowercase().contains(q)
            if (!titleMatch && msgMatch == null) return@mapNotNull null
            val snippetMsg = msgMatch ?: ch.msgs.lastOrNull()
            val snippet = if (snippetMsg != null) {
                val who = if (snippetMsg.from == "me") activity.t("me") else snippetMsg.from
                "${ch.appName} · $who: ${snippetMsg.text}".replace('\n', ' ')
            } else ch.appName
            ch to snippet
        }.take(8)

        val noteHits = if (q.isEmpty()) emptyList() else stored("notes").let { a ->
            (a.length() - 1 downTo 0).mapNotNull { i -> SearchMath.line(a.optString(i), q)?.let { i to it } }
        }.take(8)
        val taskHits = if (q.isEmpty()) emptyList() else stored("checklist").let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.optString("t").lowercase().contains(q) }
        }.take(8)
        val eventHits = if (q.isEmpty()) emptyList()
        else SearchMath.events(cachedEvents, q, CalendarMath.dayKey(System.currentTimeMillis(), false)).take(8)

        if (visibleApps.isEmpty() && contactHits.isEmpty() && messageHits.isEmpty() && noteHits.isEmpty() && taskHits.isEmpty() && eventHits.isEmpty()) {
            listContainer.addView(TextView(activity).apply {
                text = if (apps.isEmpty() && q.isEmpty()) activity.t("Loading apps…")
                else if (q.isNotEmpty()) activity.t("Nothing found")
                else activity.t("No matching apps")
                setTextColor(p.dim)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = LcdTextView.interLight(activity)
                gravity = Gravity.CENTER
                setPadding(0, Lcd.dp(activity, 32), 0, 0)
            })
            return
        }

        val grouped = visibleApps.groupBy { RatioPrefs.appCategory(activity, it, customCats) }
        val sortedCats = AppCategorizer.sortCategories(grouped.keys, RatioPrefs.categoryOrder(activity))
        val cols = RatioPrefs.tilesColumns(activity)

        sortedCats.forEach { cat ->
            val catApps = grouped[cat].orEmpty().sortedBy { it.label.lowercase() }
            val expanded = q.isNotEmpty() || RatioPrefs.isCategoryExpanded(activity, cat)

            val header = LinearLayout(activity).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(Lcd.dp(activity, 6), Lcd.dp(activity, 12), Lcd.dp(activity, 6), Lcd.dp(activity, 8))
                setOnClickListener {
                    if (q.isEmpty()) {
                        Sounds.key(activity)
                        RatioPrefs.setCategoryExpanded(activity, cat, !expanded)
                        rebuildList()
                    }
                }
                setOnLongClickListener {
                    showDrawerMenu()
                    true
                }
            }
            header.addView(TextView(activity).apply {
                text = if (expanded) "▾" else "▸"
                setTextColor(p.tertiary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, 0, Lcd.dp(activity, 8), 0)
            })
            header.addView(TextView(activity).apply {
                text = activity.t(cat)
                setTextColor(p.fg)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = LcdTextView.interLight(activity)
            }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            if (!expanded) {
                val catBadges = catApps.sumOf { badges[it.pkg] ?: 0 }
                if (catBadges > 0) {
                    header.addView(RatioAppTiles.buildBadgePill(activity, p, catBadges, p.bg),
                        LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                            marginEnd = Lcd.dp(activity, 6)
                        })
                }
            }
            header.addView(TextView(activity).apply {
                text = catApps.size.toString()
                setTextColor(p.tertiary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = LcdTextView.interLight(activity)
            })
            listContainer.addView(header)

            if (expanded) {
                val grid = GridLayout(activity).apply { columnCount = cols }
                catApps.forEachIndexed { idx, app ->
                    val tile = RatioAppTiles.buildTile(activity, app, p, sortedCats, badgeCount = badges[app.pkg] ?: 0) { onAppsChanged() }
                    val lp = GridLayout.LayoutParams().apply {
                        width = 0
                        height = ViewGroup.LayoutParams.WRAP_CONTENT
                        columnSpec = GridLayout.spec(idx % cols, 1f)
                        val m = Lcd.dp(activity, 3)
                        setMargins(m, m, m, m)
                    }
                    grid.addView(tile, lp)
                }
                listContainer.addView(grid)
            }
        }

        if (contactHits.isNotEmpty()) {
            addSearchSection(activity.t("Contacts"), contactHits.size) { box ->
                contactHits.forEach { c ->
                    box.addView(Lcd.row(activity, p, c.name.take(24), c.detail.take(16) + " >") {
                        if (c.radicaKey != null) {
                            val opts = arrayOf(activity.t("Messages"), activity.t("Voice call"), activity.t("Video call"))
                            AlertDialog.Builder(activity).setTitle(c.name).setItems(opts) { _, i ->
                                when (i) {
                                    0 -> activity.startActivity(Intent(activity, MessagesActivity::class.java).putExtra("peer", c.radicaKey))
                                    1 -> CallActivity.start(activity, c.radicaKey, "audio")
                                    else -> CallActivity.start(activity, c.radicaKey, "video")
                                }
                            }.show()
                        } else {
                            val opts = arrayOf(activity.t("Call"), activity.t("Text"))
                            AlertDialog.Builder(activity).setTitle("${c.name} · ${c.detail}").setItems(opts) { _, i ->
                                if (i == 0) Calls.call(activity, c.detail) else Calls.text(activity, c.detail)
                            }.show()
                        }
                    })
                }
            }
        }

        if (messageHits.isNotEmpty()) {
            addSearchSection(activity.t("Messages"), messageHits.size) { box ->
                messageHits.forEach { (ch, snippet) ->
                    val time = Calls.time(activity, Date(ch.last))
                    val openChat = {
                        if (ch.freenetPeer != null) {
                            activity.startActivity(Intent(activity, MessagesActivity::class.java).putExtra("peer", ch.freenetPeer))
                        } else {
                            activity.startActivity(Intent(activity, ChatsActivity::class.java).putExtra("chat_key", ch.chatKey))
                        }
                    }
                    box.addView(Lcd.row(activity, p, ch.title.take(24), "$time >") { openChat() })
                    box.addView(Lcd.text(activity, snippet.take(44), 13f, p.dim).apply {
                        setPadding(0, 0, 0, Lcd.dp(activity, 4))
                        setOnClickListener { openChat() }
                    })
                }
            }
        }

        if (noteHits.isNotEmpty()) addSearchSection(activity.t("Notes"), noteHits.size) { box ->
            noteHits.forEach { (i, line) ->
                box.addView(Lcd.row(activity, p, line.take(32), ">") {
                    activity.startActivity(Intent(activity, NotesActivity::class.java).putExtra("note", i))
                })
            }
        }

        if (taskHits.isNotEmpty()) addSearchSection(activity.t("Checklist"), taskHits.size) { box ->
            taskHits.forEach { item ->
                box.addView(Lcd.row(activity, p, (if (item.optBoolean("d")) "[x] " else "[ ] ") + item.optString("t").take(32), ">") {
                    activity.startActivity(Intent(activity, ChecklistActivity::class.java))
                })
            }
        }

        if (eventHits.isNotEmpty()) addSearchSection(activity.t("Calendar"), eventHits.size) { box ->
            eventHits.forEach { e ->
                val date = SimpleDateFormat("d MMM", I18n.locale(activity)).format(SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(e.day)!!)
                box.addView(Lcd.row(activity, p, e.title.take(28), (if (e.allDay) date else "$date ${OrtoMath.time(e.start)}") + " >") {
                    activity.startActivity(Intent(activity, CalendarActivity::class.java).putExtra("day", e.day))
                })
            }
        }
    }

    private fun stored(key: String): JSONArray =
        runCatching { JSONArray(activity.getSharedPreferences("mini_apps", Context.MODE_PRIVATE).getString(key, "[]")) }.getOrDefault(JSONArray())

    private fun addSearchSection(title: String, count: Int, fill: (LinearLayout) -> Unit) {
        val header = LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Lcd.dp(activity, 6), Lcd.dp(activity, 14), Lcd.dp(activity, 6), Lcd.dp(activity, 6))
        }
        header.addView(Lcd.sectionLabel(activity, p, title), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(activity).apply {
            text = count.toString()
            setTextColor(p.tertiary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = LcdTextView.interLight(activity)
        })
        listContainer.addView(header)
        val box = Lcd.box(activity, p, null).apply {
            (layoutParams as MarginLayoutParams).topMargin = 0
        }
        fill(box)
        listContainer.addView(box)
    }

    private fun showDrawerMenu() {
        val hidden = RatioPrefs.hiddenApps(activity)
        val cats = apps.map { RatioPrefs.appCategory(activity, it, RatioPrefs.customCategories(activity)) }.distinct()
        val items = mutableListOf<Pair<String, () -> Unit>>(
            activity.t("Expand all categories") to { RatioPrefs.setAllCategoriesExpanded(activity, cats, true); rebuildList() },
            activity.t("Collapse all categories") to { RatioPrefs.setAllCategoriesExpanded(activity, cats, false); rebuildList() },
            activity.t("Columns ({0})", RatioPrefs.tilesColumns(activity)) to { pickColumns() },
            activity.t("Hidden apps ({0})", hidden.size) to { showHiddenApps() },
            activity.t("Settings") to { onOpenSettings?.invoke() ?: activity.startActivity(Intent(activity, SettingsActivity::class.java)) }
        )
        AlertDialog.Builder(activity)
            .setTitle(activity.t("Apps"))
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .show()
    }

    private fun pickColumns() {
        val opts = listOf(activity.t("3 columns") to 3, activity.t("4 columns") to 4, activity.t("5 columns") to 5)
        AlertDialog.Builder(activity).setTitle(activity.t("Tile columns"))
            .setItems(opts.map { it.first }.toTypedArray()) { _, i ->
                RatioPrefs.setTilesColumns(activity, opts[i].second)
                rebuildList()
            }.show()
    }

    private fun showHiddenApps() {
        val hidden = RatioPrefs.hiddenApps(activity)
        if (hidden.isEmpty()) {
            Toast.makeText(activity, activity.t("No hidden apps"), Toast.LENGTH_SHORT).show()
            return
        }
        val byPkg = apps.associateBy { it.pkg }
        val list = hidden.sortedBy { byPkg[it]?.label ?: it }
        AlertDialog.Builder(activity).setTitle(activity.t("Tap to unhide"))
            .setItems(list.map { byPkg[it]?.label ?: it }.toTypedArray()) { _, i ->
                RatioPrefs.unhideApp(activity, list[i])
                onAppsChanged()
            }.show()
    }
}

/** Ratio Tree view (left swipe page in Full flavor): grouped chats & live notifications. */
class RatioTreeView(private val activity: Activity) : LinearLayout(activity) {
    private val content = LinearLayout(activity).apply { orientation = VERTICAL }
    private var p = ThemeManager.current(activity)

    init {
        orientation = VERTICAL
        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            isFillViewport = true
            addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        refresh()
    }

    fun refresh() {
        p = ThemeManager.current(activity)
        setBackgroundColor(p.bg)
        content.removeAllViews()
        val padH = Lcd.dp(activity, 24)
        content.setPadding(padH, Lcd.dp(activity, 24), padH, Lcd.dp(activity, 48))

        val headerRow = LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, Lcd.dp(activity, 16))
        }
        headerRow.addView(TextView(activity).apply {
            text = "Tree"
            setTextColor(p.fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            typeface = LcdTextView.ratioLight(activity)
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(TextView(activity).apply {
            text = activity.t("Chats").uppercase()
            setTextColor(p.accentText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = LcdTextView.interMedium(activity)
            letterSpacing = 0.15f
            setPadding(Lcd.dp(activity, 10), Lcd.dp(activity, 6), 0, Lcd.dp(activity, 6))
            setOnClickListener { activity.startActivity(Intent(activity, ChatsActivity::class.java)) }
        })
        content.addView(headerRow)

        if (!NotifyService.enabled(activity)) {
            content.addView(TextView(activity).apply {
                text = activity.t("Unified messages & notifications")
                setTextColor(p.fg)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                typeface = LcdTextView.interRegular(activity)
                setPadding(0, Lcd.dp(activity, 24), 0, Lcd.dp(activity, 6))
            })
            content.addView(TextView(activity).apply {
                text = activity.t("Grant notification access so Tree can group incoming chats and alerts here.")
                setTextColor(p.dim)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = LcdTextView.interLight(activity)
                setPadding(0, 0, 0, Lcd.dp(activity, 18))
            })
            content.addView(TextView(activity).apply {
                text = activity.t("Allow notification access")
                setTextColor(p.onAccent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = LcdTextView.interMedium(activity)
                gravity = Gravity.CENTER
                background = Lcd.tileBg(activity, p, 22f, filled = true)
                setPadding(Lcd.dp(activity, 20), Lcd.dp(activity, 12), Lcd.dp(activity, 20), Lcd.dp(activity, 12))
                setOnClickListener { Calls.open(activity, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            return
        }

        val chatsObj = ChatStore.load(activity)
        val chats = chatsObj.keys().asSequence()
            .map { it to chatsObj.getJSONObject(it) }
            .sortedByDescending { it.second.optLong("last") }
            .take(15)
            .toList()

        if (chats.isNotEmpty()) {
            content.addView(Lcd.sectionLabel(activity, p, activity.t("Conversations")).apply {
                setPadding(0, Lcd.dp(activity, 4), 0, Lcd.dp(activity, 8))
            })
            chats.forEach { (k, c) ->
                val unread = c.optBoolean("unread")
                val last = ChatStore.messages(c).lastOrNull()
                val title = c.optString("title")
                val card = LinearLayout(activity).apply {
                    orientation = VERTICAL
                    background = Lcd.tileBg(activity, p, 10f)
                    setPadding(Lcd.dp(activity, 14), Lcd.dp(activity, 12), Lcd.dp(activity, 14), Lcd.dp(activity, 12))
                    setOnClickListener {
                        ChatStore.markRead(activity, k)
                        activity.startActivity(Intent(activity, ChatsActivity::class.java))
                    }
                    setOnLongClickListener {
                        AlertDialog.Builder(activity).setTitle(title)
                            .setItems(arrayOf(activity.t("Delete this chat"))) { _, _ -> ChatStore.remove(activity, k); refresh() }.show()
                        true
                    }
                }
                val top = LinearLayout(activity).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                top.addView(TextView(activity).apply {
                    text = (if (unread) "● " else "") + title
                    setTextColor(if (unread) p.accentText else p.fg)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    typeface = LcdTextView.interMedium(activity)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                top.addView(TextView(activity).apply {
                    text = Calls.time(activity, Date(c.optLong("last")))
                    setTextColor(p.tertiary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    typeface = LcdTextView.interLight(activity)
                })
                card.addView(top)
                if (last != null) {
                    card.addView(TextView(activity).apply {
                        text = "${if (last.from == "me") activity.t("me") else last.from}: ${last.text}".replace('\n', ' ')
                        setTextColor(p.dim)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        typeface = LcdTextView.interLight(activity)
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(0, Lcd.dp(activity, 4), 0, 0)
                    })
                }
                content.addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = Lcd.dp(activity, 8)
                })
            }
        }

        val notifications = NotifyService.list(activity)
        val clear = activity.t("Clear all")
        content.addView(Lcd.keyRow(activity, p, listOf(clear, if (NotifyService.dndOn()) activity.t("Do not disturb: on") else activity.t("Do not disturb: off")), 13f) { key ->
            if (key == clear) NotifyService.clearAll() else NotifyService.setDnd(!NotifyService.dndOn())
            postDelayed({ refresh() }, 300)
        })
        if (notifications.isNotEmpty()) {
            content.addView(Lcd.sectionLabel(activity, p, activity.t("Notifications")).apply {
                setPadding(0, Lcd.dp(activity, 12), 0, Lcd.dp(activity, 8))
            })
            notifications.forEach { sbn ->
                val extras = sbn.notification.extras
                val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                val body = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
                val appLabel = labelOf(sbn.packageName)

                val card = LinearLayout(activity).apply {
                    orientation = VERTICAL
                    background = Lcd.tileBg(activity, p, 10f)
                    setPadding(Lcd.dp(activity, 14), Lcd.dp(activity, 10), Lcd.dp(activity, 14), Lcd.dp(activity, 10))
                    setOnClickListener {
                        val ok = NotifyService.launch(activity, sbn.notification.contentIntent)
                        if (!ok) activity.packageManager.getLaunchIntentForPackage(sbn.packageName)?.let { Calls.open(activity, it) }
                        if (sbn.notification.flags and Notification.FLAG_AUTO_CANCEL != 0) NotifyService.dismiss(sbn.key)
                    }
                    setOnLongClickListener {
                        AlertDialog.Builder(activity).setTitle(appLabel)
                            .setItems(arrayOf(activity.t("Dismiss"), activity.t("Mute {0}", appLabel))) { _, i ->
                                if (i == 0) NotifyService.dismiss(sbn.key) else NotifyService.toggleMute(activity, sbn.packageName)
                                postDelayed({ refresh() }, 250)
                            }.show()
                        true
                    }
                }
                card.addView(TextView(activity).apply {
                    text = "$appLabel · ${Calls.time(activity, Date(sbn.postTime))}"
                    setTextColor(p.tertiary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                    typeface = LcdTextView.interMedium(activity)
                })
                if (title.isNotEmpty()) {
                    card.addView(TextView(activity).apply {
                        text = title
                        setTextColor(p.fg)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        typeface = LcdTextView.interRegular(activity)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                }
                if (body.isNotEmpty()) {
                    card.addView(TextView(activity).apply {
                        text = body
                        setTextColor(p.dim)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        typeface = LcdTextView.interLight(activity)
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    })
                }
                content.addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = Lcd.dp(activity, 8)
                })
            }
        }

        if (chats.isEmpty() && notifications.isEmpty()) {
            content.addView(TextView(activity).apply {
                text = activity.t("Inbox clear")
                setTextColor(p.dim)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = LcdTextView.interLight(activity)
                setPadding(0, Lcd.dp(activity, 24), 0, 0)
            })
        }

        val muted = NotifyService.muted(activity)
        if (muted.isNotEmpty()) {
            val box = Lcd.box(activity, p, activity.t("Muted apps"))
            muted.sortedBy { labelOf(it).lowercase() }.forEach { pkg ->
                box.addView(Lcd.row(activity, p, labelOf(pkg).take(24), activity.t("unmute >")) { NotifyService.toggleMute(activity, pkg); refresh() })
            }
            box.addView(Lcd.text(activity, activity.t("Their notifications are removed as they arrive"), 13f, p.dim))
            content.addView(box)
        }
    }

    private fun labelOf(pkg: String): String = runCatching {
        activity.packageManager.getApplicationLabel(activity.packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)
}

/** Modern Blloc Ratio home controller: hosts Tree <-> Root <-> Tiles and the floating dock. */
class RatioHome(private val activity: Activity, private val root: LinearLayout) {

    private var apps: List<AppInfo> = emptyList()
    private var p = ThemeManager.current(activity)
    private var pager: RatioPagerView? = null
    private var treeView: RatioTreeView? = null
    private var tilesView: RatioTilesView? = null
    private var rootScrollContent: LinearLayout? = null
    private var dockRow: LinearLayout? = null
    private var clockHero: RatioClockHeroView? = null
    private var pomTimeView: TextView? = null
    private var pomPhaseView: TextView? = null
    private var pomBtnView: TextView? = null
    private var chipsRow: LinearLayout? = null
    private var weatherShowWeek = false
    private var weatherShowHumidity = false
    private var builtPalette: ThemeManager.Palette? = null
    private var builtRetro: Boolean? = null
    private var builtLang: String? = null
    var onClockRateChanged: (() -> Unit)? = null
    private var cachedEvents: List<Pair<String, String>> = emptyList()
    private var cachedEventsAt: Long = 0L

    private val rootIndex = if (BuildConfig.NOTIFICATIONS) 1 else 0

    fun showApps(list: List<AppInfo>) {
        apps = list
        tilesView?.update(list)
        renderRoot()
    }

    fun onBadgesChanged() {
        tilesView?.update(apps)
        if (BuildConfig.NOTIFICATIONS && pager?.currentPage == 0) treeView?.refresh()
        renderRoot()
    }

    fun onMediaChanged() {
        renderRoot()
    }

    fun onBackPressed() {
        val pg = pager ?: return
        if (pg.currentPage != rootIndex) {
            if (tilesView != null && pg.currentPage > rootIndex) tilesView?.clearSearch()
            pg.snapToPage(rootIndex, animate = true)
        }
    }

    fun render(initialApps: List<AppInfo>? = null) {
        if (initialApps != null) apps = initialApps
        p = ThemeManager.current(activity)
        val retro = ThemeManager.retro(activity)
        val lang = I18n.activeCode(activity)
        ThemeManager.applyWindow(activity, p)

        // Reuse the pager & Tiles view across onResume when palette, retro mode and language didn't change.
        if (pager != null && builtPalette == p && builtRetro == retro && builtLang == lang && rootScrollContent != null) {
            tilesView?.update(apps)
            if (BuildConfig.NOTIFICATIONS && pager?.currentPage == 0) treeView?.refresh()
            renderRoot()
            Weather.refreshIfStale(activity) { renderRoot() }
            return
        }

        builtPalette = p
        builtRetro = retro
        builtLang = lang
        root.setPadding(0, 0, 0, 0)
        root.background = ColorDrawable(p.bg)
        root.removeAllViews()

        val pages = mutableListOf<View>()
        if (BuildConfig.NOTIFICATIONS) {
            treeView = RatioTreeView(activity)
            pages.add(treeView!!)
        } else {
            treeView = null
        }

        pages.add(buildRootFrame())

        tilesView = RatioTilesView(
            activity,
            onAppsChanged = { renderRoot(); tilesView?.update(apps, force = true) },
            onOpenSettings = { activity.startActivity(Intent(activity, SettingsActivity::class.java)) }
        ).apply { update(apps, force = true) }
        pages.add(tilesView!!)

        val start = pager?.currentPage?.coerceIn(0, pages.lastIndex) ?: rootIndex
        pager = RatioPagerView(activity).apply {
            setPages(pages, start)
            onPageChanged = { page ->
                if (page <= rootIndex) tilesView?.leaveSearch()
                if (page == rootIndex) renderRoot()
                else if (BuildConfig.NOTIFICATIONS && page == 0) treeView?.refresh()
            }
        }
        root.addView(pager, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        renderRoot()
        Weather.refreshIfStale(activity) { renderRoot() }
    }

    fun tick() {
        clockHero?.tick()
        pomTimeView?.text = PomodoroMath.formatRemaining(Pomodoro.remainingMs(activity))
        pomPhaseView?.text = pomPhase()
        pomBtnView?.text = pomAction()
    }

    private fun pomPhase() =
        "${activity.t(Pomodoro.phaseLabel(activity))} · ${if (Pomodoro.isRunning(activity)) activity.t("Running") else activity.t("Paused")}".uppercase()

    private fun pomAction() = if (Pomodoro.isRunning(activity)) activity.t("Pause") else activity.t("Start")

    private fun buildRootFrame(): View {
        val frame = FrameLayout(activity)
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        rootScrollContent = content

        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isFillViewport = true
            addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val doubleTap = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (RatioPrefs.doubleTapLock(activity)) FocusWatchService.lockScreen(activity)
                return true
            }
        })
        // Only touches no card, button or clock took reach the scroll view itself: Home's empty space.
        @Suppress("ClickableViewAccessibility")
        scroll.setOnTouchListener { _, e -> doubleTap.onTouchEvent(e); false }
        frame.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val bottomOverlay = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val chips = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Lcd.dp(activity, 16), 0, Lcd.dp(activity, 16), 0)
        }
        chipsRow = chips
        val chipsScroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(chips, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        bottomOverlay.addView(chipsScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = Lcd.dp(activity, 10)
        })

        val dock = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = Lcd.pillBg(activity, p)
            elevation = Lcd.dpF(activity, 6f)
            setPadding(Lcd.dp(activity, 12), 0, Lcd.dp(activity, 12), 0)
        }
        dockRow = dock
        bottomOverlay.addView(dock, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Lcd.dp(activity, 50)))

        frame.addView(bottomOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = Lcd.dp(activity, 18)
        })
        return frame
    }

    private fun renderRoot() {
        if (activity.isDestroyed || activity.isFinishing) return
        val content = rootScrollContent ?: return
        p = ThemeManager.current(activity)
        val badges = BadgeCounts.snapshot(activity)
        pomTimeView = null
        pomPhaseView = null
        pomBtnView = null
        content.removeAllViews()

        clockHero = RatioClockHeroView(activity, p).apply {
            setPadding(Lcd.dp(activity, 16), Lcd.dp(activity, 26), Lcd.dp(activity, 16), Lcd.dp(activity, 14))
        }
        content.addView(clockHero)

        buildUpdateBanner(content)
        buildWellbeingBanners(content)

        val order = RatioPrefs.rootOrder(activity)
        order.forEach { key ->
            if (!RatioPrefs.isSectionVisible(activity, key)) {
                if (!(key == "pomodoro" && Pomodoro.isRunning(activity))) return@forEach
            }
            val section = when (key) {
                "screen_time" -> buildScreenTimeSection()
                "media" -> buildMediaSection()
                "weather" -> buildWeatherSection()
                "today" -> buildTodaySection()
                "notes" -> buildNotesSection()
                "toggles" -> buildTogglesSection()
                "suggestions" -> buildSuggestionsSection(badges)
                "pomodoro" -> buildPomodoroSection()
                "pins" -> buildPinsSection(badges)
                else -> null
            } ?: return@forEach

            content.addView(section)
        }

        // Bottom spacer so last card clears the chips strip + floating pill dock
        content.addView(View(activity), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Lcd.dp(activity, 128)))
        renderQuickChips()
        renderDock(badges)
    }

    private fun buildUpdateBanner(content: LinearLayout) {
        val tag = Updater.found(activity) ?: return
        content.addView(TextView(activity).apply {
            text = activity.t("Liliput {0} is out: update", tag)
            setTextColor(p.accentText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = LcdTextView.interMedium(activity)
            background = Lcd.tileBg(activity, p, 14f)
            setPadding(Lcd.dp(activity, 14), Lcd.dp(activity, 8), Lcd.dp(activity, 14), Lcd.dp(activity, 8))
            setOnClickListener { activity.startActivity(Intent(activity, SettingsActivity::class.java).putExtra("update", true)) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = Lcd.dp(activity, 10) })
    }

    private fun buildWellbeingBanners(content: LinearLayout) {
        val detox = DetoxMode.isActive(activity)
        val focusNow = FocusHours.isActiveNow(activity)
        if (!detox && !focusNow) return

        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(Lcd.dp(activity, 24), 0, Lcd.dp(activity, 24), Lcd.dp(activity, 10))
        }
        if (detox) {
            val rem = DetoxMode.remainingMinutes(activity)
            val txt = if (rem < 0) activity.t("DETOX ACTIVE") else activity.t("DETOX · {0}m LEFT", rem)
            row.addView(TextView(activity).apply {
                text = txt
                setTextColor(p.onAccent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                typeface = LcdTextView.interSemibold(activity)
                letterSpacing = 0.12f
                background = Lcd.tileBg(activity, p, 14f, filled = true)
                setPadding(Lcd.dp(activity, 12), Lcd.dp(activity, 5), Lcd.dp(activity, 12), Lcd.dp(activity, 5))
                setOnClickListener { activity.startActivity(Intent(activity, WellbeingActivity::class.java)) }
            })
        }
        if (focusNow) {
            row.addView(TextView(activity).apply {
                text = activity.t("Focus hours").uppercase()
                setTextColor(p.accentText)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                typeface = LcdTextView.interMedium(activity)
                letterSpacing = 0.12f
                background = Lcd.tileBg(activity, p, 14f)
                setPadding(Lcd.dp(activity, 12), Lcd.dp(activity, 5), Lcd.dp(activity, 12), Lcd.dp(activity, 5))
                setOnClickListener { activity.startActivity(Intent(activity, WellbeingActivity::class.java)) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (detox) marginStart = Lcd.dp(activity, 8)
            })
        }
        content.addView(row)
    }

    private fun sectionContainer(horizontalDp: Int = 18, verticalDp: Int = 16): LinearLayout =
        LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = Lcd.dpF(activity, 16f)
                setColor(p.card)
                setStroke(maxOf(1, Lcd.dpF(activity, 0.75f).toInt()), p.divider)
            }
            setPadding(Lcd.dp(activity, horizontalDp), Lcd.dp(activity, verticalDp), Lcd.dp(activity, horizontalDp), Lcd.dp(activity, verticalDp))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                val h = Lcd.dp(activity, 16)
                marginStart = h
                marginEnd = h
                bottomMargin = Lcd.dp(activity, 10)
            }
        }

    private fun buildScreenTimeSection(): View {
        val box = sectionContainer(18, 16)
        val hasPerm = UsageHelper.hasPermission(activity)
        val tally = UsageHelper.peekTodayTally(activity)
        if (hasPerm) UsageHelper.refreshTodayTallyAsync(activity) { renderRoot() }
        val usedMin = tally?.let { it.total / 60_000L } ?: -1L
        if (hasPerm && usedMin >= 0) UsageGoals.checkAndNotify(activity, usedMin)
        val goalMin = UsageGoals.dailyGoalMinutes(activity)

        val top = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(Lcd.sectionLabel(activity, p, activity.t("Screen time")), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (hasPerm && goalMin > 0) {
            top.addView(TextView(activity).apply {
                text = activity.t("goal {0}", UsageMath.format(goalMin * 60_000L))
                setTextColor(p.tertiary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                typeface = LcdTextView.interLight(activity)
            })
        }
        box.addView(top)

        val hero = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(0, Lcd.dp(activity, 8), 0, Lcd.dp(activity, 10))
        }
        val timeStr = when {
            !hasPerm -> activity.t("Allow access")
            tally == null -> activity.t("Loading…")
            else -> UsageMath.format(usedMin.coerceAtLeast(0L) * 60_000L)
        }
        hero.addView(TextView(activity).apply {
            text = timeStr
            setTextColor(p.fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (hasPerm && tally != null) 30f else 18f)
            typeface = LcdTextView.ratioLight(activity)
        })
        if (tally != null) {
            hero.addView(RatioSparkBarsView(activity, tally.buckets, p),
                LinearLayout.LayoutParams(0, Lcd.dp(activity, 36), 1f).apply { marginStart = Lcd.dp(activity, 16) })
        }
        box.addView(hero)

        val progress = if (hasPerm && usedMin >= 0) UsageGoals.progress(activity, usedMin) else 0f
        val barTrack = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 1f
            setBackgroundColor(p.divider)
        }
        if (progress > 0f) {
            barTrack.addView(View(activity).apply { setBackgroundColor(p.accent) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, progress.coerceIn(0.02f, 1f)))
        }
        box.addView(barTrack, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Lcd.dp(activity, 4)))

        if (!hasPerm) {
            box.addView(TextView(activity).apply {
                text = activity.t("Tap to enable usage stats · long-press for Wellbeing")
                setTextColor(p.tertiary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                typeface = LcdTextView.interLight(activity)
                setPadding(0, Lcd.dp(activity, 6), 0, 0)
            })
        }

        box.setOnClickListener {
            Sounds.key(activity)
            if (!hasPerm) UsageHelper.requestPermission(activity)
            else activity.startActivity(Intent(activity, WellbeingActivity::class.java))
        }
        box.setOnLongClickListener {
            Sounds.key(activity)
            activity.startActivity(Intent(activity, WellbeingActivity::class.java))
            true
        }
        return box
    }

    private fun buildMediaSection(): View? {
        val np = RatioMedia.current(activity) ?: return null
        val card = sectionContainer(18, 14)
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val info = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        info.addView(Lcd.sectionLabel(activity, p, activity.t("Now playing")))
        info.addView(TextView(activity).apply {
            text = "→ ${np.title}"
            setTextColor(p.fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = LcdTextView.interMedium(activity)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, Lcd.dp(activity, 4), 0, 0)
        })
        if (np.artist.isNotBlank()) {
            info.addView(TextView(activity).apply {
                text = np.artist
                setTextColor(p.dim)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = LcdTextView.interLight(activity)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, Lcd.dp(activity, 2), 0, 0)
            })
        }
        info.setOnClickListener {
            if (np.source == RatioMedia.Source.RADIO) activity.startActivity(Intent(activity, RadioActivity::class.java))
        }
        row.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        fun ctrl(kind: RatioIconKind, accent: Boolean = false, action: () -> Unit) = FrameLayout(activity).apply {
            addView(RatioIconView(activity, kind, if (accent) p.accentText else p.fg, if (accent) 20 else 16),
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            setOnClickListener {
                Sounds.key(activity)
                action()
                postDelayed({ renderRoot() }, 200)
            }
        }
        if (np.source != RatioMedia.Source.RADIO) {
            row.addView(ctrl(RatioIconKind.PREV) { RatioMedia.prev(activity, np) },
                LinearLayout.LayoutParams(Lcd.dp(activity, 34), Lcd.dp(activity, 34)))
        }
        row.addView(ctrl(if (np.isPlaying) RatioIconKind.PAUSE else RatioIconKind.PLAY, accent = true) { RatioMedia.togglePlay(activity, np) },
            LinearLayout.LayoutParams(Lcd.dp(activity, 38), Lcd.dp(activity, 38)))
        if (np.source != RatioMedia.Source.RADIO) {
            row.addView(ctrl(RatioIconKind.NEXT) { RatioMedia.next(activity, np) },
                LinearLayout.LayoutParams(Lcd.dp(activity, 34), Lcd.dp(activity, 34)))
        }
        card.addView(row)
        return card
    }

    private fun buildWeatherSection(): View {
        val box = sectionContainer(18, 16)
        val city = Weather.city(activity)
        val temp = Weather.currentTemp(activity)
        val unit = Weather.unit(activity)
        val code = Weather.currentCode(activity)
        val cond = Weather.currentCondition(activity)
        val days = Weather.days(activity)
        val hourly = Weather.hourlyTemps(activity)
        val hum = Weather.humidity(activity)
        val wind = Weather.windKmh(activity)
        val rain = Weather.rainChance(activity)

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(activity).apply {
            text = (if (weatherShowWeek) activity.t("Week") else activity.t("Today")) + " ↓"
            setTextColor(p.fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = LcdTextView.interSemibold(activity)
        })
        titleCol.addView(TextView(activity).apply {
            text = city ?: (cond ?: activity.t("Tap to set city"))
            setTextColor(p.dim)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = LcdTextView.interRegular(activity)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, Lcd.dp(activity, 2), 0, 0)
        })
        header.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val rightTemp = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        val tempRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        tempRow.addView(TextView(activity).apply {
            text = if (temp != null) "$temp°" else "--°"
            setTextColor(p.accentText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            typeface = LcdTextView.interSemibold(activity)
        })
        if (code != null) {
            tempRow.addView(RatioWeatherIconView(activity, code, p),
                LinearLayout.LayoutParams(Lcd.dp(activity, 28), Lcd.dp(activity, 28)).apply { marginStart = Lcd.dp(activity, 4) })
        }
        rightTemp.addView(tempRow)
        days.firstOrNull()?.let { today ->
            rightTemp.addView(TextView(activity).apply {
                text = "↑${today.max}°$unit ↓${today.min}°$unit"
                setTextColor(p.tertiary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                typeface = LcdTextView.interLight(activity)
            })
        }
        header.addView(rightTemp)
        box.addView(header)

        if (!weatherShowWeek && hourly.size >= 2) {
            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            box.addView(RatioWeatherCurveView(activity, hourly, hour, rain, wind, hum, weatherShowHumidity, p),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Lcd.dp(activity, 112)).apply {
                    topMargin = Lcd.dp(activity, 8)
                })
        } else if (days.isNotEmpty()) {
            val list = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, Lcd.dp(activity, 10), 0, Lcd.dp(activity, 4))
            }
            days.forEach { d ->
                list.addView(Lcd.row(activity, p, "${d.label.padEnd(7)}${d.text}", "${d.max}° / ${d.min}°"))
            }
            box.addView(list)
        }

        if (city != null) {
            val footer = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, Lcd.dp(activity, 10), 0, 0)
            }
            footer.addView(TextView(activity).apply {
                text = (if (weatherShowWeek) activity.t("Today") else activity.t("Week")) + " →"
                setTextColor(p.fg)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = LcdTextView.interMedium(activity)
                setPadding(0, Lcd.dp(activity, 4), Lcd.dp(activity, 12), Lcd.dp(activity, 4))
                setOnClickListener {
                    Sounds.key(activity)
                    weatherShowWeek = !weatherShowWeek
                    renderRoot()
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            val switchWrap = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setOnClickListener {
                    weatherShowHumidity = !weatherShowHumidity
                    Sounds.toggle(activity, weatherShowHumidity)
                    renderRoot()
                }
            }
            switchWrap.addView(RatioPillSwitchView(activity, weatherShowHumidity, p))
            switchWrap.addView(TextView(activity).apply {
                text = if (weatherShowHumidity) activity.t("hum") else "%"
                setTextColor(p.tertiary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                typeface = LcdTextView.interMedium(activity)
                setPadding(Lcd.dp(activity, 6), 0, 0, 0)
            })
            footer.addView(switchWrap)
            box.addView(footer)
        }

        box.setOnClickListener {
            if (city == null) activity.startActivity(Intent(activity, SettingsActivity::class.java))
            else Weather.refreshIfStale(activity) { renderRoot() }
        }
        return box
    }

    private fun buildTodaySection(): View? {
        val box = sectionContainer(28, 16)
        box.addView(Lcd.sectionLabel(activity, p, activity.t("Today")).apply { setPadding(0, 0, 0, Lcd.dp(activity, 6)) })

        var items = 0
        fun addRow(left: String, right: String, onClick: () -> Unit) {
            items++
            box.addView(Lcd.row(activity, p, left, right, onClick))
        }

        todayEvents().forEach { (t, title) -> addRow("$t  $title", ">") { open(CalendarActivity::class.java) } }
        if (!calendarAllowed()) {
            addRow(activity.t("Show calendar events"), activity.t("allow >")) {
                activity.requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), REQ_CALENDAR)
            }
        }
        val alarm = (activity.getSystemService(Context.ALARM_SERVICE) as AlarmManager).nextAlarmClock?.triggerTime
        if (alarm != null) {
            val label = SimpleDateFormat("EEE HH:mm", I18n.locale(activity)).format(Date(alarm))
            addRow(activity.t("Next alarm"), "$label >") { SystemApps.alarms(activity) }
        }
        if (NotifyService.enabled(activity)) {
            val n = NotifyService.list(activity).size
            if (n > 0) addRow(if (n == 1) activity.t("1 notification") else activity.t("{0} notifications", n), ">") { pager?.snapToPage(0, animate = true) }
        }
        if (Focus.guarded(activity).isNotEmpty()) {
            val ms = Focus.streak(activity)
            addRow(activity.t("Focus Lv{0} · {1}", FocusMath.level(ms), FocusMath.duration(ms)), ">") { open(FocusAppsActivity::class.java) }
        }
        habitsSummary()?.let { addRow(it, ">") { open(HabitsActivity::class.java) } }
        oldDays()?.let { addRow(it, ">") { open(CalendarActivity::class.java) } }
        if (items == 0) {
            box.addView(TextView(activity).apply {
                text = activity.t("Nothing planned today")
                setTextColor(p.dim)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = LcdTextView.interLight(activity)
            })
        }
        return box
    }

    private fun buildNotesSection(): View {
        val box = sectionContainer(28, 16)
        box.addView(Lcd.sectionLabel(activity, p, activity.t("Notes")).apply { setPadding(0, 0, 0, Lcd.dp(activity, 8)) })

        val prefs = activity.getSharedPreferences("mini_apps", Context.MODE_PRIVATE)
        val notes = runCatching { JSONArray(prefs.getString("notes", "[]")) }.getOrDefault(JSONArray())
        val count = minOf(3, notes.length())
        for (idx in (notes.length() - 1) downTo (notes.length() - count).coerceAtLeast(0)) {
            val firstLine = notes.optString(idx).lineSequence().firstOrNull()?.trim().orEmpty().ifEmpty { activity.t("(empty)") }
            box.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = Lcd.tileBg(activity, p, 8f)
                setPadding(Lcd.dp(activity, 12), Lcd.dp(activity, 9), Lcd.dp(activity, 12), Lcd.dp(activity, 9))
                addView(TextView(activity).apply {
                    text = firstLine
                    setTextColor(p.fg)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    typeface = LcdTextView.interLight(activity)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                setOnClickListener { open(NotesActivity::class.java) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = Lcd.dp(activity, 6)
            })
        }

        val addRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Lcd.dp(activity, 4), 0, 0)
        }
        val input = EditText(activity).apply {
            hint = activity.t("Write a note…")
            setSingleLine()
            typeface = LcdTextView.interLight(activity)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(p.fg)
            setHintTextColor(p.tertiary)
            background = Lcd.tileBg(activity, p, 18f)
            setPadding(Lcd.dp(activity, 14), Lcd.dp(activity, 8), Lcd.dp(activity, 14), Lcd.dp(activity, 8))
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        fun commitNote() {
            val txt = input.text.toString().trim()
            if (txt.isEmpty()) return
            notes.put(txt)
            prefs.edit().putString("notes", notes.toString()).apply()
            renderRoot()
        }
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { commitNote(); true } else false
        }
        addRow.addView(input, LinearLayout.LayoutParams(0, Lcd.dp(activity, 38), 1f))
        addRow.addView(TextView(activity).apply {
            text = "+"
            setTextColor(p.onAccent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = LcdTextView.interMedium(activity)
            gravity = Gravity.CENTER
            background = Lcd.tileBg(activity, p, 19f, filled = true)
            setOnClickListener { Sounds.key(activity); commitNote() }
        }, LinearLayout.LayoutParams(Lcd.dp(activity, 38), Lcd.dp(activity, 38)).apply {
            marginStart = Lcd.dp(activity, 8)
        })
        box.addView(addRow)
        return box
    }

    private fun buildTogglesSection(): View {
        val box = sectionContainer(28, 16)
        box.addView(Lcd.sectionLabel(activity, p, activity.t("Quick toggles")).apply { setPadding(0, 0, 0, Lcd.dp(activity, 10)) })

        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        fun toggle(label: String, active: Boolean, directToggle: Boolean = false, onClick: () -> Unit): TextView = TextView(activity).apply {
            text = label
            setTextColor(if (active) p.onAccent else p.fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = LcdTextView.interMedium(activity)
            gravity = Gravity.CENTER
            background = Lcd.tileBg(activity, p, 10f, filled = active)
            setOnClickListener {
                if (directToggle) Sounds.toggle(activity, !active) else Sounds.key(activity)
                onClick()
            }
        }
        val m = Lcd.dp(activity, 4)
        row.addView(toggle("WiFi", RatioToggles.isWifiOn(activity)) { RatioToggles.toggleWifi(activity) },
            LinearLayout.LayoutParams(0, Lcd.dp(activity, 36), 1f).apply { marginEnd = m })
        row.addView(toggle("BT", RatioToggles.isBluetoothOn(activity)) { RatioToggles.toggleBluetooth(activity) },
            LinearLayout.LayoutParams(0, Lcd.dp(activity, 36), 1f).apply { marginStart = m; marginEnd = m })
        row.addView(toggle(activity.t("Flash"), RatioToggles.flashOn, directToggle = true) { RatioToggles.toggleFlash(activity) { renderRoot() } },
            LinearLayout.LayoutParams(0, Lcd.dp(activity, 36), 1f).apply { marginStart = m; marginEnd = m })
        row.addView(toggle(activity.t("DND"), RatioToggles.isDndOn(activity), directToggle = NotifyService.connected()) { RatioToggles.toggleDnd(activity) { renderRoot() } },
            LinearLayout.LayoutParams(0, Lcd.dp(activity, 36), 1f).apply { marginStart = m })

        box.addView(row)
        return box
    }

    private fun buildSuggestionsSection(badges: Map<String, Int>): View? {
        if (!UsageHelper.hasPermission(activity)) return null
        UsageHelper.refreshSuggestedAsync(activity, 4) { renderRoot() }
        val pkgs = UsageHelper.peekSuggested(activity)
        if (pkgs.isEmpty()) return null
        val byPkg = apps.associateBy { it.pkg }
        val suggested = pkgs.mapNotNull { byPkg[it] }
        if (suggested.isEmpty()) return null

        val box = sectionContainer(28, 16)
        box.addView(Lcd.sectionLabel(activity, p, activity.t("Suggested apps")).apply { setPadding(0, 0, 0, Lcd.dp(activity, 10)) })

        val grid = GridLayout(activity).apply { columnCount = 4 }
        suggested.forEachIndexed { idx, app ->
            val tile = RatioAppTiles.buildTile(activity, app, p, emptyList(), badgeCount = badges[app.pkg] ?: 0) { renderRoot(); tilesView?.update(apps) }
            grid.addView(tile, GridLayout.LayoutParams().apply {
                width = 0
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                columnSpec = GridLayout.spec(idx % 4, 1f)
                val m = Lcd.dp(activity, 3)
                setMargins(m, 0, m, 0)
            })
        }
        box.addView(grid)
        return box
    }

    private fun buildPomodoroSection(): View {
        val box = sectionContainer(28, 16)
        box.addView(Lcd.sectionLabel(activity, p, "Pomodoro").apply { setPadding(0, 0, 0, Lcd.dp(activity, 8)) })

        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val left = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val phase = TextView(activity).apply {
            text = pomPhase()
            setTextColor(p.tertiary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = LcdTextView.interMedium(activity)
            letterSpacing = 0.15f
        }
        pomPhaseView = phase
        val time = TextView(activity).apply {
            text = PomodoroMath.formatRemaining(Pomodoro.remainingMs(activity))
            setTextColor(p.fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            typeface = LcdTextView.ratioLight(activity)
        }
        pomTimeView = time
        left.addView(phase)
        left.addView(time)
        row.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        fun btn(label: String, filled: Boolean, onClick: () -> Unit) = TextView(activity).apply {
            text = label
            setTextColor(if (filled) p.onAccent else p.fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = LcdTextView.interMedium(activity)
            gravity = Gravity.CENTER
            background = Lcd.tileBg(activity, p, 16f, filled = filled)
            setPadding(Lcd.dp(activity, 14), Lcd.dp(activity, 8), Lcd.dp(activity, 14), Lcd.dp(activity, 8))
            setOnClickListener { Sounds.key(activity); onClick(); renderRoot() }
        }
        val toggleBtn = btn(pomAction(), true) {
            Pomodoro.toggle(activity)
            onClockRateChanged?.invoke()
        }
        pomBtnView = toggleBtn
        row.addView(toggleBtn)
        row.addView(btn(activity.t("Reset"), false) {
            Pomodoro.reset(activity)
            onClockRateChanged?.invoke()
        },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = Lcd.dp(activity, 8)
            })
        box.addView(row)
        return box
    }

    private fun buildPinsSection(badges: Map<String, Int>): View? {
        val byPkg = apps.associateBy { it.pkg }
        val tiles = ThemeManager.home(activity).mapNotNull { item ->
            val inside = item.apps.mapNotNull { byPkg[it] }
            when {
                inside.isEmpty() -> null
                item.folder == null -> pinTile(inside.first(), badges)
                else -> RatioAppTiles.buildFolderTile(activity, item.folder, inside, p, inside.sumOf { badges[it.pkg] ?: 0 }).apply {
                    setOnClickListener { Sounds.key(activity); openFolder(item.folder, inside, badges) }
                    setOnLongClickListener { HomeFolders.menu(activity, item.folder, apps) { renderRoot() }; true }
                }
            }
        }
        if (tiles.isEmpty()) return null

        val box = sectionContainer(28, 16)
        box.addView(Lcd.sectionLabel(activity, p, activity.t("Pinned apps")).apply { setPadding(0, 0, 0, Lcd.dp(activity, 10)) })
        box.addView(tileGrid(tiles))
        return box
    }

    /** Runs [done] when the app opens or its menu changes something. */
    private fun pinTile(app: AppInfo, badges: Map<String, Int>, done: () -> Unit = {}) =
        RatioAppTiles.buildTile(activity, app, p, emptyList(), badges[app.pkg] ?: 0, onOpen = done) { done(); renderRoot(); tilesView?.update(apps) }

    private fun tileGrid(tiles: List<View>): GridLayout {
        val cols = RatioPrefs.tilesColumns(activity)
        val grid = GridLayout(activity).apply { columnCount = cols }
        // blanks fill the first row, so a few tiles are not stretched over it
        (tiles + List((cols - tiles.size).coerceAtLeast(0)) { View(activity) }).forEachIndexed { idx, tile ->
            grid.addView(tile, GridLayout.LayoutParams().apply {
                width = 0
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                columnSpec = GridLayout.spec(idx % cols, 1f)
                val m = Lcd.dp(activity, 3)
                setMargins(m, m, m, m)
            })
        }
        return grid
    }

    private fun openFolder(name: String, inside: List<AppInfo>, badges: Map<String, Int>) {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val box = Lcd.box(activity, p, null)
        val top = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, Lcd.dp(activity, 10))
        }
        top.addView(Lcd.sectionLabel(activity, p, name), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(Lcd.text(activity, activity.t("Edit"), 13f, p.dim).apply {
            val pad = Lcd.dp(activity, 8)
            setPadding(pad, pad, pad, pad)
            setOnClickListener { Sounds.key(activity); dialog.dismiss(); HomeFolders.menu(activity, name, apps) { renderRoot() } }
        })
        box.addView(top)
        box.addView(ScrollView(activity).apply { addView(tileGrid(inside.map { pinTile(it, badges) { dialog.dismiss() } })) })
        dialog.setContentView(box)
        dialog.window?.setBackgroundDrawable(ColorDrawable(0))
        dialog.window?.setLayout(activity.resources.displayMetrics.widthPixels - Lcd.dp(activity, 32), ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.show()
    }

    private fun renderQuickChips() {
        val row = chipsRow ?: return
        row.removeAllViews()
        val items = listOf(
            "notes" to { open(NotesActivity::class.java) },
            "timer" to { SystemApps.timers(activity) },
            "radio" to { open(RadioActivity::class.java) },
            "pomodoro" to {
                Pomodoro.toggle(activity)
                onClockRateChanged?.invoke()
                renderRoot()
            },
            "wellbeing" to { open(WellbeingActivity::class.java) }
        )
        items.forEachIndexed { i, (label, action) ->
            val chip = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    cornerRadius = Lcd.dpF(activity, 16f)
                    setColor(p.card)
                    setStroke(maxOf(1, Lcd.dpF(activity, 0.75f).toInt()), p.divider)
                }
                setPadding(Lcd.dp(activity, 10), Lcd.dp(activity, 6), Lcd.dp(activity, 12), Lcd.dp(activity, 6))
                setOnClickListener { Sounds.key(activity); action() }
            }
            chip.addView(View(activity).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (label == "pomodoro" && Pomodoro.isRunning(activity)) p.accent else p.fg)
                }
            }, LinearLayout.LayoutParams(Lcd.dp(activity, 6), Lcd.dp(activity, 6)).apply { marginEnd = Lcd.dp(activity, 7) })
            chip.addView(TextView(activity).apply {
                text = activity.t(label.replaceFirstChar { it.uppercase() }).lowercase()
                setTextColor(p.fg)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = LcdTextView.interRegular(activity)
            })
            row.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (i > 0) marginStart = Lcd.dp(activity, 6)
            })
        }
    }

    private fun renderDock(badges: Map<String, Int> = BadgeCounts.snapshot(activity)) {
        val dock = dockRow ?: return
        dock.removeAllViews()
        dock.background = Lcd.pillBg(activity, p)
        dock.clipChildren = false
        dock.clipToPadding = false

        val dockApps = RatioPrefs.resolvedDock(activity, apps)
        dockApps.forEach { app ->
            val badge = badges[app.pkg] ?: 0
            val item = FrameLayout(activity).apply {
                clipChildren = false
                clipToPadding = false
                contentDescription = if (badge > 0) "${app.label} ($badge)" else app.label
                setOnClickListener { Sounds.key(activity); Launch.open(activity, app) }
                setOnLongClickListener {
                    RatioAppTiles.showMenu(activity, app, emptyList()) { renderRoot(); tilesView?.update(apps) }
                    true
                }
            }
            item.addView(RatioAppTiles.buildIconView(activity, app, p, 24),
                FrameLayout.LayoutParams(Lcd.dp(activity, 24), Lcd.dp(activity, 24), Gravity.CENTER))
            if (badge > 0) {
                item.addView(
                    RatioAppTiles.buildBadgePill(activity, p, badge, p.dockBg),
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                        topMargin = Lcd.dp(activity, 3)
                        marginEnd = Lcd.dp(activity, 2)
                    }
                )
            }
            dock.addView(item, LinearLayout.LayoutParams(Lcd.dp(activity, 44), Lcd.dp(activity, 44)))
        }

        // Crisp 9-dot Apps grid button (Nothing/Ratio style)
        dock.addView(FrameLayout(activity).apply {
            contentDescription = activity.t("Apps")
            addView(RatioIconView(activity, RatioIconKind.APPS_DOTS, p.fg, 20),
                FrameLayout.LayoutParams(Lcd.dp(activity, 20), Lcd.dp(activity, 20), Gravity.CENTER))
            setOnClickListener { Sounds.key(activity); pager?.snapToPage(rootIndex + 1, animate = true) }
            setOnLongClickListener { open(SettingsActivity::class.java); true }
        }, LinearLayout.LayoutParams(Lcd.dp(activity, 40), Lcd.dp(activity, 44)))

        // Quick Search icon -> opens Tiles with keyboard
        dock.addView(FrameLayout(activity).apply {
            contentDescription = activity.t("Search apps")
            addView(RatioIconView(activity, RatioIconKind.SEARCH, p.dim, 18),
                FrameLayout.LayoutParams(Lcd.dp(activity, 18), Lcd.dp(activity, 18), Gravity.CENTER))
            setOnClickListener {
                Sounds.key(activity)
                pager?.snapToPage(rootIndex + 1, animate = true)
                tilesView?.focusSearch()
            }
        }, LinearLayout.LayoutParams(Lcd.dp(activity, 36), Lcd.dp(activity, 44)))

        // Settings icon
        dock.addView(FrameLayout(activity).apply {
            contentDescription = activity.t("Settings")
            addView(RatioIconView(activity, RatioIconKind.SETTINGS, p.dim, 18),
                FrameLayout.LayoutParams(Lcd.dp(activity, 18), Lcd.dp(activity, 18), Gravity.CENTER))
            setOnClickListener { open(SettingsActivity::class.java) }
        }, LinearLayout.LayoutParams(Lcd.dp(activity, 36), Lcd.dp(activity, 44)))
    }

    private fun open(cls: Class<out Activity>) {
        Sounds.key(activity)
        activity.startActivity(Intent(activity, cls))
    }

    private fun calendarAllowed() =
        activity.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    private fun todayEvents(): List<Pair<String, String>> {
        if (!calendarAllowed()) return emptyList()
        val now = System.currentTimeMillis()
        if (now - cachedEventsAt >= 30_000L) {
            cachedEventsAt = now
            val app = activity.applicationContext
            Net.async({ queryTodayEvents(app) }) { r ->
                r.getOrNull()?.let { fresh ->
                    if (fresh != cachedEvents) {
                        cachedEvents = fresh
                        renderRoot()
                    }
                }
            }
        }
        return cachedEvents
    }

    private fun queryTodayEvents(c: Context): List<Pair<String, String>> {
        val now = System.currentTimeMillis()
        val end = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59)
        }.timeInMillis
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(now.toString()).appendPath(end.toString()).build()
        val cols = arrayOf(CalendarContract.Instances.BEGIN, CalendarContract.Instances.TITLE, CalendarContract.Instances.ALL_DAY)
        return runCatching {
            val out = mutableListOf<Pair<String, String>>()
            c.contentResolver.query(uri, cols, null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { cur ->
                while (cur.moveToNext() && out.size < 3) {
                    val allDay = cur.getInt(2) != 0
                    val time = if (allDay) c.t("all day") else SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(cur.getLong(0)))
                    out += time to (cur.getString(1) ?: c.t("(no title)")).take(24)
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun habitsSummary(): String? {
        val raw = activity.getSharedPreferences("mini_apps", Context.MODE_PRIVATE).getString("habits", null) ?: return null
        return runCatching {
            val a = JSONArray(raw)
            if (a.length() == 0) return null
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            var done = 0
            for (i in 0 until a.length()) {
                val days = a.getJSONObject(i).optJSONArray("days") ?: continue
                if ((0 until days.length()).any { days.getString(it) == today }) done++
            }
            activity.t("Habits: {0}/{1} done", done, a.length())
        }.getOrNull()
    }

    /** Dates of the retired Days app that still wait to be moved to the calendar. */
    private fun oldDays(): String? {
        val raw = activity.getSharedPreferences("mini_apps", Context.MODE_PRIVATE).getString("days", null) ?: return null
        val n = runCatching { JSONArray(raw).length() }.getOrDefault(0)
        return if (n > 0) activity.t("Dates to move to Calendar: {0}", n) else null
    }

    private companion object {
        const val REQ_CALENDAR = 1
    }
}
