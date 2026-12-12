package app.mindspen.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
    if (session == null) {
        LoginScreen(container)
        return
    }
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
                onBack = { nav.popBackStack() },
            )
        }
    }
}
