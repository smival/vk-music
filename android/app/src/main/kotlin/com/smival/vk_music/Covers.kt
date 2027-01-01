package com.smival.vk_music

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection

internal class Covers(context:Context) {
    private val dir=File(context.filesDir,"artwork")
    private val locks=Array(32){Any()}
    private val ids=Regex("-?[0-9]+_[0-9]+")
    private val errors=java.util.concurrent.ConcurrentHashMap<String,Long>()
    private var version=0
    @Synchronized fun clear(){
        version++
        errors.clear()
        dir.listFiles()?.forEach{it.delete()}
    }
    fun bytes()=dir.listFiles()?.sumOf{it.length()} ?: 0L
    // Count positions, but decode a repeated track only once. No network requests here.
    fun stats(rows:List<Song>, synced:Boolean):List<Int> {
        val checked=mutableMapOf<String,Boolean>()
        var available=0
        var untested=0
        var failed=0
        for(song in rows){
            val decoded=checked.getOrPut(song.id){
                val bytes=read(song,false) ?: return@getOrPut false
                val options=BitmapFactory.Options().apply { inSampleSize=16 }
                val bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
                bitmap?.recycle()
                bitmap!=null
            }
            when {
                decoded -> available++
                errors.containsKey(song.id) -> failed++
                !synced || song.covers.isNotEmpty() -> untested++
            }
        }
        return listOf(available,rows.size,untested,failed,rows.size-available-untested-failed)
    }
    fun read(song:Song, network:Boolean):ByteArray? {
        val id=song.id
        if(!ids.matches(id))return null
        return synchronized(locks[id.hashCode() and 31]){
            val file=AtomicFile(File(dir,"$id.jpg"))
            val rev=synchronized(this){version}
            val local=runCatching{file.readFully()}.getOrNull()
            if (local != null) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(local, 0, local.size, bounds)
                if (bounds.outWidth > 0 && bounds.outHeight > 0) return@synchronized local
                file.delete()
            }
            if(!network || song.covers.isEmpty() || (errors[id] ?: 0)>System.currentTimeMillis())return@synchronized null
            val image=song.covers.firstNotNullOfOrNull { runCatching{fetch(it)}.getOrNull() }
            if(image==null){
                errors[id]=System.currentTimeMillis()+60000
                Journal.add(Journal.Event.ART_ERROR)
            }else{
                synchronized(this){
                    if(rev==version)runCatching{
                        dir.mkdirs()
                        val stream=file.startWrite()
                        try{stream.write(image);file.finishWrite(stream)}
                        catch(e:Exception){file.failWrite(stream);throw e}
                    }
                }
            }
            image
        }
    }
    private fun fetch(link:String):ByteArray? {
        val c=URL(link).openConnection() as HttpsURLConnection
        try{
            c.instanceFollowRedirects=false
            c.connectTimeout=4000
            c.readTimeout=5000
            c.useCaches=false
            c.setRequestProperty("Accept","image/webp,image/jpeg,image/png")
            if(c.responseCode!=200 || c.contentLengthLong>MAX_BYTES)return null
            val out=ByteArrayOutputStream()
            c.inputStream.use{input->
                val buffer=ByteArray(16384)
                while(true){
                    val n=input.read(buffer)
                    if(n<0)break
                    if(out.size()+n>MAX_BYTES)return null
                    out.write(buffer,0,n)
                }
            }
            return thumbnail(out.toByteArray())
        }finally{c.disconnect()}
    }
    companion object {
        private const val MAX_BYTES=3*1024*1024
        fun thumbnail(data:ByteArray):ByteArray? {
            if(data.size>MAX_BYTES)return null
            val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            BitmapFactory.decodeByteArray(data,0,data.size,opts)
            val edge=maxOf(opts.outWidth,opts.outHeight)
            if(edge !in 1..8192 || minOf(opts.outWidth,opts.outHeight)<1)return null
            opts.inJustDecodeBounds=false
            opts.inSampleSize=1
            while(edge/opts.inSampleSize>768)opts.inSampleSize*=2
            val bitmap=BitmapFactory.decodeByteArray(data,0,data.size,opts) ?:return null
            val ratio=minOf(1.0,384.0/maxOf(bitmap.width,bitmap.height))
            val small=Bitmap.createScaledBitmap(bitmap,maxOf(1,(bitmap.width*ratio).toInt()),maxOf(1,(bitmap.height*ratio).toInt()),true)
            val out=ByteArrayOutputStream()
            val ok=small.compress(Bitmap.CompressFormat.JPEG,88,out)
            if(small!==bitmap)small.recycle()
            bitmap.recycle()
            return if(ok)out.toByteArray() else null
        }
    }
}
