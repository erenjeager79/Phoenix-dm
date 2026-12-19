package app.flux.dm

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Small private history for downloads started through FLUX; system-managed transfers are marked as handed off. */
object DownloadHistory {
    private const val PREFERENCES = "download_history"
    private const val RECORDS = "records"
    private const val MAX_RECORDS = 100

    data class Record(
        val id: String,
        val name: String,
        val status: String,
        val progress: Int,
        val updatedAt: Long,
        val downloadManagerId: Long? = null
    )

    @Synchronized
    fun update(
        context: Context,
        id: String,
        name: String,
        status: String,
        progress: Int = 0,
        downloadManagerId: Long? = null
    ) {
        val previous = read(context).firstOrNull { it.id == id }
        val records = read(context).filterNot { it.id == id }.toMutableList()
        records.add(0, Record(
            id, name, status, progress.coerceIn(0, 100), System.currentTimeMillis(),
            downloadManagerId ?: previous?.downloadManagerId
        ))
        val json = JSONArray()
        records.take(MAX_RECORDS).forEach { record ->
            json.put(JSONObject().apply {
                put("id", record.id)
                put("name", record.name)
                put("status", record.status)
                put("progress", record.progress)
                put("updatedAt", record.updatedAt)
                put("downloadManagerId", record.downloadManagerId ?: JSONObject.NULL)
            })
        }
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit().putString(RECORDS, json.toString()).apply()
    }

    @Synchronized
    fun read(context: Context): List<Record> {
        val raw = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString(RECORDS, null)
            ?: return emptyList()
        return runCatching {
            val json = JSONArray(raw)
            (0 until json.length()).mapNotNull { index ->
                val item = json.optJSONObject(index) ?: return@mapNotNull null
                Record(
                    item.optString("id"), item.optString("name"), item.optString("status"),
                    item.optInt("progress").coerceIn(0, 100), item.optLong("updatedAt"),
                    if (item.isNull("downloadManagerId")) null else item.optLong("downloadManagerId")
                )
            }
        }.getOrDefault(emptyList())
    }
}
