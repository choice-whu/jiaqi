package com.example.dateapp

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.example.dateapp.planner.*

class MainActivity : ComponentActivity() {
    private val planner by viewModels<PlannerViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { PlannerScreen(planner) }
    }

    override fun onResume() {
        super.onResume()
        planner.resume()
    }
}
