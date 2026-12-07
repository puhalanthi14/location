package com.puhalanthi.locateguard.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.puhalanthi.locateguard.R
import com.puhalanthi.locateguard.data.DeviceInfo
import com.puhalanthi.locateguard.databinding.ItemDeviceBinding

class DeviceAdapter(
    private val onCommandNet: (DeviceInfo, String) -> Unit,
    private val onLocateSms: (DeviceInfo) -> Unit,
    private val onOpenMap: (DeviceInfo) -> Unit
) : RecyclerView.Adapter<DeviceAdapter.ViewHolder>() {

    private var items: List<DeviceInfo> = emptyList()

    fun submitList(list: List<DeviceInfo>) {
        items = list
        notifyDataSetChanged()
    }

    inner class ViewHolder(private val b: ItemDeviceBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(d: DeviceInfo) {
            val ctx = b.root.context
            b.tvDeviceTitle.text = "${d.name} (${d.model})"
            b.tvDeviceOnline.text = if (d.online) "ONLINE" else "OFFLINE"
            b.tvDeviceOnline.setBackgroundResource(
                if (d.online) R.drawable.bg_pill_green else R.drawable.bg_pill_red
            )
            b.tvDeviceOnline.setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (d.online) R.color.status_green else R.color.status_red
                )
            )

            val locStr = if (d.locationEnabled) "Loc ON" else "Loc OFF"
            val wifiStr = if (d.wifiEnabled) "WiFi ON" else "WiFi OFF"
            val dataStr = if (d.mobileDataEnabled) "Data ON" else "Data OFF"
            val batStr = d.batteryLevel?.let { " • Bat $it%${if (d.isCharging) "+" else ""}" } ?: ""
            b.tvDeviceMeta.text = "$locStr • $wifiStr • $dataStr$batStr"

            val ramStr = if (d.ramTotalMb != null) "${d.ramFreeMb}/${d.ramTotalMb}MB RAM" else "RAM ?"
            val diskStr = if (d.storageTotalGb != null) "${d.storageFreeGb}/${d.storageTotalGb}GB Disk" else "Disk ?"
            b.tvDeviceSpecs.text =
                "Android ${d.androidVersion} (API ${d.sdkInt ?: "?"}) • ${d.carrier} (${d.networkType}) • $ramStr • $diskStr"

            val loc = d.lastLocation
            if (loc != null) {
                b.tvDeviceLocation.text =
                    "GPS (${loc.source.uppercase()}): %.5f, %.5f".format(loc.latitude, loc.longitude)
                b.btnOpenMap.visibility = View.VISIBLE
            } else {
                b.tvDeviceLocation.text =
                    if (d.lastStatusNote.isNotBlank()) d.lastStatusNote else "No GPS fix reported yet"
                b.btnOpenMap.visibility = View.GONE
            }

            b.btnLocateNet.setOnClickListener { onCommandNet(d, "ENABLE_LOCATION_AND_REPORT") }
            b.btnLocOffNet.setOnClickListener { onCommandNet(d, "DISABLE_LOCATION") }
            b.btnNetOn.setOnClickListener { onCommandNet(d, "ENABLE_INTERNET") }
            b.btnNetOff.setOnClickListener { onCommandNet(d, "DISABLE_INTERNET") }
            b.btnLocateSms.setOnClickListener { onLocateSms(d) }
            b.btnOpenMap.setOnClickListener { onOpenMap(d) }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val b = ItemDeviceBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(b)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) = holder.bind(items[position])

    override fun getItemCount(): Int = items.size
}
