package com.smival.vk_music

import android.content.Intent
import android.util.AtomicFile
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.io.File
import org.json.JSONArray
import java.util.concurrent.Executors
import com.smival.vk_music.Journal.Event

class MainActivity : FlutterActivity() {
    private val io=Executors.newSingleThreadExecutor()
    private val syncWorker=Executors.newSingleThreadExecutor()
    private var advances=0
    private val snapshot by lazy { AtomicFile(File(filesDir,"tracks.json")) }
    private var queue=listOf<Song>()
    private var library=listOf<Song>()
    private val store by lazy { OfflineStore.get(this) }
    private val downloads=Executors.newFixedThreadPool(3)
    private val downloadsInfo=Executors.newSingleThreadExecutor()
    private var batch: CacheBatch?=null
    private var synced=false
    @Volatile private var progress=-1
    private var player:ExoPlayer?=null
    private var lastError=0
    private var active=-1
    private var updating=false
    @Volatile private var generation=0
    private val covers by lazy { Covers(applicationContext) }
    private val previews=Executors.newFixedThreadPool(2)
    private val artWorker=Executors.newSingleThreadExecutor()
    private var offlineOnly=false
    private var cachedRows=listOf<Int>()
    private var playCached=false
    private val prefs by lazy { getSharedPreferences("playback",MODE_PRIVATE) }
    private val order by lazy { PlaybackOrder().apply {
        mode=Mode.entries.getOrNull(prefs.getInt("mode",0)) ?: Mode.LOOP
    } }
    private val handler=android.os.Handler(android.os.Looper.getMainLooper())
    private var announcing=false
    private var loading=false
    private var started=false
    private val checkpoint=object:Runnable{
        override fun run(){
            remember()
            if(player?.isPlaying==true)handler.postDelayed(this,1500)
        }
    }
    private fun remember(){
        val song=queue.getOrNull(active) ?: return
        val p=player ?: return
        if(!started || announcing || loading || lastError!=0 || !prefs.getBoolean("resume",true))return
        prefs.edit().putString("id",song.id).putInt("number",song.number)
            .putString("name",song.name).putBoolean("cached",playCached)
            .putLong("ms",p.currentPosition.coerceAtLeast(0L)).apply()
    }
    override fun onStop(){
        remember()
        super.onStop()
    }
    private fun relocate(song:Song, rows:List<Song>):Int {
        fun same(t:Song)=if(song.id.isEmpty())t.id.isEmpty() && t.name==song.name && t.artist==song.artist else song.id==t.id
        val exact=rows.indexOfFirst{it.number==song.number && same(it)}
        return if(exact>=0)exact else rows.indexOfFirst{same(it)}
    }
    private fun resumeIndex():Int {
        if(!prefs.getBoolean("resume",true) || !prefs.contains("number"))return -1
        val id=prefs.getString("id","")
        val number=prefs.getInt("number",-1)
        val i=queue.indexOfFirst{it.number==number && it.id==id &&
            (!id.isNullOrEmpty() || it.name==prefs.getString("name",""))}
        return if(i>=0 || id.isNullOrEmpty()) i else queue.indexOfFirst{it.id==id}
    }
    private fun refreshCached(){
        val all=library.toMutableList()
        cachedRows=store.list(library).map { t ->
            val i=all.indexOfFirst{it.id==t.id && it.number==t.number && it.name==t.name}
            if(i>=0)i else all.size.also{all.add(t)}
        }
        queue=all
    }
    private fun cover(song:Song, network:Boolean)=runCatching{covers.read(song,network)}.getOrNull()
    private fun sessionArt(song:Song) {
        PlaybackService.artwork=null
        val online=!offlineOnly && !playCached
        previews.execute {
            val data=cover(song,online) ?:return@execute
            val image=android.graphics.BitmapFactory.decodeByteArray(data,0,data.size) ?:return@execute
            runOnUiThread{
                if(!isDestroyed && queue.getOrNull(active)===song){
                    PlaybackService.artwork=song.id to image
                    updateSession()
                }
            }
        }
    }


    // A worker reports the original row even when playback has moved elsewhere.
    private val failedSources=mutableSetOf<Int>()
    private fun sourceStatus(t:Song, failed:Boolean){
        if(library.getOrNull(t.number-1)?.id!=t.id)return
        if(failed)failedSources.add(t.number) else failedSources.remove(t.number)
        PlaybackService.controls?.invokeMethod("sourceStatus",listOf(t.number,failed))
    }

