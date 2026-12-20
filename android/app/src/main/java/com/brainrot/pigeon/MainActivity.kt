package com.brainrot.pigeon

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import com.brainrot.pigeon.ui.AppTab
import com.brainrot.pigeon.ui.PigeonRoot
import com.brainrot.pigeon.ui.SplashOverlay
import com.brainrot.pigeon.ui.theme.PigeonTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private var requestedTab by mutableStateOf(AppTab.PROFILE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        requestedTab = tabFromIntent(intent) ?: AppTab.PROFILE
        val container = (application as PigeonApp).container

        setContent {
            PigeonTheme {
                var showSplash by remember { mutableStateOf(true) }
                Box(Modifier.fillMaxSize()) {
                    PigeonRoot(
                        container = container,
                        requestedTab = requestedTab,
                    )
                    // على Android 12+ شاشة النظام نفسها تعرض الشعار والنص وتختفي،
                    // فلا نضيف فوقها إلا على الإصدارات الأقدم.
                    if (showSplash && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                        SplashOverlay(onFinished = { showSplash = false })
                    }
                }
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
        tabFromIntent(intent)?.let { requestedTab = it }
    }

    private fun tabFromIntent(intent: Intent?): AppTab? =
        when (intent?.getStringExtra(EXTRA_TAB)) {
            AppTab.PROFILE.name -> AppTab.PROFILE
            AppTab.SAVED.name -> AppTab.SAVED
            else -> null
        }

    companion object {
        const val EXTRA_TAB = "com.brainrot.pigeon.extra.TAB"
    }
}
