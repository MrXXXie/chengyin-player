package dev.localaudio.player.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

class LibraryRepository(private val context: Context) {
    private val dao = AppDatabase.get(context).trackDao()

    val tracks: Flow<List<TrackEntity>> = dao.observeAll()

    suspend fun scan(): Int = withContext(Dispatchers.IO) {
        val collection: Uri = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DISPLAY_NAME
        )
        val selection = "${MediaStore.Audio.Media.DURATION} > 0"
        val items = ArrayList<TrackEntity>()
        context.contentResolver.query(
            collection, projection, selection, null,
            "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            fun valid(v: String?): String? {
                val s = v?.trim().orEmpty()
                return s.takeIf { it.isNotEmpty() && !it.equals("<unknown>", true) && it != "—" }
            }
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val displayName = cursor.getString(nameCol) ?: ""
                val lowerName = displayName.lowercase()
                val dsdMime = when {
                    lowerName.endsWith(".dsf") -> "audio/x-dsf"
                    lowerName.endsWith(".dff") -> "audio/x-dff"
                    else -> ""
                }
                val mime = dsdMime.ifEmpty { cursor.getString(mimeCol) ?: "audio/*" }
                val msTitle = cursor.getString(titleCol)?.trim().orEmpty()
                val msArtist = cursor.getString(artistCol)?.trim().orEmpty()
                val msAlbum = cursor.getString(albumCol)?.trim().orEmpty()
                val baseName = displayName.substringBeforeLast('.')
                val tags = LocalTagReader.read(context, trackUri(id), displayName, mime)
                val embeddedTitle = valid(tags.title)
                val embeddedArtist = valid(tags.artist)
                val embeddedAlbum = valid(tags.album)
                val msTitleValid = valid(msTitle) != null && msTitle != displayName && msTitle != baseName
                val title: String
                val titleSource: String
                if (embeddedTitle != null) {
                    title = embeddedTitle
                    titleSource = "embedded"
                } else if (msTitleValid) {
                    title = msTitle
                    titleSource = "mediastore"
                } else {
                    title = LocalTagReader.cleanFilename(displayName)
                    titleSource = "filename"
                }
                val artist = embeddedArtist ?: valid(msArtist) ?: ""
                val album = embeddedAlbum ?: valid(msAlbum) ?: ""
                val tagSource = when {
                    embeddedTitle != null || embeddedArtist != null || embeddedAlbum != null -> "embedded"
                    msTitleValid || valid(msArtist) != null || valid(msAlbum) != null -> "mediastore"
                    else -> "filename"
                }
                val codec = tags.codec.ifBlank {
                    when {
                        dsdMime.isNotEmpty() -> "DSD"
                        mime.contains("flac", true) -> "FLAC"
                        mime.contains("mpeg", true) || mime.contains("mp3", true) -> "MP3"
                        mime.contains("wav", true) -> "WAV"
                        else -> mime.substringAfter('/').uppercase().take(8)
                    }
                }
                items.add(
                    TrackEntity(
                        id = id,
                        title = title,
                        artist = artist,
                        album = album,
                        durationMs = cursor.getLong(durCol),
                        mimeType = mime,
                        sizeBytes = cursor.getLong(sizeCol),
                        displayName = displayName,
                        albumArtist = valid(tags.albumArtist) ?: "",
                        trackNumber = tags.trackNumber,
                        discNumber = tags.discNumber,
                        year = tags.year,
                        genre = valid(tags.genre) ?: "",
                        sampleRate = tags.sampleRate,
                        bitDepth = tags.bitDepth,
                        channels = tags.channels,
                        bitrateKbps = tags.bitrateKbps,
                        codec = codec,
                        tagSource = tagSource,
                        titleSource = titleSource
                    )
                )
            }
        }
        dao.replaceAll(items)
        items.size
    }

    companion object {
        fun trackUri(id: Long): Uri =
            ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
    }
}
