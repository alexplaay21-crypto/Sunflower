package com.sunflower.utilityproxy.widget

import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import com.sunflower.utilityproxy.data.local.ServerDao
import com.sunflower.utilityproxy.tunnel.TunnelManager
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class SunflowerWidgetReceiver : GlanceAppWidgetReceiver() {

    @Inject
    lateinit var tunnelManager: TunnelManager

    @Inject
    lateinit var serverDao: ServerDao

    override val glanceAppWidget: GlanceAppWidget
        get() = SunflowerWidget(tunnelManager, serverDao)
}
