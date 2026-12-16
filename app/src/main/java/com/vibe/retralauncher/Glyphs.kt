package com.vibe.retralauncher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/** Hand-drawn 12x12 pixel glyphs used instead of the apps' own icons. */
object Glyphs {
    const val SIZE = 12

    private val art: Map<String, Array<String>> = mapOf(
        "torch" to arrayOf(
            "...######...",
            "..########..",
            "..#......#..",
            "...#....#...",
            "....#..#....",
            "....####....",
            "....#..#....",
            "....#..#....",
            "....####....",
            "....####....",
            "....####....",
            "............"
        ),
        "bell" to arrayOf(
            ".....##.....",
            "....####....",
            "...######...",
            "..########..",
            "..########..",
            "..########..",
            "..########..",
            ".##########.",
            "############",
            "............",
            ".....##.....",
            "............"
        ),
        "phone" to arrayOf(
            "............",
            ".##########.",
            "############",
            "###......###",
            "##..####..##",
            "...######...",
            "..########..",
            "..#.#..#.#..",
            "..########..",
            "..#.#..#.#..",
            "..########..",
            "............"
        ),
        "message" to arrayOf(
            "............",
            "############",
            "#..........#",
            "#.########.#",
            "#..........#",
            "#.######...#",
            "#..........#",
            "############",
            ".##.........",
            ".#..........",
            "#...........",
            "............"
        ),
        "camera" to arrayOf(
            "............",
            "....####....",
            "############",
            "#..........#",
            "#...####...#",
            "#..#....#..#",
            "#..#....#..#",
            "#..#....#..#",
            "#...####...#",
            "#..........#",
            "############",
            "............"
        ),
        "map" to arrayOf(
            "....####....",
            "...######...",
            "..###..###..",
            "..##....##..",
            "..###..###..",
            "...######...",
            "....####....",
            ".....##.....",
            ".....##.....",
            "............",
            "..########..",
            "............"
        ),
        "mail" to arrayOf(
            "............",
            "............",
            "############",
            "##........##",
            "#.#......#.#",
            "#..#....#..#",
            "#...#..#...#",
            "#....##....#",
            "#..........#",
            "############",
            "............",
            "............"
        ),
        "calendar" to arrayOf(
            "..#......#..",
            "############",
            "############",
            "#..........#",
            "#.##.##.##.#",
            "#.##.##.##.#",
            "#..........#",
            "#.##.##.##.#",
            "#.##.##.##.#",
            "#..........#",
            "############",
            "............"
        ),
        "clock" to arrayOf(
            "...######...",
            "..#......#..",
            ".#...##...#.",
            "#....##....#",
            "#....##....#",
            "#....#####.#",
            "#....#####.#",
            "#..........#",
            ".#........#.",
            "..#......#..",
            "...######...",
            "............"
        ),
        "photos" to arrayOf(
            "############",
            "#..........#",
            "#.##.......#",
            "#.##.......#",
            "#..........#",
            "#......#...#",
            "#.....###..#",
            "#..#.#####.#",
            "#.##########",
            "############",
            "............",
            "............"
        ),
        "browser" to arrayOf(
            "...######...",
            "..#..##..#..",
            ".#..#..#..#.",
            "############",
            "#...#..#...#",
            "#...#..#...#",
            "#...#..#...#",
            "############",
            ".#..#..#..#.",
            "..#..##..#..",
            "...######...",
            "............"
        ),
        "music" to arrayOf(
            "....########",
            "....########",
            "....#......#",
            "....#......#",
            "....#......#",
            "....#......#",
            "....#...####",
            "..###..#####",
            ".####..#####",
            ".####...###.",
            "..##........",
            "............"
        ),
        "video" to arrayOf(
            "............",
            "############",
            "#..........#",
            "#...##.....#",
            "#...####...#",
            "#...######.#",
            "#...####...#",
            "#...##.....#",
            "#..........#",
            "############",
            "............",
            "............"
        ),
        "contacts" to arrayOf(
            "....####....",
            "...######...",
            "...######...",
            "...######...",
            "....####....",
            "............",
            "..########..",
            ".##########.",
            "############",
            "############",
            "############",
            "............"
        ),
        "files" to arrayOf(
            ".#######....",
            ".#.....##...",
            ".#.....#.#..",
            ".#.....####.",
            ".#........#.",
            ".#.######.#.",
            ".#........#.",
            ".#.######.#.",
            ".#........#.",
            ".#.######.#.",
            ".##########.",
            "............"
        ),
        "notes" to arrayOf(
            "..########..",
            "..#......#..",
            "..#.####.#..",
            "..#......#..",
            "..#.####.#..",
            "..#......#..",
            "..#.####.#..",
            "..#......#..",
            "..#.###..#..",
            "..#......#..",
            "..########..",
            "............"
        ),
        "settings" to arrayOf(
            ".....##.....",
            "..#..##..#..",
            ".##########.",
            "..###..###..",
            "..##....##..",
            "####....####",
            "####....####",
            "..##....##..",
            "..###..###..",
            ".##########.",
            "..#..##..#..",
            ".....##....."
        ),
        "calculator" to arrayOf(
            ".##########.",
            ".#........#.",
            ".#.######.#.",
            ".#.######.#.",
            ".#........#.",
            ".#.##.##..#.",
            ".#........#.",
            ".#.##.##..#.",
            ".#........#.",
            ".#.##.##..#.",
            ".##########.",
            "............"
        ),
        "store" to arrayOf(
            "....####....",
            "...#....#...",
            "...#....#...",
            "############",
            "#..........#",
            "#..#....#..#",
            "#..........#",
            "#..........#",
            "#..........#",
            "#..........#",
            "############",
            "............"
        ),
        "checklist" to arrayOf(
            "............",
            "###.........",
            "#.#.#######.",
            "###.........",
            "............",
            "###.........",
            "#.#.#######.",
            "###.........",
            "............",
            "###.........",
            "#.#.#######.",
            "###........."
        ),
        "habits" to arrayOf(
            "............",
            "###.###.###.",
            "#.#.###.#.#.",
            "###.###.###.",
            "............",
            "###.###.###.",
            "###.#.#.###.",
            "###.###.###.",
            "............",
            "###.###.###.",
            "#.#.###.###.",
            "###.###.###."
        ),
        "converter" to arrayOf(
            "............",
            "........#...",
            "........##..",
            "###########.",
            "........##..",
            "........#...",
            "...#........",
            "..##........",
            ".###########",
            "..##........",
            "...#........",
            "............"
        ),
        "timer" to arrayOf(
            "############",
            ".#........#.",
            "..#......#..",
            "...#....#...",
            "....#..#....",
            ".....##.....",
            ".....##.....",
            "....#..#....",
            "...#.##.#...",
            "..#.####.#..",
            ".##########.",
            "############"
        ),
        "days" to arrayOf(
            ".#..........",
            ".########...",
            ".#########..",
            ".##########.",
            ".#########..",
            ".########...",
            ".#..........",
            ".#..........",
            ".#..........",
            ".#..........",
            "###.........",
            "............"
        ),
        "currency" to arrayOf(
            ".....##.....",
            "...######...",
            "..##.##.##..",
            "..##.##.....",
            "..##.##.....",
            "...######...",
            ".....##.##..",
            ".....##.##..",
            "..##.##.##..",
            "...######...",
            ".....##.....",
            "............"
        ),
        "insights" to arrayOf(
            "............",
            ".###....###.",
            "#####..#####",
            "############",
            "############",
            "############",
            ".##########.",
            "..########..",
            "...######...",
            "....####....",
            ".....##.....",
            "............"
        ),
        "app" to arrayOf(
            "............",
            ".####..####.",
            ".####..####.",
            ".####..####.",
            ".####..####.",
            "............",
            "............",
            ".####..####.",
            ".####..####.",
            ".####..####.",
            ".####..####.",
            "............"
        )
    )

