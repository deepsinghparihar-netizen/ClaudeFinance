package com.claudefinances.app

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.claudefinances.app.data.CsvExporter
import com.claudefinances.app.data.Ledger
import com.claudefinances.app.data.TransactionDbHelper
import com.claudefinances.app.model.BudgetStatus
import com.claudefinances.app.model.CategorySummary
import com.claudefinances.app.model.Transaction
import com.claudefinances.app.model.TxKind
import com.claudefinances.app.notify.DailySpendNotifier
import com.claudefinances.app.parser.TransactionParser
import com.claudefinances.app.sms.SmsTransactionReader
import com.claudefinances.app.ui.BudgetAdapter
import com.claudefinances.app.ui.CategoryAdapter
import com.claudefinances.app.ui.DonutChartView
import com.claudefinances.app.ui.Money
import com.claudefinances.app.ui.MonthlyBarChartView
import com.claudefinances.app.ui.Sheet
import com.claudefinances.app.ui.TransactionAdapter
import com.claudefinances.app.ui.Type
import com.claudefinances.app.widget.SpendWidgetProvider
import com.google.android.material.chip.ChipGroup
import com.google.android.material.snackbar.Snackbar
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var db: TransactionDbHelper
    private lateinit var categoryAdapter: CategoryAdapter
    private lateinit var cardCategoryAdapter: CategoryAdapter
    private lateinit var transactionAdapter: TransactionAdapter
    private lateinit var budgetAdapter: BudgetAdapter

    private lateinit var root: View
    private lateinit var composer: View
    private lateinit var etComposer: EditText
    private lateinit var tvPeriodSpentLabel: TextView
    private lateinit var tvPeriodSpent: TextView
    private lateinit var tvHeroSub: TextView
    private lateinit var cardSection: View
    private lateinit var tvCardSpent: TextView
    private lateinit var tvCardDetail: TextView
    private lateinit var tvEmptyState: TextView
    private lateinit var tvNoBudgets: TextView
    private lateinit var tvActiveFilter: TextView
    private lateinit var donutChart: DonutChartView
    private lateinit var barChart: MonthlyBarChartView

    private var selectedPeriod: Period = Period.MONTH
    private var searchQuery = ""
    private var filterCategory: String? = null
    private var filterMin: Double? = null
    private var filterMax: Double? = null
    private var showHidden = false

    private enum class Period { WEEK, MONTH, ALL }

    private val smsPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results[Manifest.permission.READ_SMS] == true) runSmsScan()
        else say("Allow SMS access so I can read your bank messages.")
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) enableDailyAlert()
        else say("Allow notifications in Settings to get the daily note.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Type.init(this)
        setContentView(R.layout.activity_main)
        db = TransactionDbHelper(this)

        root = findViewById(R.id.root)
        composer = findViewById(R.id.composer)
        etComposer = findViewById(R.id.etComposer)
        tvPeriodSpentLabel = findViewById(R.id.tvPeriodSpentLabel)
        tvPeriodSpent = findViewById(R.id.tvPeriodSpent)
        tvHeroSub = findViewById(R.id.tvHeroSub)
        cardSection = findViewById(R.id.cardSection)
        tvCardSpent = findViewById(R.id.tvCardSpent)
        tvCardDetail = findViewById(R.id.tvCardDetail)
        tvEmptyState = findViewById(R.id.tvEmptyState)
        tvNoBudgets = findViewById(R.id.tvNoBudgets)
        tvActiveFilter = findViewById(R.id.tvActiveFilter)
        donutChart = findViewById(R.id.donutChart)
        barChart = findViewById(R.id.barChart)
        Type.apply(root)

        budgetAdapter = BudgetAdapter { status -> showBudgetAmountSheet(status.category) }
        findViewById<RecyclerView>(R.id.rvBudgets).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = budgetAdapter
        }
        findViewById<View>(R.id.btnSetBudget).setOnClickListener { showBudgetCategoryPicker() }

        categoryAdapter = CategoryAdapter()
        findViewById<RecyclerView>(R.id.rvCategories).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = categoryAdapter
        }
        cardCategoryAdapter = CategoryAdapter()
        findViewById<RecyclerView>(R.id.rvCardCategories).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = cardCategoryAdapter
        }

        transactionAdapter = TransactionAdapter { tx -> showTransactionOptions(tx) }
        val rvTransactions = findViewById<RecyclerView>(R.id.rvTransactions)
        rvTransactions.layoutManager = LinearLayoutManager(this)
        rvTransactions.adapter = transactionAdapter
        attachSwipeToDelete(rvTransactions)

        tvActiveFilter.setOnClickListener {
            filterCategory = null
            filterMin = null
            filterMax = null
            refreshDashboard()
        }
        findViewById<View>(R.id.btnFilter).setOnClickListener { showFilterSheet() }
        findViewById<EditText>(R.id.etSearch).addTextChangedListener(afterChange {
            searchQuery = it.trim()
            refreshDashboard()
        })

        findViewById<View>(R.id.btnMore).setOnClickListener { showMoreSheet() }
        findViewById<View>(R.id.btnPlus).setOnClickListener { showPlusSheet() }
        findViewById<View>(R.id.btnReadSms).setOnClickListener { checkPermissionAndScan() }
        val btnSend = findViewById<View>(R.id.btnSend)
        btnSend.setOnClickListener { submitComposer() }
        etComposer.addTextChangedListener(afterChange { btnSend.isEnabled = it.isNotBlank() })

        findViewById<ChipGroup>(R.id.chipGroupPeriod).setOnCheckedStateChangeListener { _, checkedIds ->
            selectedPeriod = when (checkedIds.firstOrNull()) {
                R.id.chipWeek -> Period.WEEK
                R.id.chipAll -> Period.ALL
                else -> Period.MONTH
            }
            refreshDashboard()
        }

        handleSharedText(intent)
        refreshDashboard()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleSharedText(intent)
    }

    private fun afterChange(block: (String) -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) = block(s?.toString().orEmpty())
    }

    /** A short note above the message box, in the app's own type. */
    private fun say(text: String, action: String? = null, onAction: (() -> Unit)? = null) {
        val bar = Snackbar.make(root, text, Snackbar.LENGTH_LONG).setAnchorView(composer)
        if (action != null && onAction != null) {
            bar.setAction(action) { onAction() }
            bar.setActionTextColor(ContextCompat.getColor(this, R.color.claude_orange))
        }
        bar.view.background = GradientDrawable().apply {
            setColor(ContextCompat.getColor(this@MainActivity, R.color.surface_elevated))
            cornerRadius = 14f * resources.displayMetrics.density
        }
        bar.view.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)?.apply {
            typeface = Type.sans(380)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            maxLines = 3
        }
        bar.view.findViewById<TextView>(com.google.android.material.R.id.snackbar_action)?.apply {
            typeface = Type.sans(500)
            isAllCaps = false
        }
        bar.show()
    }

    // ---- Adding payments ----

    private fun handleSharedText(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND || intent.type != "text/plain") return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
        val parsed = TransactionParser.parse(
            body = "$subject $text".trim(),
            sender = subject.ifEmpty { "Shared" },
            timestamp = System.currentTimeMillis(),
            source = "EMAIL"
        )
        if (parsed != null) {
            db.insertIfNotExists(parsed)
            refreshDashboard()
            say("Saved ${Money.format(parsed.amount)}, ${parsed.merchant}. ${TxKind.label(parsed.kind)}.")
        } else {
            say("I couldn't find a payment in what you shared.")
        }
    }

    private val quickAmountFirst = Regex("""^\s*(?:₹|rs\.?|inr)?\s*(\d[\d,]*(?:\.\d{1,2})?)\s+(.{1,60})$""", RegexOption.IGNORE_CASE)
    private val quickAmountLast = Regex("""^\s*(.{1,60}?)\s+(?:₹|rs\.?|inr)?\s*(\d[\d,]*(?:\.\d{1,2})?)\s*$""", RegexOption.IGNORE_CASE)

    /** "450 lunch" or "lunch 450" is a quick cash entry; anything longer is read as a bank message. */
    private fun submitComposer() {
        val text = etComposer.text.toString().trim()
        if (text.isEmpty()) return
        val short = text.length <= 60 && !text.contains('\n')
        val quick = if (short) {
            quickAmountFirst.find(text)?.let { it.groupValues[1] to it.groupValues[2] }
                ?: quickAmountLast.find(text)?.let { it.groupValues[2] to it.groupValues[1] }
        } else null

        val saved: Transaction? = if (quick != null) {
            val amount = quick.first.replace(",", "").toDoubleOrNull()
            if (amount != null && amount > 0.0) addManual(amount, quick.second) else null
        } else {
            TransactionParser.parse(
                body = text,
                sender = "Pasted",
                timestamp = System.currentTimeMillis(),
                source = "EMAIL"
            )?.also { db.insertIfNotExists(it) }
        }

        if (saved == null) {
            say("I couldn't find a payment in that. For a quick entry, type something like 450 lunch.")
            return
        }
        etComposer.setText("")
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(etComposer.windowToken, 0)
        refreshDashboard()
        val note = if (saved.kind == TxKind.SPEND) saved.category else TxKind.label(saved.kind)
        say("Saved ${Money.format(saved.amount)}, ${saved.merchant}. $note.", "Undo") {
            db.getTransactionsSince(saved.timestamp - 1000)
                .firstOrNull { it.uniqueHash == saved.uniqueHash }
                ?.let { db.deleteById(it.id) }
            refreshDashboard()
        }
    }

    private fun addManual(amount: Double, what: String): Transaction {
        val merchant = what.trim().replaceFirstChar { it.uppercase() }.ifEmpty { "Cash" }
        val now = System.currentTimeMillis()
        val tx = Transaction(
            amount = amount,
            type = "DEBIT",
            merchant = merchant,
            category = TransactionParser.categorize(merchant),
            source = "MANUAL",
            sender = "Manual",
            timestamp = now,
            rawBody = "Added by hand: $merchant",
            uniqueHash = TransactionParser.buildHash(now, amount, "DEBIT", merchant)
        )
        db.insertIfNotExists(tx)
        return tx
    }

    private fun showPlusSheet() {
        Sheet(this)
            .row("Add an expense", "Cash or anything your bank won't message about") { showAddExpenseSheet() }
            .row("Read bank messages", "Looks through the last 90 days of SMS on this phone") { checkPermissionAndScan() }
            .row("Paste from clipboard", "Puts a copied bank message or email in the box") { pasteClipboard() }
            .show()
    }

    private fun pasteClipboard() {
        val clip = (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        if (text.isNullOrBlank()) {
            say("There's nothing to paste.")
            return
        }
        etComposer.setText(text)
        etComposer.setSelection(etComposer.text.length)
        etComposer.requestFocus()
    }

    private fun showAddExpenseSheet() {
        val sheet = Sheet(this, "Add an expense")
        val amount = sheet.field("Amount in ₹", numeric = true)
        val what = sheet.field("What it was for")
        sheet.buttons("Save", {
            val value = amount.text.toString().replace(",", "").trim().toDoubleOrNull()
            if (value == null || value <= 0.0) {
                amount.error = "Enter an amount"
                false
            } else {
                val tx = addManual(value, what.text.toString())
                refreshDashboard()
                say("Saved ${Money.format(tx.amount)}, ${tx.merchant}.")
                true
            }
        })
        sheet.show()
        amount.requestFocus()
    }

    private fun checkPermissionAndScan() {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_SMS) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) runSmsScan()
        else smsPermissionLauncher.launch(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS))
    }

    private fun runSmsScan() {
        say("Reading the last 90 days of bank messages.")
        thread {
            val added = SmsTransactionReader.scanInbox(this, db, daysBack = 90)
            runOnUiThread {
                say(if (added > 0) "Found $added new payments." else "You're up to date. No new bank messages.")
                refreshDashboard()
            }
        }
    }

    // ---- The dashboard ----

    private fun refreshDashboard() {
        val weekStart = getStartOfWeekMillis()
        val monthStart = getStartOfMonthMillis()
        val periodStart = when (selectedPeriod) {
            Period.WEEK -> weekStart
            Period.MONTH -> monthStart
            Period.ALL -> 0L
        }

        val neighbours = db.getTransactionsSince(periodStart - Ledger.BILL_MATCH_WINDOW_MS)
        val transactions = neighbours.filter { it.timestamp >= periodStart }
        val totals = Ledger.totals(neighbours, periodStart)

        val when_ = when (selectedPeriod) {
            Period.WEEK -> "this week"
            Period.MONTH -> "this month"
            Period.ALL -> "in total"
        }
        tvPeriodSpent.text = Money.rounded(totals.spent)
        tvPeriodSpentLabel.text = "spent $when_"
        tvHeroSub.text = listOfNotNull(
            if (selectedPeriod == Period.MONTH) "${Money.rounded(db.getTotalsBetween(weekStart).spent)} this week" else null,
            if (totals.moneyIn > 0) "${Money.rounded(totals.moneyIn)} came in" else null,
            if (totals.invested > 0) "${Money.rounded(totals.invested)} saved or invested" else null
        ).joinToString("   ·   ")
        tvHeroSub.visibility = if (tvHeroSub.text.isEmpty()) View.GONE else View.VISIBLE

        // Card purchases, shown apart
        val cardByCategory = Ledger.cardByCategory(neighbours, periodStart)
        cardSection.visibility = if (totals.cardSpent > 0 || cardByCategory.isNotEmpty()) View.VISIBLE else View.GONE
        tvCardSpent.text = Money.rounded(totals.cardSpent)
        tvCardDetail.text = "bought on your cards $when_"
        cardCategoryAdapter.submitList(summaries(cardByCategory, totals.cardSpent).take(5))

        val byCategory = summaries(Ledger.spendingByCategory(neighbours, periodStart), totals.spent)
        donutChart.setData(byCategory.map { it.category to it.totalAmount })
        categoryAdapter.submitList(byCategory)
        barChart.setData(lastSixMonths())

        val monthByCategory = db.getSpendingByCategorySince(monthStart)
        val budgetStatuses = db.getBudgets().map { (category, limit) ->
            BudgetStatus(category, monthByCategory[category] ?: 0.0, limit)
        }.sortedByDescending { it.fraction }
        budgetAdapter.submitList(budgetStatuses)
        tvNoBudgets.visibility = if (budgetStatuses.isEmpty()) View.VISIBLE else View.GONE

        val shown = applySearchAndFilter(transactions.filter { showHidden || it.kind != TxKind.IGNORED })
        transactionAdapter.submitList(shown)
        tvEmptyState.setText(if (transactions.isEmpty()) R.string.no_transactions else R.string.no_matches)
        tvEmptyState.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        updateActiveFilterLabel()
        SpendWidgetProvider.refreshAll(this)
    }

    private fun summaries(byCategory: Map<String, Double>, total: Double) =
        byCategory.filter { it.value > 0.0 }
            .map { (cat, sum) ->
                val pct = if (total > 0.0) ((sum / total) * 100.0).roundToInt() else 0
                CategorySummary(cat, sum, pct)
            }
            .sortedByDescending { it.totalAmount }

    private fun applySearchAndFilter(list: List<Transaction>): List<Transaction> =
        list.filter { tx ->
            (searchQuery.isEmpty() || tx.merchant.contains(searchQuery, ignoreCase = true)) &&
                (filterCategory == null || tx.category == filterCategory) &&
                (filterMin == null || tx.amount >= filterMin!!) &&
                (filterMax == null || tx.amount <= filterMax!!)
        }

    private fun updateActiveFilterLabel() {
        val parts = mutableListOf<String>()
        filterCategory?.let { parts.add(it) }
        val min = filterMin
        val max = filterMax
        when {
            min != null && max != null -> parts.add("${Money.rounded(min)} to ${Money.rounded(max)}")
            min != null -> parts.add("From ${Money.rounded(min)}")
            max != null -> parts.add("Up to ${Money.rounded(max)}")
        }
        if (parts.isEmpty()) {
            tvActiveFilter.visibility = View.GONE
        } else {
            tvActiveFilter.text = parts.joinToString("  ·  ") + "  ·  Clear"
            tvActiveFilter.visibility = View.VISIBLE
        }
    }

    private fun showFilterSheet() {
        val sheet = Sheet(this, "Filter payments")
            .row("By category", filterCategory ?: "All categories") { showFilterCategorySheet() }
            .row("By amount", amountRangeText()) { showFilterAmountSheet() }
        if (filterCategory != null || filterMin != null || filterMax != null) {
            sheet.row("Clear filters") {
                filterCategory = null
                filterMin = null
                filterMax = null
                refreshDashboard()
            }
        }
        sheet.show()
    }

    private fun amountRangeText(): String {
        val min = filterMin
        val max = filterMax
        return when {
            min != null && max != null -> "${Money.rounded(min)} to ${Money.rounded(max)}"
            min != null -> "From ${Money.rounded(min)}"
            max != null -> "Up to ${Money.rounded(max)}"
            else -> "Any amount"
        }
    }

    private fun showFilterCategorySheet() {
        val sheet = Sheet(this, "Show one category")
        sheet.row("All categories", selected = filterCategory == null) {
            filterCategory = null
            refreshDashboard()
        }
        for (cat in TransactionParser.ALL_CATEGORIES) {
            sheet.row(cat, selected = cat == filterCategory) {
                filterCategory = cat
                refreshDashboard()
            }
        }
        sheet.show()
    }

    private fun showFilterAmountSheet() {
        val sheet = Sheet(this, "Amount between")
        val min = sheet.field("From ₹", filterMin?.let { String.format(Locale.US, "%.0f", it) }, numeric = true)
        val max = sheet.field("Up to ₹", filterMax?.let { String.format(Locale.US, "%.0f", it) }, numeric = true)
        sheet.buttons("Apply", {
            filterMin = min.text.toString().trim().toDoubleOrNull()
            filterMax = max.text.toString().trim().toDoubleOrNull()
            refreshDashboard()
            true
        })
        sheet.show()
    }

    private fun attachSwipeToDelete(recyclerView: RecyclerView) {
        val d = resources.displayMetrics.density
        val background = Paint().apply {
            color = ContextCompat.getColor(this@MainActivity, R.color.surface_card)
        }
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(this@MainActivity, R.color.text_secondary)
            textSize = 14f * resources.displayMetrics.scaledDensity
            typeface = Type.sans(420)
        }
        val callback = object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT) {
            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder) = false

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val tx = transactionAdapter.itemAt(viewHolder.bindingAdapterPosition)
                if (tx == null) refreshDashboard() else deleteWithUndo(tx)
            }

            override fun onChildDraw(
                c: Canvas, rv: RecyclerView, viewHolder: RecyclerView.ViewHolder,
                dX: Float, dY: Float, actionState: Int, isCurrentlyActive: Boolean
            ) {
                val item = viewHolder.itemView
                if (dX != 0f) {
                    val left = if (dX > 0) item.left.toFloat() else item.right + dX
                    val right = if (dX > 0) item.left + dX else item.right.toFloat()
                    c.drawRoundRect(left, item.top.toFloat(), right, item.bottom.toFloat(), 12f * d, 12f * d, background)
                    val text = "Delete"
                    val y = item.top + item.height / 2f + label.textSize / 3f
                    val x = if (dX > 0) item.left + 20f * d else item.right - 20f * d - label.measureText(text)
                    c.drawText(text, x, y, label)
                }
                super.onChildDraw(c, rv, viewHolder, dX, dY, actionState, isCurrentlyActive)
            }
        }
        ItemTouchHelper(callback).attachToRecyclerView(recyclerView)
    }

    private fun deleteWithUndo(tx: Transaction) {
        db.deleteById(tx.id)
        refreshDashboard()
        say("Deleted ${tx.merchant}, ${Money.format(tx.amount)}.", "Undo") {
            db.restore(tx)
            refreshDashboard()
        }
    }

    // ---- Menus ----

    private fun showMoreSheet() {
        Sheet(this)
            .row("Export as CSV", "A spreadsheet of every payment, to share or keep") { exportCsv() }
            .row(
                "Daily note at 9 pm",
                if (DailySpendNotifier.isEnabled(this)) "On. Tap to turn off" else "Off. Tap to get what you spent each evening"
            ) { toggleDailyAlert() }
            .row(
                if (showHidden) "Hide entries that aren't payments" else "Show hidden entries",
                "Offers, reminders and anything you marked as not a payment"
            ) {
                showHidden = !showHidden
                refreshDashboard()
            }
            .show()
    }

    private fun toggleDailyAlert() {
        if (DailySpendNotifier.isEnabled(this)) {
            DailySpendNotifier.setEnabled(this, false)
            say("Daily note turned off.")
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            enableDailyAlert()
        }
    }

    private fun enableDailyAlert() {
        DailySpendNotifier.setEnabled(this, true)
        say("You'll get a note of what you spent around 9 pm each day.")
    }

    private fun exportCsv() {
        val all = db.getTransactionsSince(0L)
        if (all.isEmpty()) {
            say("There's nothing to export yet.")
            return
        }
        try {
            startActivity(CsvExporter.buildShareIntent(this, all))
        } catch (e: Exception) {
            say("I couldn't make the CSV file.")
        }
    }

    private fun showBudgetCategoryPicker() {
        val sheet = Sheet(this, "Budget for which category?")
        val skip = setOf(
            TransactionParser.INCOME_CATEGORY,
            TransactionParser.OWN_TRANSFER_CATEGORY,
            TransactionParser.INVESTMENT_CATEGORY
        )
        for (cat in TransactionParser.ALL_CATEGORIES.filter { it !in skip }) {
            sheet.row(cat) { showBudgetAmountSheet(cat) }
        }
        sheet.show()
    }

    private fun showBudgetAmountSheet(category: String) {
        val current = db.getBudgets()[category]
        val sheet = Sheet(this, category)
            .message("A monthly limit. You'll see a note at 80% and when you go over.")
        val input = sheet.field("Monthly limit in ₹", current?.let { String.format(Locale.US, "%.0f", it) }, numeric = true)
        val remove: (() -> Unit)? = if (current == null) null else fun() {
            db.setBudget(category, 0.0)
            refreshDashboard()
        }
        sheet.buttons("Save", {
            val amount = input.text.toString().replace(",", "").trim().toDoubleOrNull()
            if (amount != null && amount > 0.0) {
                db.setBudget(category, amount)
                refreshDashboard()
                true
            } else {
                input.error = "Enter an amount above zero"
                false
            }
        }, if (current != null) "Remove" else "Cancel", remove)
        sheet.show()
    }

    private fun showTransactionOptions(tx: Transaction) {
        val date = SimpleDateFormat("EEEE d MMMM, h:mm a", Locale.UK).format(Date(tx.timestamp))
            .replace("AM", "am").replace("PM", "pm")
        Sheet(this, tx.merchant)
            .message("${Money.format(tx.amount)}  ·  ${TxKind.label(tx.kind)}\n$date")
            .row("Change category", tx.category) { showCategoryPicker(tx) }
            .row("Count this as", TxKind.label(tx.kind)) { showKindPicker(tx) }
            .row("See the original message") { showRawMessage(tx) }
            .row("Delete") { deleteWithUndo(tx) }
            .show()
    }

    private fun showCategoryPicker(tx: Transaction) {
        val sheet = Sheet(this, "Category")
        for (cat in TransactionParser.ALL_CATEGORIES) {
            sheet.row(cat, selected = cat == tx.category) {
                db.updateCategory(tx.id, cat)
                if (tx.kind == TxKind.SPEND || tx.kind == TxKind.CARD_SPEND) {
                    db.saveMerchantRule(tx.merchant, cat)
                    say("Done. Later payments to ${tx.merchant} will go under $cat.")
                }
                refreshDashboard()
            }
        }
        sheet.show()
    }

    private fun showKindPicker(tx: Transaction) {
        val sheet = Sheet(this, "Count this as")
            .message("Only spending and credit card bills add to what you spent. Card purchases are shown apart, so nothing is counted twice.")
        for ((kind, label) in TxKind.CHOICES) {
            sheet.row(label, selected = kind == tx.kind) {
                db.updateKind(tx, kind)
                refreshDashboard()
                say("${tx.merchant} now counts as ${label.lowercase(Locale.UK)}.")
            }
        }
        sheet.show()
    }

    private fun showRawMessage(tx: Transaction) {
        Sheet(this, "Original message")
            .message(tx.rawBody)
            .buttons("Done", { true }, null)
            .show()
    }

    /** Spending for the current month and the five before it, oldest first. */
    private fun lastSixMonths(): List<Pair<String, Double>> {
        val monthLabel = SimpleDateFormat("MMM", Locale.UK)
        val start = Calendar.getInstance().apply {
            timeInMillis = getStartOfMonthMillis()
            add(Calendar.MONTH, -5)
        }
        return (0 until 6).map {
            val from = start.timeInMillis
            val label = monthLabel.format(start.time)
            start.add(Calendar.MONTH, 1)
            label to db.getTotalsBetween(from, start.timeInMillis).spent
        }
    }

    private fun getStartOfWeekMillis(): Long {
        val cal = Calendar.getInstance()
        cal.firstDayOfWeek = Calendar.MONDAY
        cal.set(Calendar.DAY_OF_WEEK, Calendar.MONDAY)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        if (cal.timeInMillis > System.currentTimeMillis()) cal.add(Calendar.WEEK_OF_YEAR, -1)
        return cal.timeInMillis
    }

    private fun getStartOfMonthMillis(): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.DAY_OF_MONTH, 1)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }
}
