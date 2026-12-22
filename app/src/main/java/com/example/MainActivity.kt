package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.capabilities.documents.SharedDocumentInbox
import com.example.ui.MurScreen
import com.example.ui.theme.MurTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureAppCheck(this, intent)
        if (savedInstanceState == null) {
            handleShareIntent(intent)
        }
        enableEdgeToEdge()
        setContent {
            MurTheme {
                MurScreen()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        configureAppCheck(this, intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(incoming: Intent?) {
        if (incoming == null) return
        if ((incoming.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return
        val extraReferrer = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            incoming.getParcelableExtra(Intent.EXTRA_REFERRER, android.net.Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            incoming.getParcelableExtra(Intent.EXTRA_REFERRER)
        }
        val accepted = SharedDocumentInbox.enqueueFromIntent(
            context = applicationContext,
            intent = incoming,
            referrerUri = referrer ?: extraReferrer,
        )
        if (accepted) {
            // Clear action so recreating the activity never re-imports the same share intent.
            incoming.action = Intent.ACTION_MAIN
        }
    }
}