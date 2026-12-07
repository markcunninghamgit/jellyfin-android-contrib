package org.jellyfin.mobile.data.entity

import android.os.Parcelable
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.parcelize.Parcelize
import org.jellyfin.mobile.data.entity.ServerEntity.Key.HOSTNAME
import org.jellyfin.mobile.data.entity.ServerEntity.Key.TABLE_NAME

@Parcelize
@Entity(tableName = TABLE_NAME, indices = [Index(value = arrayOf(HOSTNAME), unique = true)])
data class ServerEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = ID)
    val id: Long,
    @ColumnInfo(name = HOSTNAME)
    val hostname: String,
    @ColumnInfo(name = LAST_USED_TIMESTAMP)
    val lastUsedTimestamp: Long,
    /**
     * Custom HTTP headers to attach to every request made to this server, e.g. the
     * `CF-Access-Client-Id` / `CF-Access-Client-Secret` pair used to authenticate against a
     * Cloudflare Access (Zero Trust) policy placed in front of the server.
     */
    @ColumnInfo(name = CUSTOM_HEADERS, defaultValue = "")
    val customHeaders: Map<String, String> = emptyMap(),
) : Parcelable {
    constructor(hostname: String) : this(0, hostname, System.currentTimeMillis())

    companion object Key {
        const val TABLE_NAME = "server"
        const val ID = "id"
        const val HOSTNAME = "hostname"
        const val LAST_USED_TIMESTAMP = "last_used_timestamp"
        const val CUSTOM_HEADERS = "custom_headers"
    }
}
