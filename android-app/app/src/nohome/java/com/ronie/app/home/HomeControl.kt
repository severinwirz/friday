package com.ronie.app.home

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// Build without the Google Home SDK (gradle property friday.home=false): same API, does nothing.

data class HomeThing(val name: String, val room: String, val kind: String)

object HomeControl {
    val granted: StateFlow<Boolean?> = MutableStateFlow(false)
    val things: StateFlow<List<HomeThing>> = MutableStateFlow(emptyList())
    fun attach(activity: ComponentActivity) {}
    suspend fun refresh(context: Context) {}
    suspend fun requestAccess(context: Context): String = "Google Home ist in dieser Version nicht eingebaut"
    suspend fun run(context: Context, action: String, target: String, value: Double?): Map<String, String> =
        mapOf("error" to "Google Home ist in dieser Friday-Version nicht eingebaut.")
}

@Composable
fun GoogleHomeSection() {}
