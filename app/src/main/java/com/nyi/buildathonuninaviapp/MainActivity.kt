package com.nyi.buildathonuninaviapp

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FriendVision.install(this)   // teammate's object detector -> obstacle warnings
        setContent { MaterialTheme { AppShell(this@MainActivity) } }
    }

    override fun onDestroy() {
        if (isFinishing) FriendVision.close()
        super.onDestroy()
    }
}
