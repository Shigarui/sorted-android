package com.shigarui.sorted.games

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Collection report: one HTML page listing the games in a ROMs folder's console subfolders, with a search box,
 * a console filter, and a switch that shows only games you have on more than one console.
 */
object GameCollection {
    data class Game(val title: String, val key: String, val console: String, val file: String, val size: Long, val regions: String)

    data class Report(val games: List<Game>, val consoles: List<Pair<String, Int>>, val multi: Map<String, List<String>>)

    /** Scans [root]: each subfolder is a console (by its name, or by what's inside); loose games count too. */
    fun scan(root: File): Report {
        val games = ArrayList<Game>()
        val dirs = (root.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }?.toList() ?: emptyList()) + root
        for (d in dirs) {
            val files = GameDupes.gameFiles(d, subfolders = d != root)
            if (files.isEmpty()) continue
            val byName = Console.byFolder(d.name)
            for (f in files) {
                val console = byName ?: consoleOf(f)
                val consoleLabel = console?.label ?: if (d == root) "Unknown console" else d.name
                val base = f.nameWithoutExtension
                val title = GameNames.title(base).ifBlank { base }
                games += Game(title, GameNames.key(base), consoleLabel, f.name, f.length(), GameNames.regions(base).joinToString(", ") { it.replaceFirstChar(Char::uppercase) })
            }
        }
        // Versions of one game on one console count once
        val unique = games.distinctBy { it.key + "|" + it.console }
        val consoles = unique.groupingBy { it.console }.eachCount().toList().sortedByDescending { it.second }
        val multi = unique.groupBy { it.key }.filter { (k, v) -> k.isNotEmpty() && v.map { it.console }.distinct().size > 1 }
            .mapValues { (_, v) -> v.map { it.console }.distinct().sorted() }
        return Report(games.sortedWith(compareBy({ it.title.lowercase() }, { it.console })), consoles, multi)
    }

    /** The console of one file: by extension, by the main file inside a zip/7z, or by looking inside. */
    private fun consoleOf(f: File): Console? {
        val ext = f.extension.lowercase()
        if (ext in Console.ARCHIVE_EXTS) {
            val inner = runCatching { RomHash.source(f)?.innerName }.getOrNull() ?: return null
            Console.byExt(inner.substringAfterLast('.', "").lowercase())?.let { return it }
            // A .bin inside: a game file with the same name next to the archive tells us
            return f.parentFile?.listFiles()?.firstOrNull { it != f && it.nameWithoutExtension == f.nameWithoutExtension && it.extension.lowercase() !in Console.ARCHIVE_EXTS }
                ?.let { Console.byExt(it.extension.lowercase()) ?: runCatching { Console.detect(it) }.getOrNull() }
        }
        return Console.byExt(ext) ?: runCatching { Console.detect(f) }.getOrNull()
    }

    fun html(report: Report, rootName: String, now: Date = Date()): String {
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(now)
        val sb = StringBuilder()
        sb.append("""<!DOCTYPE html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Game collection · ${esc(rootName)}</title>
<style>
:root{color-scheme:light dark;--bg:#14161a;--fg:#e8e6e3;--dim:#9aa0a6;--line:#2a2e35;--acc:#e5b567}
@media (prefers-color-scheme:light){:root{--bg:#fafafa;--fg:#1d1d1f;--dim:#5f6368;--line:#ddd;--acc:#a8741a}}
body{margin:0;font:14px/1.45 system-ui,sans-serif;background:var(--bg);color:var(--fg)}
header{position:sticky;top:0;background:var(--bg);padding:12px 16px;border-bottom:1px solid var(--line)}
h1{font-size:18px;margin:0 0 4px} .dim{color:var(--dim)} .controls{display:flex;gap:8px;flex-wrap:wrap;margin-top:8px}
input,select{font:inherit;padding:6px 8px;border:1px solid var(--line);border-radius:8px;background:transparent;color:var(--fg)}
input[type=search]{flex:1;min-width:180px} label{display:flex;align-items:center;gap:6px}
table{border-collapse:collapse;width:100%} th,td{text-align:left;padding:6px 16px;border-bottom:1px solid var(--line)}
th{font-weight:600;color:var(--dim);font-size:12px} td.n{text-align:right;font-variant-numeric:tabular-nums;color:var(--dim)}
.multi{color:var(--acc);font-size:12px}
</style></head><body><header>
<h1>${esc(rootName)}</h1>
<div class="dim">${report.games.size} files · ${report.consoles.size} consoles · ${report.multi.size} games on more than one console · $date</div>
<div class="controls"><input type="search" id="q" placeholder="Search games" autofocus>
<select id="c"><option value="">All consoles</option>""")
        report.consoles.forEach { (c, n) -> sb.append("<option value=\"${esc(c)}\">${esc(c)} ($n)</option>") }
        sb.append("""</select><label><input type="checkbox" id="m"> On more than one console</label></div></header>
<table><thead><tr><th>Game</th><th>Console</th><th>Region</th><th>File</th><th style="text-align:right">Size</th></tr></thead><tbody id="t">""")
        for (g in report.games) {
            val others = report.multi[g.key]
            sb.append("<tr data-c=\"${esc(g.console)}\" data-m=\"${if (others != null) 1 else 0}\"><td>${esc(g.title)}")
            if (others != null) sb.append("<div class=\"multi\">Also on: ${esc(others.filter { it != g.console }.joinToString(", "))}</div>")
            sb.append("</td><td>${esc(g.console)}</td><td>${esc(g.regions)}</td><td class=\"dim\">${esc(g.file)}</td><td class=\"n\">${size(g.size)}</td></tr>\n")
        }
        sb.append("""</tbody></table>
<script>
const q=document.getElementById('q'),c=document.getElementById('c'),m=document.getElementById('m'),rows=[...document.querySelectorAll('#t tr')];
const fold=s=>s.normalize('NFD').replace(/[̀-ͯ]/g,'').toLowerCase();
function f(){const t=fold(q.value),cv=c.value,mv=m.checked;for(const r of rows){const ok=(!t||fold(r.textContent).includes(t))&&(!cv||r.dataset.c===cv)&&(!mv||r.dataset.m==='1');r.style.display=ok?'':'none'}}
[q,c,m].forEach(e=>e.addEventListener('input',f));
</script></body></html>
""")
        return sb.toString()
    }

    private fun size(b: Long): String = when {
        b >= 1L shl 30 -> "%.1f GB".format(b / (1024.0 * 1024 * 1024))
        b >= 1L shl 20 -> "%.1f MB".format(b / (1024.0 * 1024))
        else -> "%d KB".format((b + 1023) / 1024)
    }

    fun esc(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
