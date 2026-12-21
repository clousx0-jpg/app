package com.brainrot.pigeon

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.brainrot.pigeon.ui.AppTab
import com.brainrot.pigeon.ui.PigeonRoot
import com.brainrot.pigeon.ui.theme.PigeonTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private var requestedTab by mutableStateOf(AppTab.PROFILE)
    private var openKey by mutableStateOf(0)
    // الريل الذي طُلب من المشاركة التركيز عليه في الشبكة.
    private var focusReel by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        requestedTab = tabFromIntent(intent) ?: AppTab.PROFILE
        focusReel = intent?.getStringExtra(EXTRA_FOCUS_REEL)
        val container = (application as PigeonApp).container

        setContent {
            PigeonTheme {
                PigeonRoot(
                    container = container,
                    requestedTab = requestedTab,
                    openKey = openKey,
                    focusReel = focusReel,
                    onFocusConsumed = { focusReel = null },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // مع كل عودة للتطبيق (لا مع أول إنشاء فقط): نسحب القائمة من Firebase،
        // فيختفي الريل الذي نُشر على إنستغرام من الواجهة ومن القاعدة معاً.
        lifecycleScope.launch {
            (application as PigeonApp).container.saved.syncFromRemote()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        tabFromIntent(intent)?.let {
            requestedTab = it
            openKey += 1
        }
        focusReel = intent.getStringExtra(EXTRA_FOCUS_REEL)
    }

    private fun tabFromIntent(intent: Intent?): AppTab? =
        when (intent?.getStringExtra(EXTRA_TAB)) {
            AppTab.PROFILE.name -> AppTab.PROFILE
            AppTab.SAVED.name -> AppTab.SAVED
            else -> null
        }

    companion object {
        const val EXTRA_TAB = "com.brainrot.pigeon.extra.TAB"
        const val EXTRA_FOCUS_REEL = "com.brainrot.pigeon.extra.FOCUS_REEL"
    }
}