    /** First match wins, so more specific keywords come first. */
    private val rules: List<Pair<String, List<String>>> = listOf(
        "checklist" to listOf("liliput.checklist"),
        "habits" to listOf("liliput.habits"),
        "converter" to listOf("liliput.converter"),
        "timer" to listOf("liliput.timer"),
        "days" to listOf("liliput.days"),
        "currency" to listOf("liliput.currency"),
        "insights" to listOf("liliput.insights"),
        "browser" to listOf("liliput.freenet", "liliput.web"),
        "message" to listOf("liliput.radica"),
        "calendar" to listOf("liliput.orto"),
        "torch" to listOf("liliput.torch", "flashlight", "torch"),
        "bell" to listOf("liliput.notifications"),
        "message" to listOf("liliput.chats"),
        "music" to listOf("liliput.ringtones"),
        "music" to listOf("music", "spotify", "podcast", "radio", "soundcloud", "deezer"),
        "video" to listOf("youtube", "video", "netflix", "twitch", "vlc"),
        "phone" to listOf("dialer", "phone"),
        "message" to listOf("messag", "sms", "mms", "whatsapp", "telegram", "signal", "chat"),
        "camera" to listOf("camera"),
        "map" to listOf("maps", "waze", "navigation"),
        "mail" to listOf("mail", "android.gm", "outlook", "proton"),
        "calendar" to listOf("calendar"),
        "clock" to listOf("clock", "alarm"),
        "photos" to listOf("photo", "gallery"),
        "browser" to listOf("chrome", "browser", "firefox", "brave", "opera", "duckduckgo"),
        "contacts" to listOf("contacts", "people"),
        "files" to listOf("files", "documents", "drive", "filemanager", "download"),
        "notes" to listOf("notes", "keep", "note"),
        "settings" to listOf("settings"),
        "calculator" to listOf("calculator"),
        "store" to listOf("vending", "store", "market", "shop"),
        "browser" to listOf(WebApps.PREFIX) // other saved sites
    )

    init {
        art.forEach { (name, rows) ->
            require(rows.size == SIZE && rows.all { it.length == SIZE }) { "glyph $name is not ${SIZE}x$SIZE" }
        }
    }

    fun forApp(label: String, pkg: String): Array<String> {
        val hay = "$pkg ${label.lowercase()}"
        val name = rules.firstOrNull { (_, keys) -> keys.any { hay.contains(it) } }?.first ?: "app"
        return art.getValue(name)
    }
}

/** Draws a glyph as crisp square pixels scaled to the view size. */
class GlyphView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val paint = Paint().apply { color = Color.BLACK }
    private var rows: Array<String> = emptyArray()

    fun set(glyph: Array<String>, color: Int) {
        rows = glyph
        paint.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cell = minOf(width, height) / Glyphs.SIZE.toFloat()
        val ox = (width - cell * Glyphs.SIZE) / 2f
        val oy = (height - cell * Glyphs.SIZE) / 2f
        rows.forEachIndexed { y, row ->
            row.forEachIndexed { x, c ->
                if (c == '#') canvas.drawRect(ox + x * cell, oy + y * cell, ox + (x + 1) * cell, oy + (y + 1) * cell, paint)
            }
        }
    }
}
