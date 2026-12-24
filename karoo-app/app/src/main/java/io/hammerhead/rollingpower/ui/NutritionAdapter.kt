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
import io.hammerhead.rollingpower.model.GelType
import io.hammerhead.rollingpower.model.NutritionPoint
import io.hammerhead.rollingpower.pacing.UnitFormatter

class NutritionAdapter(
    private val onEdit: (NutritionPoint) -> Unit,
    private val onDelete: (NutritionPoint) -> Unit
) : ListAdapter<NutritionPoint, NutritionAdapter.PointViewHolder>(DIFF) {

    /** Anzeigeeinheit; folgt dem Karoo-Profil. Punkte bleiben intern in Kilometern. */
    var formatter: UnitFormatter = UnitFormatter.METRIC
        set(value) {
            val unitChanged = field.unit != value.unit
            field = value
            if (unitChanged) notifyItemRangeChanged(0, itemCount)
        }

    fun setPoints(points: List<NutritionPoint>) {
        submitList(points.sortedBy { it.atKm })
    }

    fun getItems(): List<NutritionPoint> = currentList.toList()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PointViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_nutrition_point, parent, false)
        return PointViewHolder(view)
    }

    override fun onBindViewHolder(holder: PointViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class PointViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvDistance: TextView = itemView.findViewById(R.id.tv_point_distance)
        private val tvType: TextView = itemView.findViewById(R.id.tv_point_type)
        private val btnEdit: Button = itemView.findViewById(R.id.btn_edit_point)
        private val btnDelete: Button = itemView.findViewById(R.id.btn_delete_point)

        fun bind(point: NutritionPoint) {
            tvDistance.text = formatter.formatDistance(point.atKm)
            tvType.setText(
                if (point.type == GelType.CAFFEINE) {
                    R.string.gel_type_caffeine
                } else {
                    R.string.gel_type_normal
                }
            )
            btnEdit.setOnClickListener { onEdit(point) }
            btnDelete.setOnClickListener { onDelete(point) }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<NutritionPoint>() {
            override fun areItemsTheSame(oldItem: NutritionPoint, newItem: NutritionPoint) =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: NutritionPoint, newItem: NutritionPoint) =
                oldItem == newItem
        }
    }
}
