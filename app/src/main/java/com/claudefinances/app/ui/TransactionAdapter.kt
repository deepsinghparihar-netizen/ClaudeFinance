package com.claudefinances.app.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.claudefinances.app.R
import com.claudefinances.app.model.Transaction
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TransactionAdapter(
    private val onClick: (Transaction) -> Unit
) : RecyclerView.Adapter<TransactionAdapter.ViewHolder>() {

    private var items: List<Transaction> = emptyList()
    private val currencyFormat = NumberFormat.getCurrencyInstance(Locale("en", "IN"))
    private val dateFormat = SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault())

    fun submitList(newItems: List<Transaction>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_transaction, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val tx = items[position]
        holder.tvMerchant.text = tx.merchant
        holder.tvCategory.text = tx.category
        holder.tvMeta.text = "${tx.source} • ${dateFormat.format(Date(tx.timestamp))}"

        val formatted = currencyFormat.format(tx.amount)
        if (tx.type == "DEBIT") {
            holder.tvAmount.text = "-$formatted"
            holder.tvAmount.setTextColor(ContextCompat.getColor(holder.itemView.context, R.color.debit_coral))
        } else {
            holder.tvAmount.text = "+$formatted"
            holder.tvAmount.setTextColor(ContextCompat.getColor(holder.itemView.context, R.color.credit_sage))
        }

        holder.itemView.setOnClickListener { onClick(tx) }
    }

    fun itemAt(position: Int): Transaction? = items.getOrNull(position)

    override fun getItemCount(): Int = items.size

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvMerchant: TextView = view.findViewById(R.id.tvMerchant)
        val tvCategory: TextView = view.findViewById(R.id.tvCategoryBadge)
        val tvMeta: TextView = view.findViewById(R.id.tvMeta)
        val tvAmount: TextView = view.findViewById(R.id.tvAmount)
    }
}
