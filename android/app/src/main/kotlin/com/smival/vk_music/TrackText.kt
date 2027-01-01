package com.smival.vk_music

import java.text.Normalizer

private val entity=Regex("""&(#(?:[xX][0-9a-fA-F]{1,6}|[0-9]{1,7})|amp|apos|quot|lt|gt|nbsp);""")
private val named=mapOf("amp" to "&","apos" to "'","quot" to "\"","lt" to "<","gt" to ">","nbsp" to " ")

internal fun trackText(raw:String):String {
    val decoded=entity.replace(raw) { m ->
        val key=m.groupValues[1]
        named[key] ?: run {
            val n=if(key.startsWith("#x",true))key.drop(2).toInt(16) else key.drop(1).toInt()
            if(n in 32..0x10ffff && n !in 0xd800..0xdfff && n !in 127..159)
                String(Character.toChars(n)) else m.value
        }
    }
    return Normalizer.normalize(decoded,Normalizer.Form.NFC)
}
