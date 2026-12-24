package io.hammerhead.rollingpower.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import io.hammerhead.rollingpower.R
import io.hammerhead.rollingpower.model.PacingSegment
import io.hammerhead.rollingpower.pacing.UnitFormatter

class SegmentAdapter(
    private val onEdit: (PacingSegment) -> Unit,
    private val onDelete: (PacingSegment) -> Unit
) : ListAdapter<PacingSegment, SegmentAdapter.SegmentViewHolder>(DIFF) {

    /** Anzeigeeinheit; folgt dem Karoo-Profil. Segmente bleiben intern in Kilometern. */
    var formatter: UnitFormatter = UnitFormatter.METRIC
        set(value) {
            if (field.unit != value.unit) {
                field = value
                notifyItemRangeChanged(0, itemCount)
            } else {
                field = value
            }
        }

    /** Immer nach Startdistanz sortiert, damit die Auflösung deterministisch bleibt. */
    fun setSegments(list: List<PacingSegment>) {
        submitList(list.sortedBy { it.startKm })
    }

    fun getItems(): List<PacingSegment> = currentList.toList()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SegmentViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_pacing_segment, parent, false)
        return SegmentViewHolder(view)
    }

    override fun onBindViewHolder(holder: SegmentViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class SegmentViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvRange: TextView = itemView.findViewById(R.id.tv_segment_range)
        private val tvWatts: TextView = itemView.findViewById(R.id.tv_segment_watts)
        private val tvWPrime: TextView = itemView.findViewById(R.id.tv_segment_wprime)
        private val btnEdit: Button = itemView.findViewById(R.id.btn_edit_segment)
        private val btnDelete: Button = itemView.findViewById(R.id.btn_delete_segment)

        fun bind(segment: PacingSegment) {
            tvRange.text = formatter.formatRange(segment.startKm, segment.endKm)
            tvWatts.text = itemView.context.getString(
                R.string.segment_target_fmt,
                segment.targetWatts
            )
            // Die W′-Untergrenze steht nur dort, wo eine gesetzt ist — sonst wäre in jeder
            // Zeile eine Leerstelle.
            val floor = segment.wPrimeFloorPercent
            if (floor != null) {
                tvWPrime.visibility = View.VISIBLE
                tvWPrime.text = itemView.context.getString(R.string.segment_floor_fmt, floor)
            } else {
                tvWPrime.visibility = View.GONE
            }
            btnEdit.setOnClickListener { onEdit(segment) }
            btnDelete.setOnClickListener { onDelete(segment) }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<PacingSegment>() {
            override fun areItemsTheSame(oldItem: PacingSegment, newItem: PacingSegment) =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: PacingSegment, newItem: PacingSegment) =
                oldItem == newItem
        }
    }
}
