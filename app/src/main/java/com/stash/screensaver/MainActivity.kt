package com.stash.screensaver

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Launcher entry point: check the server, open this app's settings directly, or jump to the
 * system Screen saver picker. The direct settings button matters on TV — some launchers bury the
 * per-dream settings gear where a remote cannot reach it.
 */
class MainActivity : AppCompatActivity() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val client = StashClient()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val status = findViewById<TextView>(R.id.tv_status)
        val testButton = findViewById<Button>(R.id.btn_test_connection)
        val appSettingsButton = findViewById<Button>(R.id.btn_open_app_settings)
        val systemSettingsButton = findViewById<Button>(R.id.btn_open_settings)

        appSettingsButton.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        testButton.setOnClickListener {
            status.setText(R.string.status_testing)
            scope.launch {
                val result = client.testConnection(AppConfig.load(this@MainActivity))
                status.text = getString(R.string.status_format, result)
            }
        }

        systemSettingsButton.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_DREAM_SETTINGS))
            } catch (e: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                } catch (e2: Exception) {
                    status.setText(R.string.could_not_open_settings)
                }
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
