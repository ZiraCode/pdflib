package io.github.ziracode.pdflib.internal

/** Glyph names (a compact subset of the Adobe Glyph List) and the simple-font base encodings. */
internal object GlyphNames {

    private val TABLE: HashMap<String, String> by lazy {
        val m = HashMap<String, String>(700)
        val t = RAW.split(' ', '\n').filter { it.isNotEmpty() }
        var i = 0
        while (i + 1 < t.size) {
            m[t[i]] = String(Character.toChars(t[i + 1].toInt(16)))
            i += 2
        }
        m
    }

    private fun lookup(name: String): String? {
        TABLE[name]?.let { return it }
        if (name.length == 1) return name
        return null
    }

    /** Unicode text of a glyph name, or null if it is not recognised. */
    fun toUnicode(name: String): String? {
        lookup(name)?.let { return it }
        val dot = name.indexOf('.')
        if (dot > 0) return toUnicode(name.substring(0, dot))
        if (dot == 0) return null
        if (name.indexOf('_') > 0) {
            val sb = StringBuilder()
            for (part in name.split('_')) sb.append(toUnicode(part) ?: return null)
            return sb.toString()
        }
        if (name.length >= 7 && name.startsWith("uni") && (name.length - 3) % 4 == 0) {
            val sb = StringBuilder()
            var i = 3
            while (i < name.length) {
                val v = name.substring(i, i + 4).toIntOrNull(16) ?: return null
                sb.append(v.toChar())
                i += 4
            }
            return sb.toString()
        }
        if (name.length in 5..7 && name[0] == 'u') {
            val v = name.substring(1).toIntOrNull(16)
            if (v != null && v in 0..0x10FFFF) return String(Character.toChars(v))
        }
        return null
    }

    // ------------------------------------------------------------- encodings

    private val CP1252_HIGH = charArrayOf(
        '€', '�', '‚', 'ƒ', '„', '…', '†', '‡', 'ˆ', '‰', 'Š', '‹', 'Œ', '�', 'Ž', '�',
        '�', '‘', '’', '“', '”', '•', '–', '—', '˜', '™', 'š', '›', 'œ', '�', 'ž', 'Ÿ',
    )

    private const val MAC_ROMAN_HIGH =
        "ÄÅÇÉÑÖÜáàâäãåçéè" + "êëíìîïñóòôöõúùûü" + "†°¢£§•¶ß®©™´¨≠ÆØ" + "∞±≤≥¥µ∂∑∏π∫ªºΩæø" +
            "¿¡¬√ƒ≈∆«»… ÀÃÕŒœ" + "–—“”‘’÷◊ÿŸ⁄€‹›ﬁﬂ" + "‡·‚„‰ÂÊÁËÈÍÎÏÌÓÔ" + "ÒÚÛÙıˆ˜¯˘˙˚¸˝˛ˇ"

    private val STANDARD_HIGH = HashMap<Int, Char>().apply {
        val s = "A1 00A1 A2 00A2 A3 00A3 A4 2044 A5 00A5 A6 0192 A7 00A7 A8 00A4 A9 0027 AA 201C AB 00AB AC 2039 " +
            "AD 203A AE FB01 AF FB02 B1 2013 B2 2020 B3 2021 B4 00B7 B6 00B6 B7 2022 B8 201A B9 201E BA 201D " +
            "BB 00BB BC 2026 BD 2030 BF 00BF C1 0060 C2 00B4 C3 02C6 C4 02DC C5 00AF C6 02D8 C7 02D9 C8 00A8 " +
            "CA 02DA CB 00B8 CD 02DD CE 02DB CF 02C7 D0 2014 E1 00C6 E3 00AA E8 0141 E9 00D8 EA 0152 EB 00BA " +
            "F1 00E6 F5 0131 F8 0142 F9 00F8 FA 0153 FB 00DF"
        val t = s.split(' ')
        var i = 0
        while (i + 1 < t.size) {
            put(t[i].toInt(16), t[i + 1].toInt(16).toChar())
            i += 2
        }
    }

    /** 256 entries (null = undefined) for a named base encoding. */
    fun baseEncoding(name: String?): Array<String?> {
        val out = arrayOfNulls<String>(256)
        for (c in 32..126) out[c] = c.toChar().toString()
        when (name) {
            "WinAnsiEncoding" -> {
                out[39] = "'"
                for (c in 0xA0..0xFF) out[c] = c.toChar().toString()
                for (i in CP1252_HIGH.indices) {
                    if (CP1252_HIGH[i] != '�') out[0x80 + i] = CP1252_HIGH[i].toString()
                }
                out[0x7F] = "•"
                out[0xA0] = " "
                out[0xAD] = "-"
            }
            "MacRomanEncoding" -> {
                for (i in MAC_ROMAN_HIGH.indices) out[0x80 + i] = MAC_ROMAN_HIGH[i].toString()
                out[0xCA] = " "
            }
            else -> { // StandardEncoding (also used for unknown / MacExpert)
                out[39] = "’"
                out[96] = "‘"
                for ((k, v) in STANDARD_HIGH) out[k] = v.toString()
            }
        }
        return out
    }

