package com.example.dateapp.planner

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.amap.api.maps.*
import com.amap.api.maps.model.*
import com.example.dateapp.BuildConfig

fun openVenue(context: Context, name: String, red: Boolean = false) {
    val uri =
        if (red)
            "xhsdiscover://search/result"
                .toUri()
                .buildUpon()
                .appendQueryParameter("keyword", "武汉 $name")
                .build()
        else
            "androidamap://poi"
                .toUri()
                .buildUpon()
                .appendQueryParameter("sourceApplication", "佳期")
                .appendQueryParameter("keywords", "武汉 $name")
                .appendQueryParameter("dev", "0")
                .build()
    runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, uri)
                    .setPackage(if (red) "com.xingin.xhs" else "com.autonavi.minimap")
            )
        }
        .onFailure {
            Toast.makeText(context, if (red) "请先安装小红书" else "请先安装高德地图", Toast.LENGTH_SHORT).show()
        }
}

@Composable
internal fun RouteMap(plan: MapPlan) {
    var agreement by remember { mutableStateOf(false) }
    var enabled by remember { mutableStateOf(false) }
    val positions =
        plan.stops
            .mapNotNull { s -> plan.positions?.get(s.id) }
            .filter { it.lng in 113.0..116.0 && it.lat in 29.0..32.0 }
    val mappable = positions.size == plan.stops.size && positions.size >= 2
    if (enabled && mappable) {
        NativeMap(plan, positions)
        Caption(
            if (positions.any { it.estimated }) "部分标记为片区参考点。虚线表示顺序，不代表实际道路。"
            else "高德地点 · 虚线表示站点顺序，出发前请核实实际路线。"
        )
    } else {
        val color = rose
        Box(Modifier.fillMaxWidth().height(78.dp).clip(cardShape).background(blush)) {
            Canvas(Modifier.matchParentSize()) {
                val y = size.height * .39f
                val gap = size.width / plan.stops.size
                drawLine(
                    color.copy(alpha = .6f),
                    Offset(gap / 2, y),
                    Offset(size.width - gap / 2, y),
                    2.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 9f)),
                )
            }
            Row(Modifier.fillMaxSize().padding(top = 14.dp)) {
                plan.stops.forEachIndexed { i, s ->
                    Column(
                        Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier.size(32.dp).background(Color(0xFFAA304B), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                (i + 1).toString(),
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Text(s.type, color = ink, fontSize = 13.sp)
                    }
                }
            }
        }
        if (mappable && BuildConfig.AMAP_API_KEY.isNotBlank()) {
            SmallAction("在佳期查看高德地图", true) { agreement = true }
        }
    }
    if (agreement)
        Confirm(
            "查看站点位置",
            "加载高德地图 SDK 将使用设备和网络信息。不获取你的位置。部分标记是片区参考点。高德隐私政策 https://lbs.amap.com/pages/privacy/ 。可继续使用上方示意图。",
            "同意并查看",
            { agreement = false },
        ) {
            enabled = true
        }
}

@Composable
private fun NativeMap(plan: MapPlan, points: List<Position>) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view =
        remember(plan) {
            runCatching {
                    MapsInitializer.updatePrivacyShow(context, true, true)
                    MapsInitializer.updatePrivacyAgree(context, true)
                    MapView(context).apply { onCreate(null) }
                }
                .getOrNull()
        }
    if (view == null) {
        Caption("暂时无法加载地图，请按下方站点查看路线。")
        return
    }
    DisposableEffect(view, owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> view.onPause()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            view.onPause()
            view.onDestroy()
        }
    }
    AndroidView(
        factory = {
            view.apply {
                val coordinates = points.map { LatLng(it.lat, it.lng) }
                val bounds = LatLngBounds.Builder()
                coordinates.forEachIndexed { i, point ->
                    bounds.include(point)
                    map.addMarker(
                        MarkerOptions().position(point).title("${i+1}. ${plan.stops[i].name}")
                    )
                }
                map.addPolyline(
                    PolylineOptions()
                        .addAll(coordinates)
                        .color(0xFFAA304B.toInt())
                        .setDottedLine(true)
                        .width(7f)
                )
                map.setOnMapLoadedListener {
                    if (isAttachedToWindow)
                        map.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds.build(), 70))
                }
            }
        },
        modifier = Modifier.fillMaxWidth().height(240.dp).clip(cardShape),
    )
}
