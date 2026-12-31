// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.account

import com.paradox.launcher.BuildConfig

/**
 * What an `@name` may be. The server checks again and is the one that counts; this is so the player
 * knows at once. Upper and lower case are the same name.
 */
object NameRules {
    const val MIN = 3
    const val MAX = 16

    /** What is wrong with it, or null. */
    fun problem(name: String): String? = when {
        name.length !in MIN..MAX || !name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' } -> "Use $MIN to $MAX letters, numbers or _"
        name.none { it.isLetterOrDigit() } -> "Use at least one letter or number"
        isRude(name) -> "That name is not allowed."
        else -> null
    }

    /** The same for a name somebody wants for themselves. The network keeps some back, and says so only later. */
    fun taking(name: String): String? = problem(name) ?: if (isKept(name) && !BuildConfig.OWN) "That name is kept back. Take another one." else null

    /** Nobody can pose as the people behind it. The server has the same list, and its answer counts. */
    fun isKept(name: String): Boolean {
        val p = plain(name)
        return KEPT.any { plain(it) == p } || plain("paradox") in p || POSES.map(::plain).any { p.startsWith(it) || p.endsWith(it) } ||
            name.split('_').any { part -> (POSES + PARTS).any { plain(it) == plain(part) } }
    }

    private fun plain(name: String): String = single(name.lowercase().replace("_", "").map { if (it == 'l') 'i' else LOOKS_LIKE[it] ?: it }.joinToString(""))

    /** Also as a part of a name: `Mika_Official`, `admin_mika`. */
    private val POSES = listOf("admin", "administrator", "moderator", "official")
    private val PARTS = listOf("mod", "support", "staff")
    private val KEPT = listOf("admin", "administrator", "moderator", "mod", "paradox", "official", "support", "system", "staff", "hub", "server", "help", "everyone", "nobody")

    /** Two names that count as the same. */
    fun same(a: String, b: String) = a.equals(b, ignoreCase = true)

    /** Also finds a word written with numbers, doubled letters or `_` in between. */
    fun isRude(name: String): Boolean {
        val low = name.lowercase()
        val plain = low.map { LOOKS_LIKE[it] ?: it }.joinToString("")
        val whole = allowed.fold(plain.replace("_", "")) { s, w -> s.replace(w, "-") }
        if (anywhere.any { it in whole || single(it) in single(whole) }) return true
        val parts = plain.split('_') + low.split(Regex("[_0-9]+")) + whole
        return parts.any { it in alone || single(it) in alone }
    }

    /** Repeated letters hide nothing: "heyyy" is "hey". */
    private fun single(s: String): String = buildString { for (c in s) if (isEmpty() || last() != c) append(c) }

    private val LOOKS_LIKE = mapOf('0' to 'o', '1' to 'i', '3' to 'e', '4' to 'a', '5' to 's', '7' to 't', '8' to 'b', '9' to 'g')

    // Shifted by 13 letters, so nobody has to read them here.
    private fun words(s: String) = s.split(' ').map { w -> w.map { if (it in 'a'..'z') 'a' + (it - 'a' + 13) % 26 else it }.joinToString("") }.toSet()

    /** Refused wherever they stand. */
    private val anywhere = words("shpx fuvg ovgpu phag avttre avttn snttbg juber uvgyre cbea qvpxurnq nffubyr onfgneq zbgureshpx wrexbss oybjwbo qvyqb crqbcu chffl fhvpvqr xvyylbhe ergneq genaavr fjnfgvxn vqvbg zbeba fghcvq nefpuybpu uheraf svpxra jvpufre fpuynzcr chgnva fnybcr rahphyr pbaaneq")

    /** Refused only as a word of their own: they are inside harmless ones. */
    private val alone = words("nff nany nahf phz gvg gvgf qvpx pbpx encr encvfg frk frkl snt fcvp xvxr anmv pbba qlxr ubzb jnax fyhg cvff penc chgn urvy xxx uher")

    /** Harmless, although one of the above is inside. */
    private val allowed = listOf("nigeria", "scunthorpe", "shiitake")
}