    private fun download(t:Song, single:Boolean=false):Boolean {
        fun report(percent:Int) {
            runOnUiThread {
                if(!isDestroyed && !isFinishing) {
                    PlaybackService.controls?.invokeMethod("cacheRow",
                        listOf(t.number,percent,player?.playWhenReady!=true))
                }
            }
        }
        report(-1) // Resolving the stream, no byte count yet.
        val ok=runCatching {
            if(t.url.isEmpty()) {
                val media=resolve(t,t.number-1) ?: error("unavailable")
                t.url=media.first
                t.mp4=media.second
            }
            var last=-1
            var timestamp=0L
            store.save(t) { value ->
                val pct=value.coerceIn(0,100)
                val now=android.os.SystemClock.elapsedRealtime()
                if(single)progress=pct
                if(pct!=last && (last<0 || pct==100 || now-timestamp>=100)){
                    report(pct)
                    last=pct
                    timestamp=now
                }
            }
        }.isSuccess
        if(!ok && t.url.isEmpty())runOnUiThread{if(!isDestroyed)sourceStatus(t,true)}
        if(ok && t.covers.isNotEmpty())cover(t,true)
        report(if(ok) -2 else -3)
        Journal.add(if(ok)Event.CACHE else Event.CACHE_ERROR,t.number)
        return ok
    }

