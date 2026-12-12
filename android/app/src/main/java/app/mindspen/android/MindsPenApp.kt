package app.mindspen.android

import android.app.Application
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.launch
import app.mindspen.android.capture.QuickCaptureActivity

class MindsPenApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        ProcessLifecycleOwner.get().lifecycle.addObserver(container.socket)
        if (container.session.current() != null) container.scheduler.schedulePeriodic()
        // Sesja sprzed 0.3 nie zna roli (administrator widzi „Zaproszenia”) — uzupełniamy ją w tle
        if (container.session.current()?.let { it.role == null } == true) {
            container.scope.launch { runCatching { container.api.refreshProfile() } }
        }
        // Długie przytrzymanie ikony → „Nowa notatka”
        ShortcutManagerCompat.pushDynamicShortcut(
            this,
            ShortcutInfoCompat.Builder(this, "new_note")
                .setShortLabel(getString(R.string.shortcut_new_note))
                .setIcon(IconCompat.createWithResource(this, R.mipmap.ic_launcher))
                .setIntent(Intent(this, QuickCaptureActivity::class.java).setAction(Intent.ACTION_VIEW))
                .build(),
        )
    }
}
