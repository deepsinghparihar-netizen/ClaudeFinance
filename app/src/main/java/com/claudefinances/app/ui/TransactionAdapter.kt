package com.claudefinances.app.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.claudefinances.app.R
import com.claudefinances.app.model.Transaction
import com.claudefinances.app.model.TxKind
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TransactionAdapter(
    private val onClick: (Transaction) -> Unit
) : RecyclerView.Adapter<TransactionAdapter.ViewHolder>() {

    private var items: List<Transaction> = emptyList()
    private val dateFormat = SimpleDateFormat("d MMM, h:mm a", Locale.UK)

    fun submitList(newItems: List<Transaction>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_transaction, parent, false)
        Type.apply(view)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val tx = items[position]
        val ctx = holder.itemView.context
        holder.tvMerchant.text = tx.merchant

        val parts = mutableListOf<String>()
        if (tx.kind != TxKind.SPEND && tx.kind != TxKind.INCOME) parts.add(TxKind.label(tx.kind))
        if (tx.kind == TxKind.SPEND || tx.kind == TxKind.CARD_SPEND) parts.add(tx.category)
        tx.account?.let { parts.add("··$it") }
        parts.add(dateFormat.format(Date(tx.timestamp)).replace("AM", "am").replace("PM", "pm"))
        holder.tvMeta.text = parts.joinToString("  ·  ")

        val amount = Money.format(tx.amount)
        val (sign, colour) = when (tx.kind) {
            TxKind.INCOME, TxKind.REFUND, TxKind.CARD_REFUND -> "+" to R.color.credit_sage
            TxKind.SPEND, TxKind.CARD_BILL, TxKind.CARD_PAYMENT -> "−" to R.color.text_primary
            TxKind.CARD_SPEND -> "−" to R.color.text_name
            TxKind.IGNORED -> "" to R.color.text_muted
            else -> (if (tx.type == "DEBIT") "−" else "+") to R.color.text_secondary
        }
        holder.tvAmount.text = sign + amount
        holder.tvAmount.setTextColor(ContextCompat.getColor(ctx, colour))
        holder.tvMerchant.setTextColor(
            ContextCompat.getColor(ctx, if (tx.kind == TxKind.IGNORED) R.color.text_muted else R.color.text_primary)
        )
        holder.itemView.setOnClickListener { onClick(tx) }
    }

    fun itemAt(position: Int): Transaction? = items.getOrNull(position)

    override fun getItemCount(): Int = items.size

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvMerchant: TextView = view.findViewById(R.id.tvMerchant)
        val tvMeta: TextView = view.findViewById(R.id.tvMeta)
        val tvAmount: TextView = view.findViewById(R.id.tvAmount)
    }
}