    override fun configureFlutterEngine(engine: FlutterEngine) {
        super.configureFlutterEngine(engine)
        Journal.init(this)
        val channel=MethodChannel(engine.dartExecutor.binaryMessenger,"vk_music/media")
        PlaybackService.controls=channel
        PlaybackService.seek={ ms ->
            player?.let { p ->
                if(!announcing && !loading && p.isCurrentMediaItemSeekable && p.duration>0){
                    p.seekTo(ms.coerceIn(0L,p.duration))
                    remember()
                    Journal.add(Event.SEEK,active+1)
                }
            }
        }
        channel.setMethodCallHandler { call, result ->
            try {
                when(call.method){
                    "mode"->{
                        (call.arguments as? Int)?.let{
                            order.mode=Mode.entries[it]
                            prefs.edit().putInt("mode",it).apply()
                        }
                        result.success(order.mode.ordinal)
                    }
                    "resumeEnabled"->{
                        (call.arguments as? Boolean)?.let {
                            val edit=prefs.edit().putBoolean("resume",it)
                            if(!it)edit.remove("number").remove("id").remove("name").remove("ms")
                            edit.apply()
                            if(it)remember()
                        }
                        result.success(prefs.getBoolean("resume",true))
                    }
                    "resumeRows"->{
                        if(!playCached)result.success(null)
                        else {
                            val rows=JSONArray()
                            for(i in cachedRows){
                                val t=queue[i]
                                rows.put(JSONArray().put(t.number).put(t.artist).put(t.name)
                                    .put(t.duration).put(t.id).put(""))
                            }
                            result.success(rows.toString())
                        }
                    }
                    "resume"->{
                        if(active<0 && prefs.contains("number"))refreshCached()
                        val i=resumeIndex()
                        if(i<0 || active>=0 || (!synced && store.find(queue[i])==null))result.success(false)
                        else {
                            playCached=(i>=library.size || prefs.getBoolean("cached",false)) && i in cachedRows
                            offlineOnly=playCached
                            select(i,null,prefs.getLong("ms",0))
                            result.success(true)
                        }
                    }
                    "step"->{ advance(call.arguments as Int);result.success(null) }
                    "toggle"->{
                        afterSync=null
                        if(active>=0){
                            if(lastError!=0){order.reset();select(active,null)}
                            else if(loading)stop()
                            else player?.let{if(it.playWhenReady)it.pause() else it.play()}
                        }
                        result.success(null)
                    }
                    "version"->result.success(packageManager.getPackageInfo(packageName,0).versionName)
                    "unavailable"->result.success(if(!synced)emptyList<Int>() else
                        library.filter { it.options.isEmpty() || it.number in failedSources }.map{it.number})
                    "darkTheme"->{
                        val prefs=getSharedPreferences("display",MODE_PRIVATE)
                        (call.arguments as? Boolean)?.let{prefs.edit().putBoolean("dark",it).apply()}
                        result.success(prefs.getBoolean("dark",true))
                    }
                    "coverStats"->{
                        val rows=library.ifEmpty { store.list(emptyList()) }
                        val onlineSnapshot=synced && library.isNotEmpty()
                        downloadsInfo.execute {
                            val stats=runCatching{covers.stats(rows,onlineSnapshot)}.getOrNull()
                            runOnUiThread { result.success(stats) }
                        }
                    }
                    "cover"->{
                        val t=queue.getOrNull(call.arguments as Int)
                        val online=!offlineOnly
                        if(t==null)result.success(null) else previews.execute {
                            val data=cover(t,online)
                            runOnUiThread { result.success(data) }
                        }
                    }
                    "format"->{
                        val f=if(active==call.arguments)player?.audioFormat else null
                        result.success(if(f==null)null else listOf(f.sampleMimeType,f.bitrate,f.sampleRate,f.channelCount))
                    }
                    "journal"->result.success(Journal.read())
                    "exportLibrary"->{
                        if(library.isEmpty()){
                            result.error("NO_LIBRARY",null,null)
                        }else{
                            saveText("VKtest-tracks.txt",exportTracks(library))
                            result.success(null)
                        }
                    }
                    "export"->{exportLog(call.arguments==true);result.success(null)}
                    "clearJournal"->{Journal.clear();File(cacheDir,"reports/VKtest-log.txt").delete();result.success(null)}
                    "event"->{Journal.add(if(call.arguments==0)Event.LOGIN else Event.LOGIN_ERROR);result.success(null)}
                    "restore"->{
                        var rows=if(snapshot.baseFile.exists()) String(snapshot.readFully()) else null
                        if(rows!=null){
                            val data=JSONArray(rows)
                            library=List(data.length()){ n ->
                                val r=data.getJSONArray(n)
                                r.put(1,trackText(r.getString(1))).put(2,trackText(r.getString(2)))
                                Song(r.getString(2),r.getString(1),r.getString(3),0,emptyList(),id=r.getString(4),number=r.getInt(0))
                            }
                            queue=library
                            rows=data.toString()
                        }
                        result.success(rows)
                    }
                    "sync"->sync(result,call.arguments==true)
                    "logout"->{
                        batch?.stop()
                        synced=false
                        generation++
                        stop()
                        queue=emptyList()
                        library=emptyList()
                        prefs.edit().remove("number").remove("id").remove("name").remove("ms").apply()
                        snapshot.delete()
                        android.webkit.WebStorage.getInstance().deleteAllData()
                        Journal.add(Event.LOGOUT)
                        result.success(null)
                    }
                    "cacheInfo"->{
                        val rows=library
                        val job=batch
                        downloadsInfo.execute {
                            val info=runCatching {
                                val state=job?.status() ?: listOf(0,0,0,0)
                                val numbers=rows.filter { store.find(it)!=null }.map { it.number }
                                listOf(rows.size,numbers.size,store.bytes()+covers.bytes())+state+numbers
                            }.getOrNull()
                            runOnUiThread {
                                if(info==null) result.error("CACHE_ERROR",null,null) else result.success(info)
                            }
                        }
                    }
                    "saveAll"->{
                        when {
                            !synced || library.isEmpty() -> result.error("STALE",null,null)
                            batch?.running==true || progress>=0 -> result.error("BUSY",null,null)
                            else -> {
                                val job=CacheBatch(library.map{it.copy()},{store.find(it)!=null},
                                    {filesDir.usableSpace>128L*1024*1024}) { t ->
                                    download(t)
                                }
                                batch=job
                                job.start(downloads)
                                result.success(null)
                            }
                        }
                    }
                    "stopBatch"->{batch?.stop();result.success(null)}
                    "state"->{
                        val p=player?.takeUnless{announcing || loading || lastError!=0}
                        val saved=queue.getOrNull(active)?.let { store.find(it)!=null } == true
                        result.success(listOf(active,if(player?.playWhenReady==true)1 else 0,if(announcing)0 else lastError,
                            p?.currentPosition?:0L,(p?.duration?:0L).coerceAtLeast(0L),
                            if(p?.isCurrentMediaItemSeekable==true)1 else 0,if(saved)1 else 0,progress,p?.bufferedPosition?:0L,advances))
                    }
                    "seek"->{
                        val args=call.arguments as List<*>
                        val p=player
                        if(announcing || loading || args[0]!=active || p==null || !p.isCurrentMediaItemSeekable || p.duration<=0){
                            result.error("SEEK",null,null)
                        }else{
                            p.seekTo((args[1] as Number).toLong().coerceIn(0L,p.duration))
                            remember()
                            Journal.add(Event.SEEK,active+1)
                            result.success(null)
                        }
                    }
                    "select"->{
                        val i=call.arguments as Int
                        playCached=offlineOnly
                        order.reset()
                        if(active==i && !loading && !announcing && lastError==0 && player!=null){
                            player?.let{if(it.playWhenReady)it.pause() else it.play()}
                            result.success(null)
                        }else select(i,result)
                    }
                    "cached"->{
                        val offline=call.arguments==true
                        if(offline)refreshCached()
                        val target=if(offline)cachedRows.map{queue[it]} else library
                        if(offline && target.isEmpty()){ result.success("[]"); return@setMethodCallHandler }
                        offlineOnly=offline
                        val rows=JSONArray()
                        target.forEach { t -> rows.put(JSONArray().put(t.number).put(t.artist).put(t.name)
                            .put(t.duration).put(t.id).put("")) }
                        result.success(rows.toString())
                    }
                    "save"->{
                        val t=queue.getOrNull(active)?.copy()
                        if(announcing || loading || t==null || active!=call.arguments || t.url.isEmpty() || progress>=0 || batch?.running==true){
                            result.error("CACHE_ERROR",null,null)
                        }else{
                            progress=0
                            downloads.execute {
                                val ok=download(t,single=true)
                                progress=-1
                                runOnUiThread {
                                    if(ok) result.success(null) else result.error("CACHE_ERROR",null,null)
                                }
                            }
                        }
                    }
                    "clearCache"->{
                        if(progress>=0 || batch?.running==true){ result.error("BUSY",null,null);return@setMethodCallHandler }
                        stop()
                        downloads.execute {
                            val ok=runCatching { store.clear();covers.clear() }.isSuccess
                            runOnUiThread {
                                queue=library
                                offlineOnly=false
                                cachedRows=emptyList()
                                if(ok) result.success(null) else result.error("CACHE_ERROR",null,null)
                            }
                        }
                    }
                    "nativePlayer"->{
                        player?.pause()
                        startActivity(Intent(this,NativePlayerActivity::class.java))
                        result.success(null)
                    }
                    else->result.notImplemented()
                }
            } catch(e:Exception){
                val event=(e as? SyncFailure)?.event ?: if(call.method=="export") Event.EXPORT_ERROR else Event.FORMAT
                Journal.add(event)
                result.error(event.name,null,null)
            }
        }
    }

