package net.polarsystems.scan

/** Rust's `to_ascii_lowercase`: only A-Z change. */
internal fun asciiLowercase(s: String): String = buildString(s.length) { for (c in s) append(if (c in 'A'..'Z') c + 32 else c) }
