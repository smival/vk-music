package com.smival.vk_music

import android.content.Context
import android.graphics.*
import android.util.LruCache
import java.io.ByteArrayOutputStream
import kotlin.math.*
import kotlin.random.Random

internal val Song.artKey: String
    get() = if (id.isNotBlank()) "id:$id" else "text:${artist.length}:$artist$name"

internal data class ArtVariant(val style: Int, val seed: Int) {
    // Style 0 is retained for covers created before 0.1.18.
    fun next(random: Random = Random.Default): ArtVariant {
        var newSeed = random.nextInt()
        if (newSeed == seed) newSeed = seed.inv()
        return ArtVariant(if (style in 1..2) style + 1 else 1, newSeed)
    }
}

internal class GeneratedArt(context: Context) {
    private val choices = context.getSharedPreferences("generated_art", Context.MODE_PRIVATE)
    private val cache = LruCache<String, ByteArray>(48)

    private fun save(key: String, variant: ArtVariant) {
        choices.edit().putInt(key, variant.style).putInt("seed:$key", variant.seed).apply()
    }

    @Synchronized fun variant(key: String): ArtVariant {
        val existing = choices.getInt(key, -1)
        if (existing in 0..3) return ArtVariant(existing, choices.getInt("seed:$key", key.hashCode()))
        return ArtVariant(Random.nextInt(1, 4), Random.nextInt()).also { save(key, it) }
    }

    @Synchronized fun advance(key: String, expected: Int): Boolean {
        val current = variant(key)
        if (current.style != expected) return false
        save(key, current.next())
        return true
    }

    fun render(song: Song, variant: ArtVariant, large: Boolean): ByteArray {
        val size = if (large) 768 else 192
        val key = "$size:${variant.style}:${variant.seed}:${song.artKey}"
        cache.get(key)?.let { return it }
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.scale(size / 480f, size / 480f)
            Illustration(variant.seed).draw(canvas, variant.style, song.name)
            val out = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 93, out))
            return out.toByteArray().also { cache.put(key, it) }
        } finally {
            bitmap.recycle()
        }
    }
}

private class Illustration(seed: Int) {
    private val random = Random(seed)
    private val hue = random.nextFloat() * 360
    private val shift = 45 + random.nextFloat() * 95
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun tint(offset: Float, value: Float, saturation: Float = .83f) =
        Color.HSVToColor(floatArrayOf((hue + offset + 360) % 360, saturation, value))
    private val ink = tint(0f, .13f, .6f)
    private val light = tint(140f, 1f, .10f)

    fun draw(canvas: Canvas, style: Int, title: String) {
        canvas.drawColor(ink)
        when (style) {
            0 -> orbits(canvas, title)
            1 -> mountains(canvas)
            2 -> spectrum(canvas)
            3 -> mosaic(canvas)
        }
    }

    private fun orbits(c: Canvas, title: String) {
        paint.shader = RadialGradient(100 + random.nextFloat()*280, 100 + random.nextFloat()*280, 460f,
            intArrayOf(tint(shift, 1f, .32f), tint(shift, .94f), tint(0f, .60f), ink), null, Shader.TileMode.CLAMP)
        c.drawPaint(paint)
        paint.shader = null
        paint.color = light
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.8f
        paint.alpha = 75
        c.save()
        c.translate(240f, 240f)
        c.rotate(random.nextFloat()*360)
        repeat(38) { i ->
            c.save()
            c.rotate(i * .69f, 80f + i*2, 60f)
            c.drawOval(-20f-i*4, -22f-i*5, 180f+i*8, 142f+i*5, paint)
            c.restore()
        }
        c.restore()
        paint.style = Paint.Style.FILL
        paint.alpha = 255
        paint.typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 240f
        val text = title.trim().ifEmpty { "♪" }
        val initial = text.substring(0, text.offsetByCodePoints(0, 1)).uppercase()
        paint.textSize *= min(1f, 340f / paint.measureText(initial))
        paint.setShadowLayer(14f, 0f, 3f, 0x55000000)
        c.drawText(initial, 240f, 240f - (paint.ascent()+paint.descent())/2, paint)
    }

    private fun mountains(c: Canvas) {
        paint.shader = LinearGradient(0f, 0f, 0f, 480f,
            intArrayOf(tint(0f,.34f), tint(25f,.91f,.65f), tint(shift,1f,.38f), light), null, Shader.TileMode.CLAMP)
        c.drawPaint(paint)
        paint.shader = null
        paint.color = light
        c.drawCircle(105+random.nextFloat()*270,120+random.nextFloat()*86,50+random.nextFloat()*45,paint)
        repeat(7) { i ->
            val p = random.nextDouble()*2*PI
            val q = random.nextDouble()*2*PI
            val path = Path()
            path.moveTo(0f,480f)
            for (x in 0..480) {
                val y = 218+i*38+36*sin(x*.012+p)+15*sin(x*.026+q)+4*cos(x*.08+p)+random.nextDouble()*3
                path.lineTo(x.toFloat(),y.toFloat())
            }
            path.lineTo(480f,480f)
            paint.color = tint(shift*(1-i/6f),.92f-i*.13f,.52f+i*.05f)
            c.drawPath(path,paint)
        }
    }

    private fun spectrum(c: Canvas) {
        val phase = random.nextDouble()*2*PI
        val frequency = 2+random.nextDouble()*5
        c.translate(240f,240f)
        c.rotate((random.nextFloat()-.5f)*75)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.8f
        repeat(95) { i ->
            val f = i/94f
            val path = Path()
            for (x in -390..390 step 3) {
                val d = x/220.0
                val y = 155*exp(-d*d)*sin(d*frequency+phase+f*3.5)+(f-.5)*130*cos(d*2+phase)
                if (x == -390) path.moveTo(x.toFloat(),y.toFloat()) else path.lineTo(x.toFloat(),y.toFloat())
            }
            paint.color = tint(shift*f, .94f, .95f-.65f*f)
            paint.alpha = 205
            c.drawPath(path,paint)
        }
    }

    private fun mosaic(c: Canvas) {
        val palette = intArrayOf(ink, light, tint(0f,.92f), tint(shift,1f,.68f), tint(-35f,.99f,.43f))
        val count = random.nextInt(3,5)
        val size = 480f/count
        repeat(count*count) { i ->
            c.save()
            c.translate(i%count*size,i/count*size)
            c.rotate(90f*random.nextInt(4),size/2,size/2)
            c.clipRect(0f,0f,size,size)
            val base = random.nextInt(5)
            val color = palette[(base+random.nextInt(1,5))%5]
            c.drawColor(palette[base])
            paint.color = color
            when (random.nextInt(4)) {
                0 -> c.drawCircle(size/2,size/2,size*.45f,paint)
                1 -> c.drawCircle(0f,0f,size,paint)
                2 -> for (j in 6 downTo 1) {
                    paint.color = if (j%2 == 0) color else palette[base]
                    c.drawCircle(0f,size,j*size/6,paint)
                }
                else -> c.drawPath(Path().apply { lineTo(size,size); lineTo(0f,size); close() },paint)
            }
            c.restore()
        }
    }
}
