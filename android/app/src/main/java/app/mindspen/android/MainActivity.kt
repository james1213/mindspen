package app.mindspen.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.mindspen.android.ui.MindsPenScreen
import app.mindspen.android.ui.editor.EditorScreen
import app.mindspen.android.ui.login.LoginScreen
import app.mindspen.android.ui.notes.NotesScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as MindsPenApp).container
        setContent { MindsPenScreen(container.theme) { AppRoot(container) } }
    }
}

@Composable
private fun AppRoot(container: AppContainer) {
    val session by container.session.session.collectAsStateWithLifecycle()
    val user = session?.userId
    if (user == null) {
        // Ekrany poprzedniej osoby (z treścią jej notatek) znikają z pamięci
        val screens = LocalViewModelStoreOwner.current
        LaunchedEffect(Unit) { screens?.viewModelStore?.clear() }
        LoginScreen(container)
        return
    }
    key(user) { UserScreens(container) }
}

@Composable
private fun UserScreens(container: AppContainer) {
    val nav = rememberNavController()
    NavHost(navController = nav, startDestination = "notes") {
        composable("notes") {
            NotesScreen(container, openNote = { id, isNew -> nav.navigate("note/$id?new=$isNew") })
        }
        composable(
            "note/{id}?new={new}",
            arguments = listOf(
                navArgument("id") { type = NavType.StringType },
                navArgument("new") { type = NavType.BoolType; defaultValue = false },
            ),
        ) { entry ->
            EditorScreen(
                container = container,
                noteId = entry.arguments!!.getString("id")!!,
                isNew = entry.arguments!!.getBoolean("new"),
                // Tylko gdy edytor jest na wierzchu — inaczej drugie „wstecz” zamknęłoby też listę
                onBack = { if (nav.currentBackStackEntry == entry) nav.popBackStack() },
            )
        }
    }
}