    private fun sync(result: MethodChannel.Result,startup:Boolean){
        if(updating || batch?.running==true){result.error("BUSY",null,null);return}
        updating=true
        val ticket=generation
        val initialSelection=selection
        val wanted=if(startup && active<0)library.getOrNull(resumeIndex()) else null
        // Playback resolution runs on io, independently of the remaining VK pages.
        syncWorker.execute {
            try {
                val next=Library().sync { row ->
                    if(wanted!=null && wanted.id.isNotEmpty() && row.id==wanted.id &&
                        row.number==wanted.number && row.options.isNotEmpty()){
                        runOnUiThread{
                            val i=row.number-1
                            if(generation==ticket && !isDestroyed && active<0 &&
                                selection==initialSelection && queue.getOrNull(i)===wanted && resumeIndex()==i){
                                queue=queue.toMutableList().also{it[i]=row}
                                select(i,null,prefs.getLong("ms",0),early=true)
                                PlaybackService.controls?.invokeMethod("resuming",null)
                            }
                        }
                    }
                }
                runOnUiThread{
                    updating=false
                    if(ticket!=generation || isDestroyed)return@runOnUiThread
                    if(next.queue.isEmpty() && snapshot.baseFile.exists()){
                        Journal.add(Event.EMPTY)
                        result.error("INCOMPLETE",null,null)
                        finishPendingStep()
                        return@runOnUiThread
                    }
                    val previous=if(startup)queue.getOrNull(active) else null
                    val resumeAfterSync=startup && previous==null && initialSelection==selection
                    if(previous==null && !startup)stop()
                    library=next.queue
                    queue=library
                    failedSources.clear()
                    if(previous!=null){
                        // A sync must not reset ExoPlayer or jump to another occurrence.
                        refreshCached()
                        val index=relocate(previous,queue)
                        if(index<0)stop() else {
                            if(index!=active)order.reset()
                            active=index
                            if(index>=library.size)playCached=true
                            sessionArt(queue[index])
                        }
                    }
                    offlineOnly=playCached
                    artWorker.execute {
                        for(t in next.queue){
                            if(Thread.currentThread().isInterrupted || generation!=ticket)break
                            if(t.covers.isNotEmpty() && store.find(t)!=null)cover(t,true)
                        }
                    }
                    synced=true
                    if(resumeAfterSync){
                        val i=resumeIndex()
                        if(i>=0)select(i,null,prefs.getLong("ms",0))
                    }
                    runCatching {
                        val out=snapshot.startWrite()
                        try {out.write(next.rows.toByteArray());snapshot.finishWrite(out)}
                        catch(e:Exception){snapshot.failWrite(out);throw e}
                    }.onSuccess{Journal.add(Event.SAVED,queue.size)}.onFailure{Journal.add(Event.CACHE_ERROR)}
                    result.success(next.rows)
                    finishPendingStep()
                }
            }catch(e:Exception){
                val event=when(e){
                    is SyncFailure->e.event
                    is java.net.SocketTimeoutException->Event.TIMEOUT
                    is java.io.IOException->Event.NETWORK
                    else->Event.FORMAT
                }
                Journal.add(event)
                runOnUiThread{
                    updating=false
                    if(!isDestroyed && generation==ticket){
                        result.error(event.name,null,null)
                        finishPendingStep()
                    }
                }
            }
        }
    }

