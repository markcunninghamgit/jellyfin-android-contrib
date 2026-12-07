package org.jellyfin.mobile.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jellyfin.mobile.data.dao.ServerDao
import org.jellyfin.mobile.data.dao.UserDao
import org.jellyfin.mobile.data.entity.ServerEntity
import org.jellyfin.mobile.data.entity.ServerUser
import org.jellyfin.mobile.data.entity.UserEntity
import org.jellyfin.sdk.Jellyfin
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.DeviceInfo
import java.util.UUID

class ApiClientController(
    private val appPreferences: AppPreferences,
    private val jellyfin: Jellyfin,
    private val apiClient: ApiClient,
    private val serverDao: ServerDao,
    private val userDao: UserDao,
    private val serverHeadersManager: ServerHeadersManager,
) {
    private val baseDeviceInfo: DeviceInfo
        get() = jellyfin.options.deviceInfo!!

    /**
     * Store server with [hostname] and [customHeaders] in the database.
     */
    suspend fun setupServer(hostname: String, customHeaders: Map<String, String> = emptyMap()) {
        val serverId = withContext(Dispatchers.IO) {
            val id = serverDao.getServerByHostname(hostname)?.id ?: serverDao.insert(hostname)
            serverDao.updateCustomHeaders(id, customHeaders)
            id
        }
        appPreferences.currentServerId = serverId
        apiClient.update(baseUrl = hostname)
        serverHeadersManager.setCurrentServer(hostname, customHeaders)
    }

    suspend fun setupUser(serverId: Long, userId: UUID, accessToken: String) {
        appPreferences.currentUserId = withContext(Dispatchers.IO) {
            userDao.upsert(serverId, userId, accessToken)
        }
        configureApiClientUser(userId, accessToken)
    }

    suspend fun loadSavedServer(): ServerEntity? {
        val server = withContext(Dispatchers.IO) {
            val serverId = appPreferences.currentServerId ?: return@withContext null
            serverDao.getServer(serverId)
        }
        configureApiClientServer(server)
        return server
    }

    suspend fun loadSavedUser(): UserEntity? = withContext(Dispatchers.IO) {
        val userId = appPreferences.currentUserId ?: return@withContext null
        userDao.getUser(userId)
    }

    suspend fun loadSavedServerUser(): ServerUser? {
        val serverUser = withContext(Dispatchers.IO) {
            val serverId = appPreferences.currentServerId ?: return@withContext null
            val userId = appPreferences.currentUserId ?: return@withContext null
            userDao.getServerUser(serverId, userId)
        }

        configureApiClientServer(serverUser?.server)

        if (serverUser?.user?.accessToken != null) {
            configureApiClientUser(serverUser.user.userId, serverUser.user.accessToken)
        } else {
            resetApiClientUser()
        }

        return serverUser
    }

    suspend fun loadPreviouslyUsedServers(): List<ServerEntity> = withContext(Dispatchers.IO) {
        serverDao.getAllServers().filterNot { server ->
            server.id == appPreferences.currentServerId
        }
    }

    private fun configureApiClientServer(server: ServerEntity?) {
        apiClient.update(baseUrl = server?.hostname)
        serverHeadersManager.setCurrentServer(server?.hostname, server?.customHeaders.orEmpty())
    }

    private fun configureApiClientUser(userId: UUID, accessToken: String) {
        apiClient.update(
            accessToken = accessToken,
            // Derive a per-user device id that is a well-formed UUID: the
            // server parses device ids as GUIDs on the websocket auth path
            // but uses the raw string on REST, so a malformed id (e.g. the
            // base id with the user UUID appended verbatim) makes one device
            // resolve to two different sessions, and SyncPlay updates sent
            // over the websocket never reach the session that joined.
            deviceInfo = baseDeviceInfo.copy(id = userDeviceId(userId)),
        )
    }

    private fun resetApiClientUser() {
        apiClient.update(
            accessToken = null,
            deviceInfo = baseDeviceInfo,
        )
    }

    private fun userDeviceId(userId: UUID): String =
        UUID.nameUUIDFromBytes((baseDeviceInfo.id + userId.toString()).toByteArray()).toString()

    fun getApiClient(server: Long, user: Long): ApiClient {
        val serverUser = userDao.getServerUser(server, user) ?: error("Invalid server user combination (server=$server, user=$user)")

        return jellyfin.createApi(
            baseUrl = serverUser.server.hostname,
            accessToken = serverUser.user.accessToken,
            deviceInfo = baseDeviceInfo.copy(id = userDeviceId(serverUser.user.userId)),
        )
    }
}
