package com.ubour.vpn.ui

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.ubour.vpn.R
import com.ubour.vpn.databinding.ItemWarpEndpointBinding
import com.ubour.vpn.warp.EndpointCheckState
import com.ubour.vpn.warp.WarpEndpointStatus
import java.util.Locale

class WarpEndpointsAdapter(
    private val items: MutableList<WarpEndpointStatus>,
    private var selectedManualKey: String?,
    private var activeConnectedKey: String? = null,
    private val onSelectEndpoint: (WarpEndpointStatus) -> Unit,
    private val onTestSingleEndpoint: (WarpEndpointStatus) -> Unit,
    private val onMeasureSpeed: (WarpEndpointStatus) -> Unit
) : RecyclerView.Adapter<WarpEndpointsAdapter.ViewHolder>() {

    var isFullScanRunning: Boolean = false

    inner class ViewHolder(val binding: ItemWarpEndpointBinding) :
        RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemWarpEndpointBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        val ctx = holder.itemView.context

        val isSelected = item.key == selectedManualKey
        val isActiveConnected = !activeConnectedKey.isNullOrBlank() && item.key == activeConnectedKey
        holder.binding.tvEndpointAddress.text = "${item.host}:${item.port}"
        holder.binding.tvEndpointNote.text = if (isActiveConnected) {
            ctx.getString(R.string.warp_endpoint_active_badge, item.noteArabic)
        } else {
            item.noteArabic
        }

        holder.binding.itemEndpointRoot.setBackgroundResource(
            if (isSelected || isActiveConnected) R.drawable.bg_card_selected else R.drawable.bg_mode_pill
        )

        val emerald = ContextCompat.getColor(ctx, R.color.accent_emerald)
        val amber = ContextCompat.getColor(ctx, R.color.accent_amber)
        val crimson = ContextCompat.getColor(ctx, R.color.status_disconnected)
        val muted = ContextCompat.getColor(ctx, R.color.text_muted)

        when (item.checkState) {
            EndpointCheckState.UNTESTED -> {
                holder.binding.viewEndpointDot.backgroundTintList = ColorStateList.valueOf(muted)
                holder.binding.tvEndpointStatus.setTextColor(muted)
                holder.binding.tvEndpointStatus.text = ctx.getString(R.string.endpoint_state_untested)
            }
            EndpointCheckState.TESTING -> {
                holder.binding.viewEndpointDot.backgroundTintList = ColorStateList.valueOf(amber)
                holder.binding.tvEndpointStatus.setTextColor(amber)
                holder.binding.tvEndpointStatus.text = ctx.getString(R.string.endpoint_state_testing)
            }
            EndpointCheckState.WORKING -> {
                holder.binding.viewEndpointDot.backgroundTintList = ColorStateList.valueOf(emerald)
                holder.binding.tvEndpointStatus.setTextColor(emerald)
                val spd = item.speedMbps
                val loc = item.locationArabic
                holder.binding.tvEndpointStatus.text = when {
                    spd != null && !loc.isNullOrBlank() -> {
                        ctx.getString(
                            R.string.endpoint_state_working_speed_location,
                            item.latencyMs,
                            String.format(Locale.US, "%.1f", spd),
                            loc
                        )
                    }
                    spd != null -> {
                        ctx.getString(
                            R.string.endpoint_state_working_speed,
                            item.latencyMs,
                            String.format(Locale.US, "%.1f", spd)
                        )
                    }
                    !loc.isNullOrBlank() -> {
                        ctx.getString(
                            R.string.endpoint_state_working_location,
                            item.latencyMs,
                            loc
                        )
                    }
                    else -> {
                        ctx.getString(R.string.endpoint_state_working, item.latencyMs)
                    }
                }
            }
            EndpointCheckState.FAILED -> {
                holder.binding.viewEndpointDot.backgroundTintList = ColorStateList.valueOf(crimson)
                holder.binding.tvEndpointStatus.setTextColor(crimson)
                holder.binding.tvEndpointStatus.text = ctx.getString(R.string.endpoint_state_failed)
            }
        }

        holder.binding.btnTestEndpoint.text = if (item.isSingleTesting) {
            ctx.getString(R.string.btn_testing_single)
        } else {
            ctx.getString(R.string.btn_test_single)
        }
        holder.binding.btnTestEndpoint.isEnabled = !item.isSingleTesting && !item.isSpeedTesting

        holder.binding.btnMeasureSpeed.text = if (item.isSpeedTesting) {
            ctx.getString(R.string.btn_measuring_speed)
        } else {
            ctx.getString(R.string.btn_measure_speed)
        }
        holder.binding.btnMeasureSpeed.isEnabled = !item.isSpeedTesting && !item.isSingleTesting

        holder.binding.itemEndpointRoot.setOnClickListener {
            onSelectEndpoint(item)
        }
        holder.binding.btnTestEndpoint.setOnClickListener {
            val adapterPos = holder.adapterPosition
            if (adapterPos != RecyclerView.NO_POSITION) {
                onTestSingleEndpoint(items[adapterPos])
            }
        }
        holder.binding.btnMeasureSpeed.setOnClickListener {
            val adapterPos = holder.adapterPosition
            if (adapterPos != RecyclerView.NO_POSITION) {
                onMeasureSpeed(items[adapterPos])
            }
        }
    }

    override fun getItemCount(): Int = items.size

    fun updateItems(newItems: List<WarpEndpointStatus>) {
        val oldItems = items.map { it.copy() }
        val diffResult = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldItems.size
            override fun getNewListSize(): Int = newItems.size

            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                return oldItems[oldItemPosition].key == newItems[newItemPosition].key
            }

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                return oldItems[oldItemPosition] == newItems[newItemPosition]
            }
        })
        items.clear()
        items.addAll(newItems.map { it.copy() })
        diffResult.dispatchUpdatesTo(this)
    }

    fun setSelectedManualEndpoint(key: String?) {
        val prevKey = selectedManualKey
        if (prevKey == key) return
        selectedManualKey = key
        items.forEachIndexed { idx, item ->
            if (item.key == prevKey || item.key == key) {
                notifyItemChanged(idx)
            }
        }
    }

    fun setActiveConnectedEndpoint(key: String?) {
        val prevKey = activeConnectedKey
        if (prevKey == key) return
        activeConnectedKey = key
        items.forEachIndexed { idx, item ->
            if (item.key == prevKey || item.key == key) {
                notifyItemChanged(idx)
            }
        }
    }
}