    // Never pass WebView cookies to the media CDN. Accept a finite, audio-only
    // DASH manifest or MP4 matching the selected record before handing it to ExoPlayer.
    private fun resolve(song:Song,index:Int):Pair<String,Boolean>? {
        Journal.add(Event.CANDIDATES,index+1,song.options.size)
        for(url in song.options){
            val c=java.net.URL(url).openConnection() as javax.net.ssl.HttpsURLConnection
            try {
                c.connectTimeout=4500
                c.readTimeout=5500
                c.instanceFollowRedirects=false
                c.useCaches=false
                val code=c.responseCode
                val mime=c.contentType.orEmpty().substringBefore(';').trim().lowercase()
                val type=when(mime){
                    "application/dash+xml"->1
                    "application/xml","text/xml"->2
                    "application/octet-stream",""->3
                    "audio/mp4","video/mp4","application/mp4","audio/x-m4a"->4
                    "application/vnd.apple.mpegurl","application/x-mpegurl"->5
                    else->0
                }
                Journal.add(Event.MEDIA_HTTP,index+1,code,type)
                if(code!=200)continue
                if(type==4){
                    c.disconnect()
                    if(Mp4Probe.check(applicationContext,url,song.seconds,index+1)){
                        Journal.add(Event.MP4_READY,index+1)
                        return url to true
                    }
                    continue
                }
                if(type !in 1..3 || c.contentLengthLong>1048576)continue
                val manifest=c.inputStream.use{
                    androidx.media3.exoplayer.dash.manifest.DashManifestParser().parse(android.net.Uri.parse(url),it)
                }
                val duration=manifest.durationMs/1000
                if(manifest.dynamic || manifest.periodCount==0 || kotlin.math.abs(duration-song.seconds)>2){
                    Journal.add(Event.DURATION_MISMATCH,index+1)
                    continue
                }
                val audioOnly=(0 until manifest.periodCount).all { n ->
                    val sets=manifest.getPeriod(n).adaptationSets
                    sets.isNotEmpty() && sets.all { set ->
                        set.type==C.TRACK_TYPE_AUDIO && set.representations.isNotEmpty() &&
                        set.representations.all{it.format.drmInitData==null}
                    }
                }
                if(audioOnly){
                    Journal.add(Event.DASH_READY,index+1)
                    return url to false
                }
                Journal.add(Event.UNSUPPORTED,index+1)
            }catch(_:java.net.SocketTimeoutException){ Journal.add(Event.TIMEOUT,index+1) }
            catch(_:androidx.media3.common.ParserException){Journal.add(Event.FORMAT,index+1)}
            catch(_:java.io.IOException){ Journal.add(Event.NETWORK,index+1) }
            catch(_:Exception){ Journal.add(Event.FORMAT,index+1) }
            finally {c.disconnect()}
        }
        return null
    }

