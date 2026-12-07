package com.claudefinances.app.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.claudefinances.app.R
import com.claudefinances.app.model.BudgetStatus
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

class BudgetAdapter(
    private val onClick: (BudgetStatus) -> Unit
) : RecyclerView.Adapter<BudgetAdapter.ViewHolder>() {

    private var items: List<BudgetStatus> = emptyList()
    private val currencyFormat = NumberFormat.getCurrencyInstance(Locale("en", "IN"))

    fun submitList(newItems: List<BudgetStatus>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_budget, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        val context = holder.itemView.context
        val percent = (item.fraction * 100.0).roundToInt()

        holder.tvCategory.text = item.category
        holder.tvAmounts.text =
            "${currencyFormat.format(item.spent)} of ${currencyFormat.format(item.limit)}"
        holder.progress.progress = percent.coerceIn(0, 100)

        val (drawableRes, colourRes, status) = when {
            item.fraction > 1.0 -> Triple(
                R.drawable.bg_progress_over,
                R.color.budget_over,
                "Over budget by ${currencyFormat.format(item.spent - item.limit)}"
            )
            item.fraction >= 0.8 -> Triple(
                R.drawable.bg_progress_warning,
                R.color.budget_warning,
                "$percent% used, ${currencyFormat.format(item.limit - item.spent)} left"
            )
            else -> Triple(
                R.drawable.bg_progress_claude,
                R.color.text_muted,
                "$percent% used, ${currencyFormat.format(item.limit - item.spent)} left"
            )
        }
        holder.progress.progressDrawable = ContextCompat.getDrawable(context, drawableRes)
        holder.tvStatus.text = status
        holder.tvStatus.setTextColor(ContextCompat.getColor(context, colourRes))
        holder.itemView.setOnClickListener { onClick(item) }
    }

    override fun getItemCount(): Int = items.size

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvCategory: TextView = view.findViewById(R.id.tvBudgetCategory)
        val tvAmounts: TextView = view.findViewById(R.id.tvBudgetAmounts)
        val progress: ProgressBar = view.findViewById(R.id.progressBudget)
        val tvStatus: TextView = view.findViewById(R.id.tvBudgetStatus)
    }
}