    private const val RAW = """
space 20 exclam 21 quotedbl 22 numbersign 23 dollar 24 percent 25 ampersand 26 quotesingle 27 quoteright 2019
quoteleft 2018 parenleft 28 parenright 29 asterisk 2A plus 2B comma 2C hyphen 2D period 2E slash 2F
zero 30 one 31 two 32 three 33 four 34 five 35 six 36 seven 37 eight 38 nine 39 colon 3A semicolon 3B less 3C
equal 3D greater 3E question 3F at 40 bracketleft 5B backslash 5C bracketright 5D asciicircum 5E underscore 5F
grave 60 braceleft 7B bar 7C braceright 7D asciitilde 7E
exclamdown A1 cent A2 sterling A3 currency A4 yen A5 brokenbar A6 section A7 dieresis A8 copyright A9
ordfeminine AA guillemotleft AB logicalnot AC sfthyphen AD registered AE macron AF degree B0 plusminus B1
twosuperior B2 threesuperior B3 acute B4 mu B5 paragraph B6 periodcentered B7 cedilla B8 onesuperior B9
ordmasculine BA guillemotright BB onequarter BC onehalf BD threequarters BE questiondown BF
Agrave C0 Aacute C1 Acircumflex C2 Atilde C3 Adieresis C4 Aring C5 AE C6 Ccedilla C7 Egrave C8 Eacute C9
Ecircumflex CA Edieresis CB Igrave CC Iacute CD Icircumflex CE Idieresis CF Eth D0 Ntilde D1 Ograve D2 Oacute D3
Ocircumflex D4 Otilde D5 Odieresis D6 multiply D7 Oslash D8 Ugrave D9 Uacute DA Ucircumflex DB Udieresis DC
Yacute DD Thorn DE germandbls DF agrave E0 aacute E1 acircumflex E2 atilde E3 adieresis E4 aring E5 ae E6
ccedilla E7 egrave E8 eacute E9 ecircumflex EA edieresis EB igrave EC iacute ED icircumflex EE idieresis EF
eth F0 ntilde F1 ograve F2 oacute F3 ocircumflex F4 otilde F5 odieresis F6 divide F7 oslash F8 ugrave F9
uacute FA ucircumflex FB udieresis FC yacute FD thorn FE ydieresis FF nbspace A0 nonbreakingspace A0
Amacron 100 amacron 101 Abreve 102 abreve 103 Aogonek 104 aogonek 105 Cacute 106 cacute 107 Ccaron 10C
ccaron 10D Dcaron 10E dcaron 10F Dcroat 110 dcroat 111 Emacron 112 emacron 113 Edotaccent 116 edotaccent 117
Eogonek 118 eogonek 119 Ecaron 11A ecaron 11B Gbreve 11E gbreve 11F Imacron 12A imacron 12B Iogonek 12E
iogonek 12F Idotaccent 130 dotlessi 131 Lslash 141 lslash 142 Nacute 143 nacute 144 Ncaron 147 ncaron 148
Omacron 14C omacron 14D Ohungarumlaut 150 ohungarumlaut 151 OE 152 oe 153 Racute 154 racute 155 Rcaron 158
rcaron 159 Sacute 15A sacute 15B Scedilla 15E scedilla 15F Scaron 160 scaron 161 Tcaron 164 tcaron 165
Umacron 16A umacron 16B Uring 16E uring 16F Uhungarumlaut 170 uhungarumlaut 171 Uogonek 172 uogonek 173
Ydieresis 178 Zacute 179 zacute 17A Zdotaccent 17B zdotaccent 17C Zcaron 17D zcaron 17E florin 192
circumflex 2C6 caron 2C7 breve 2D8 dotaccent 2D9 ring 2DA ogonek 2DB tilde 2DC hungarumlaut 2DD
endash 2013 emdash 2014 quotedblleft 201C quotedblright 201D quotesinglbase 201A quotedblbase 201E
dagger 2020 daggerdbl 2021 bullet 2022 ellipsis 2026 perthousand 2030 guilsinglleft 2039 guilsinglright 203A
fraction 2044 Euro 20AC trademark 2122 minus 2212 ff FB00 fi FB01 fl FB02 ffi FB03 ffl FB04
lessequal 2264 greaterequal 2265 notequal 2260 infinity 221E summation 2211 product 220F integral 222B
partialdiff 2202 radical 221A approxequal 2248 lozenge 25CA arrowleft 2190 arrowup 2191 arrowright 2192
arrowdown 2193 arrowboth 2194 asteriskmath 2217
Alpha 391 Beta 392 Gamma 393 Delta 394 Epsilon 395 Zeta 396 Eta 397 Theta 398 Iota 399 Kappa 39A Lambda 39B
Mu 39C Nu 39D Xi 39E Omicron 39F Pi 3A0 Rho 3A1 Sigma 3A3 Tau 3A4 Upsilon 3A5 Phi 3A6 Chi 3A7 Psi 3A8
Omega 3A9 alpha 3B1 beta 3B2 gamma 3B3 delta 3B4 epsilon 3B5 zeta 3B6 eta 3B7 theta 3B8 iota 3B9 kappa 3BA
lambda 3BB nu 3BD xi 3BE omicron 3BF pi 3C0 rho 3C1 sigma 3C3 tau 3C4 upsilon 3C5 phi 3C6 chi 3C7 psi 3C8
omega 3C9 sigma1 3C2
"""
}
