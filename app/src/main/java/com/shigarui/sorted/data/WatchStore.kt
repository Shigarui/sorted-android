package com.shigarui.sorted.data

import android.content.Context
import android.content.SharedPreferences
import com.shigarui.sorted.games.AppFeeds.Channel
import com.shigarui.sorted.games.WatchImport
import com.shigarui.sorted.storage.AppUpdates

internal object WatchStore {
    fun rowKey(id: String, channel: Channel) = "${channel.name}:$id"
    private val keys = listOf(
        "channel filter invert pin skip importPkg pinnedPackage code codeKey codeAsset archived success release seen alert failure latestKey skippedNewer failCount minAgeDays manifestPkg manifestKey manifestCode manifestName manifestAsset manifestRetry tried".split(" ") +
            Channel.entries.map { "variant:" + it.name } + "",
        listOf("", "sign"), listOf("data", "paths", "last")
    )
    fun changes(index: Int, snapshot: Map<String, *>, old: Map<String, Channel>, next: Map<String, Channel>): Map<String, Any?> {
        val patch = mutableMapOf<String, Any?>()
        fun key(prefix: String, id: String) = if (prefix.isEmpty()) id else "$prefix:$id"
        for (id in old.keys + next.keys) if (old[id] != next[id])
            for (prefix in keys[index]) patch[key(prefix,id)] = null
        for ((id, ch) in old) {
            if (next[id] == ch) continue
            val target = next.keys.singleOrNull { WatchImport.source(it).equals(WatchImport.source(id), true) && next[it] == ch } ?: continue
            for (prefix in keys[index]) {
                if (prefix.startsWith("variant:") && prefix != "variant:" + ch.name) continue
                snapshot[key(prefix,id)]?.let { patch[key(prefix,target)] = it }
            }
        }
        if (index == 0) next.forEach { (id,ch) -> if (old[id] != ch) patch["channel:$id"] = ch.name }
        return patch
    }

    fun migrate(ctx: Context, old: Map<String, Channel>, next: Map<String, Channel>) {
        val stores = listOf(WatchChecks.prefs(ctx), AppUpdates.prefs(ctx), BeforeUpdate.prefs(ctx))
        val snapshots = stores.map { it.all }
        stores.forEachIndexed { i, store ->
            val edit = store.edit()
            for ((key,v) in changes(i,snapshots[i],old,next)) when(v) {
                null -> edit.remove(key)
                is Boolean -> edit.putBoolean(key,v)
                is Long -> edit.putLong(key,v)
                is Int -> edit.putInt(key,v)
                is String -> edit.putString(key,v)
                is Set<*> -> edit.putStringSet(key,v.filterIsInstance<String>().toSet())
            }
            edit.apply()
        }
        old.keys.filter { old[it] != next[it] }.forEach { AppUpdates.clear(it) }
    }
    /** Moves a watch saved with capital letters, which the checker refuses, to its [good] id with all its settings. */
    fun recase(ctx: Context, bad: String, good: String) {
        val p = WatchChecks.prefs(ctx)
        val repos = p.getStringSet("repos", emptySet()).orEmpty()
        if (bad !in repos) return
        if (good in repos) purge(ctx, bad) else {
            val channel = WatchChecks.channel(p, bad)
            migrate(ctx, mapOf(bad to channel), mapOf(good to channel))
        }
        // Its failures only ever described the capital letters.
        val edit = p.edit().putStringSet("repos", repos - bad + good)
        if (good !in repos) edit.remove("failure:$good").remove("failCount:$good")
        edit.apply()
    }
    fun purge(ctx: Context, id: String) = migrate(ctx, mapOf(id to WatchChecks.channel(WatchChecks.prefs(ctx), id)), emptyMap())
}
