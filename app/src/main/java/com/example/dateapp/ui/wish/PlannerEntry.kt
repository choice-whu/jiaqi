package com.example.dateapp.ui.wish

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.example.dateapp.BuildConfig

@Composable
fun PlannerEntry() {
    val context = LocalContext.current
    val settings = remember { context.getSharedPreferences("planner", 0) }
    var address by remember {
        mutableStateOf(settings.getString("url", BuildConfig.PLANNER_URL).orEmpty())
    }
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Text("规划武汉双人行程  ↗")
    }
    if (open) {
        val uri = Uri.parse(address.trim())
        val allowed = !uri.host.isNullOrBlank() && uri.userInfo == null &&
            uri.query == null && uri.fragment == null && uri.path.orEmpty() in listOf("", "/") &&
            (uri.scheme == "https" || (BuildConfig.DEBUG && uri.scheme == "http" &&
                uri.host in listOf("10.0.2.2", "127.0.0.1", "localhost")))
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("双人行程规划") },
            text = {
                Column {
                    Text("将在浏览器打开你信任的佳期服务。不会上传本机心愿或定位。")
                    OutlinedTextField(value = address, onValueChange = { address = it },
                        label = { Text("佳期服务地址") }, singleLine = true)
                    if (!allowed) Text("请填写已部署的 HTTPS 服务根地址。")
                }
            },
            confirmButton = {
                TextButton(enabled = allowed, onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                        .onSuccess {
                            settings.edit().putString("url", uri.toString()).apply()
                            open = false
                        }.onFailure { Toast.makeText(context, "无法打开浏览器", Toast.LENGTH_SHORT).show() }
                }) { Text("打开规划页") }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text("返回") } }
        )
    }
}
