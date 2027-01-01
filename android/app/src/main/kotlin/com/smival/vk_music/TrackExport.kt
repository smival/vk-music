package com.smival.vk_music

import org.json.JSONArray

// Export the original library, never the filtered offline queue.
internal fun exportTracks(library:List<Song>):String {
    val rows=JSONArray()
    for (song in library) {
        rows.put(JSONArray().put(song.number).put(song.artist).put(song.name).put(song.duration))
    }
    return rows.toString(1)
}
