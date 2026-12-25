package dev.arrhub.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableStateFlow

/** "Manage buttons" in Settings: whether title pages show their Manage panel. On unless switched off. */
object ManageButtons {
    private val state = MutableStateFlow<Boolean?>(null)
    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("look", Context.MODE_PRIVATE)
    fun flow(ctx: Context): MutableStateFlow<Boolean?> { if (state.value == null) state.value = prefs(ctx).getBoolean("manage", true); return state }
    fun reload(ctx: Context) { state.value = prefs(ctx).getBoolean("manage", true) }
    fun set(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean("manage", on).apply(); state.value = on }
}

@Composable
fun rememberManageShown(): Boolean {
    val on by ManageButtons.flow(LocalContext.current).collectAsState()
    return on != false
}