    // During cold start the snapshot has positions but no fresh online sources.
    // Do not silently skip an uncached neighbour while VK is still loading.
    private var afterSync:(()->Unit)?=null
    private fun finishPendingStep(){
        val action=afterSync
        afterSync=null
        action?.invoke()
    }
    private var selection=0
    private fun advance(direction:Int=1, ended:Boolean=false, broken:Boolean=false){
        if(active<0)return
        if(updating && !synced && !playCached && library.isNotEmpty()){
            val adjacent=library[(active+direction+library.size)%library.size]
            if(order.mode==Mode.SHUFFLE || store.find(adjacent)==null){
                val ticket=selection
                afterSync={if(ticket==selection)advance(direction,ended,broken)}
                return
            }
        }
        afterSync=null
        val rows=when {
            playCached -> cachedRows
            !synced -> library.indices.filter{store.find(library[it])!=null}
            else -> library.indices.toList()
        }
        val next=order.step(rows,active,direction,ended,broken)
        if(next==null){
            stop()
            PlaybackService.controls?.invokeMethod("queueStopped",null)
        }else {
            advances++
            select(next,null)
        }
    }

    private fun broken(i:Int){
        if(i!=active || announcing)return
        queue[i].let{sourceStatus(it,true);it.url=""}
        Journal.add(Event.NO_SOURCE,i+1)
        prefs.edit().remove("number").apply()
        loading=false
        started=false
        announcing=true
        start(i)
    }

    private fun select(i:Int,result:MethodChannel.Result?,offset:Long=0,early:Boolean=false){
        val track=queue.getOrNull(i)
        if(track==null){
            result?.error("STALE",null,null)
            return
        }
        if(!synced && !early && store.find(track)==null){
            result?.error("STALE",null,null)
            return
        }
        val ticket=++selection
        remember()
        started=false
        loading=true
        announcing=false
        lastError=0
        player?.pause()
        active=i
        val cached=store.find(track)
        if(cached!=null){
            start(i,cached,offset)
            result?.success(null)
            return
        }
        if((!synced && !early) || playCached){
            stop()
            result?.error("STALE",null,null)
            return
        }
        if(track.options.isEmpty()){
            broken(i)
            result?.success(null)
            return
        }
        if(track.url.isNotEmpty()){
            start(i,offset=offset)
            result?.success(null)
            return
        }
        io.execute {
            val url=runCatching{resolve(track,i)}.getOrNull()
            runOnUiThread{
                if(isDestroyed)return@runOnUiThread
                if(selection!=ticket || track!==queue.getOrNull(i)){
                    result?.error("CANCELLED",null,null)
                    return@runOnUiThread
                }
                if(url==null){
                    broken(i)
                    result?.success(null)
                    return@runOnUiThread
                }
                track.url=url.first
                track.mp4=url.second
                start(i,offset=offset)
                result?.success(null)
            }
        }
    }

