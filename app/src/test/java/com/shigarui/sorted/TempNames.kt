package com.shigarui.sorted

/** Temporary names carry a random per-operation code (".a.zip.1a2b3c4d.sorted.part"); tests compare without it. */
internal fun normOp(s: String) = s.replace(Regex("""\.[0-9a-f]{8}\.sorted"""), ".sorted")
internal fun normOp(l: List<String>) = l.map { normOp(it) }
