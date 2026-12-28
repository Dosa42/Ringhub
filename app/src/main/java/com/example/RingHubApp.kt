package com.example

import android.app.Application
import com.example.data.ai.ClaudeOAuthManager
import com.example.data.ai.RingAgentEngine
import com.example.data.mcp.McpClient
import com.example.data.mcp.RingRepository
import com.example.data.network.NetworkMonitor
import com.example.data.network.TransportRouter
import com.example.data.network.WsPtyClient
import com.example.data.store.MacroRepository
import com.example.data.store.RingConfigStore
import com.example.data.store.RingDatabase
import com.example.data.transfer.FileTransferManager

class AppContainer(app: Application) {
    val configStore = RingConfigStore(app)
    val database = RingDatabase.getInstance(app)
    val macroRepository = MacroRepository(database.macroDao(), database.shellHistoryDao())
    val networkMonitor = NetworkMonitor(app)
    val transportRouter = TransportRouter()
    val mcpClient = McpClient()
    val ringRepository = RingRepository(mcpClient, transportRouter)
    val transferManager = FileTransferManager(app, ringRepository, database.transferTaskDao())
    val claudeOAuthManager = ClaudeOAuthManager(configStore, ringRepository)
    val agentEngine = RingAgentEngine(ringRepository, transferManager, claudeOAuthManager)
    val wsPtyClient = WsPtyClient()
}

class RingHubApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
