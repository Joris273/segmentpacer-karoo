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
import io.hammerhead.rollingpower.data.PlanLibrary
import java.text.DateFormat
import java.util.Date

class PlanAdapter(
    private val onActivate: (PlanLibrary.Entry) -> Unit,
    private val onEdit: (PlanLibrary.Entry) -> Unit,
    private val onRename: (PlanLibrary.Entry) -> Unit,
    private val onDelete: (PlanLibrary.Entry) -> Unit
) : ListAdapter<PlanLibrary.Entry, PlanAdapter.PlanViewHolder>(DIFF) {

    /** Id des aktuell aktiven Plans, zur Markierung in der Liste. */
    var activePlanId: String? = null
        set(value) {
            field = value
            notifyItemRangeChanged(0, itemCount)
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PlanViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_plan, parent, false)
        return PlanViewHolder(view)
    }

    override fun onBindViewHolder(holder: PlanViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class PlanViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvName: TextView = itemView.findViewById(R.id.tv_plan_name)
        private val tvActive: TextView = itemView.findViewById(R.id.tv_plan_active)
        private val tvSummary: TextView = itemView.findViewById(R.id.tv_plan_summary)
        private val tvDate: TextView = itemView.findViewById(R.id.tv_plan_date)
        private val btnActivate: Button = itemView.findViewById(R.id.btn_activate_plan)
        private val btnEdit: Button = itemView.findViewById(R.id.btn_edit_plan)
        private val btnRename: Button = itemView.findViewById(R.id.btn_rename_plan)
        private val btnDelete: Button = itemView.findViewById(R.id.btn_delete_plan)

        fun bind(entry: PlanLibrary.Entry) {
            val context = itemView.context
            val plan = entry.plan

            if (plan == null) {
                // Beschädigte Dateien werden angezeigt statt verschwiegen — sonst fehlte
                // der Rennplan kommentarlos. Aktivieren ist gesperrt, Löschen erlaubt.
                tvName.text = entry.file.name
                tvSummary.text = context.getString(
                    R.string.plan_broken_fmt,
                    entry.error ?: "unbekannter Fehler"
                )
                tvDate.text = ""
                tvActive.visibility = View.GONE
                btnActivate.isEnabled = false
                btnActivate.alpha = 0.4f
                btnEdit.isEnabled = false
                btnEdit.alpha = 0.4f
                btnRename.visibility = View.GONE
            } else {
                tvName.text = plan.name
                tvSummary.text = context.getString(
                    R.string.plan_summary_fmt,
                    plan.settings.segments.size,
                    plan.settings.nutrition.points.size
                )
                tvDate.text = DateFormat
                    .getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    .format(Date(plan.savedAtMillis))
                tvActive.visibility =
                    if (plan.id == activePlanId) View.VISIBLE else View.GONE
                btnActivate.isEnabled = true
                btnActivate.alpha = 1f
                btnEdit.isEnabled = true
                btnEdit.alpha = 1f
                btnRename.visibility = View.VISIBLE
            }

            btnActivate.setOnClickListener { onActivate(entry) }
            btnEdit.setOnClickListener { onEdit(entry) }
            btnRename.setOnClickListener { onRename(entry) }
            btnDelete.setOnClickListener { onDelete(entry) }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<PlanLibrary.Entry>() {
            override fun areItemsTheSame(
                oldItem: PlanLibrary.Entry,
                newItem: PlanLibrary.Entry
            ) = oldItem.file.absolutePath == newItem.file.absolutePath

            override fun areContentsTheSame(
                oldItem: PlanLibrary.Entry,
                newItem: PlanLibrary.Entry
            ) = oldItem == newItem
        }
    }
}