    private fun start(i:Int,cached:Song?=null,offset:Long=0){
        val t=queue[i]
        val p=player ?: ExoPlayer.Builder(this).build().apply{
            setAudioAttributes(AudioAttributes.DEFAULT,true)
            setHandleAudioBecomingNoisy(true)
            addListener(object:Player.Listener{
                override fun onPlayerError(error:PlaybackException){
                    if(active<0 || loading)return
                    lastError=error.errorCode
                    Journal.add(Event.PLAYER_ERROR,active+1,lastError)
                    val ticket=selection
                    handler.post{
                        if(ticket==selection){
                            if(announcing)advance(broken=true)
                            else if(error.errorCode in 2000..3999 && store.find(queue[active])==null)broken(active)
                            else player?.pause()
                        }
                    }
                }
                override fun onIsPlayingChanged(isPlaying:Boolean){
                    handler.removeCallbacks(checkpoint)
                    if(announcing || loading)return
                    if(isPlaying){
                        started=true
                        order.playing()
                        handler.post(checkpoint)
                    }else remember()
                    if(isPlaying){
                        queue.getOrNull(active)?.let{sourceStatus(it,false)}
                        Journal.add(Event.PLAYING,active+1)
                    }
                }
                override fun onPlayWhenReadyChanged(ready:Boolean,reason:Int){
                    if(!ready)Journal.add(Event.PAUSE,active+1,reason)
                }
                override fun onEvents(player:Player,events:Player.Events) {
                    if(events.containsAny(Player.EVENT_TIMELINE_CHANGED,Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_PLAYBACK_STATE_CHANGED,Player.EVENT_IS_PLAYING_CHANGED,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED,Player.EVENT_AVAILABLE_COMMANDS_CHANGED))updateSession()
                }
                override fun onPlaybackStateChanged(state:Int){
                    if(state!=Player.STATE_ENDED || loading || active<0)return
                    val ticket=selection
                    val cue=announcing
                    handler.post{
                        if(ticket==selection){
                            if(!cue)Journal.add(Event.ENDED,active+1)
                            advance(ended=!cue,broken=cue)
                        }
                    }
                }
            })
        }.also{player=it}
        active=i
        sessionArt(t)
        lastError=0
        Journal.add(Event.PLAYER,i+1)
        loading=false
        if(announcing){
            p.setMediaItem(MediaItem.fromUri("android.resource://$packageName/${R.raw.broken}"))
        }else if(cached!=null){
            Journal.add(Event.CACHE_PLAY,t.number)
            p.setMediaSource(store.source(cached))
        }else p.setMediaItem(t.media())
        if(offset>0 && (t.seconds<=0 || offset<t.seconds*1000L))p.seekTo(offset)
        p.prepare()
        p.play()
    }
    private fun updateSession(){
        val t=queue.getOrNull(active) ?:return
        val p=player ?:return
        val intent=Intent(this,PlaybackService::class.java).putExtra("title",t.name)
            .putExtra("artId",t.id)
            .putExtra("artist",t.artist).putExtra("playing",p.playWhenReady)
            .putExtra("moving",p.isPlaying).putExtra("position",p.currentPosition)
            .putExtra("duration",if(p.duration>0)p.duration else t.seconds*1000L)
            .putExtra("seekable",p.isCurrentMediaItemSeekable && p.duration>0)
            .putExtra("time",android.os.SystemClock.elapsedRealtime())
        runCatching{startForegroundService(intent)}.onFailure{Journal.add(Event.PLAYER_ERROR,active+1,-1)}
    }
    private fun stop(){
        afterSync=null
        remember()
        selection++
        handler.removeCallbacks(checkpoint)
        announcing=false
        started=false
        loading=false
        playCached=false
        order.reset()
        active=-1
        PlaybackService.artwork=null
        lastError=0
        player?.release()
        player=null
        stopService(Intent(this,PlaybackService::class.java))
    }

    override fun onDestroy(){
        generation++
        stop()
        batch?.stop()
        previews.shutdownNow()
        artWorker.shutdownNow()
        downloadsInfo.shutdown()
        downloads.shutdown()
        PlaybackService.seek=null
        syncWorker.shutdownNow()
        io.shutdownNow()
        PlaybackService.controls=null
        super.onDestroy()
    }
    private var pendingText: String? = null
    private var savingLibrary=false
    private fun saveText(name:String,content:String){
        pendingText=content
        savingLibrary=name=="VKtest-tracks.txt"
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type="text/plain"
            putExtra(Intent.EXTRA_TITLE,name)
        },802)
    }
    private fun exportLog(share:Boolean) {
        Journal.add(Journal.Event.EXPORT)
        val content=Journal.read()
        if (!share) {
            saveText("VKtest-log.txt",content)
            return
        }
        val folder=java.io.File(cacheDir,"reports").apply{ mkdirs() }
        val file=java.io.File(folder,"VKtest-log.txt")
        file.writeText(content)
        val uri=androidx.core.content.FileProvider.getUriForFile(this,"$packageName.reports",file)
        val intent=android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type="text/plain"
            putExtra(android.content.Intent.EXTRA_STREAM,uri)
            clipData=android.content.ClipData.newRawUri("VKtest",uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(android.content.Intent.createChooser(intent,"Поделиться журналом"))
    }
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:android.content.Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode!=802)return
        val text=pendingText ?: return
        pendingText=null
        if(resultCode!=RESULT_OK)return
        val success=runCatching {
            requireNotNull(contentResolver.openOutputStream(requireNotNull(data?.data),"wt")).use{it.write(text.toByteArray())}
        }.isSuccess
        if(!success)Journal.add(Journal.Event.EXPORT_ERROR)
        android.widget.Toast.makeText(this,if(!success)"Ошибка сохранения" else if(savingLibrary)"Список сохранён" else "Журнал сохранён",android.widget.Toast.LENGTH_LONG).show()
    }
}
