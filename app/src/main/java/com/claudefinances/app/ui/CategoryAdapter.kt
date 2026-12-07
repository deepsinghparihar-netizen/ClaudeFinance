package com.claudefinances.app.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.claudefinances.app.R
import com.claudefinances.app.model.CategorySummary
import java.text.NumberFormat
import java.util.Locale

class CategoryAdapter : RecyclerView.Adapter<CategoryAdapter.ViewHolder>() {

    private var items: List<CategorySummary> = emptyList()
    private val currencyFormat = NumberFormat.getCurrencyInstance(Locale("en", "IN"))

    fun submitList(newItems: List<CategorySummary>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_category, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        holder.tvName.text = item.category
        holder.tvAmount.text = "${currencyFormat.format(item.totalAmount)} (${item.percentage}%)"
        holder.progress.progress = item.percentage
    }

    override fun getItemCount(): Int = items.size

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvName: TextView = view.findViewById(R.id.tvCategoryName)
        val tvAmount: TextView = view.findViewById(R.id.tvCategoryAmount)
        val progress: ProgressBar = view.findViewById(R.id.progressCategory)
    }
}
