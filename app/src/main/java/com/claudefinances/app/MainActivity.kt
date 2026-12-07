package com.claudefinances.app

import android.Manifest
import android.os.Build
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.LayoutInflater
import android.graphics.Canvas
import android.graphics.Paint
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.ArrayAdapter
import android.widget.PopupMenu
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.claudefinances.app.data.CsvExporter
import com.claudefinances.app.data.Ledger
import com.claudefinances.app.model.TxKind
import com.claudefinances.app.data.TransactionDbHelper
import com.claudefinances.app.notify.DailySpendNotifier
import com.claudefinances.app.model.BudgetStatus
import com.claudefinances.app.model.CategorySummary
import com.claudefinances.app.model.Transaction
import com.claudefinances.app.parser.TransactionParser
import com.claudefinances.app.sms.SmsTransactionReader
import com.claudefinances.app.ui.BudgetAdapter
import com.claudefinances.app.ui.CategoryAdapter
import com.claudefinances.app.ui.DonutChartView
import com.claudefinances.app.ui.MonthlyBarChartView
import com.claudefinances.app.ui.TransactionAdapter
import com.claudefinances.app.widget.SpendWidgetProvider
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.ChipGroup
import com.google.android.material.snackbar.Snackbar
import java.text.NumberFormat
import java.util.Calendar
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var db: TransactionDbHelper
    private lateinit var categoryAdapter: CategoryAdapter
    private lateinit var transactionAdapter: TransactionAdapter
    private lateinit var budgetAdapter: BudgetAdapter

    private lateinit var tvPeriodSpentLabel: TextView
    private lateinit var tvPeriodSpent: TextView
    private lateinit var tvPeriodCredit: TextView
    private lateinit var tvQuickWeek: TextView
    private lateinit var tvQuickMonth: TextView
    private lateinit var tvEmptyState: TextView
    private lateinit var tvNoBudgets: TextView
    private lateinit var donutChart: DonutChartView
    private lateinit var barChart: MonthlyBarChartView

    private val currencyFormat = NumberFormat.getCurrencyInstance(Locale("en", "IN"))
    private var selectedPeriod: Period = Period.MONTH

    private var searchQuery = ""
    private var filterCategory: String? = null
    private var filterMin: Double? = null
    private var filterMax: Double? = null
    private lateinit var tvActiveFilter: TextView
    private var showHidden = false

    private enum class Period { WEEK, MONTH, ALL }

    private val smsPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results[Manifest.permission.READ_SMS] == true
        if (granted) {
            runSmsScan()
        } else {
            Toast.makeText(
                this,
                "SMS permission is needed to auto-read bank alerts.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            enableDailyAlert()
        } else {
            Toast.makeText(
                this,
                "Allow notifications in Settings to get the daily alert.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        db = TransactionDbHelper(this)

        tvPeriodSpentLabel = findViewById(R.id.tvPeriodSpentLabel)
        tvPeriodSpent = findViewById(R.id.tvPeriodSpent)
        tvPeriodCredit = findViewById(R.id.tvPeriodCredit)
        tvQuickWeek = findViewById(R.id.tvQuickWeek)
        tvQuickMonth = findViewById(R.id.tvQuickMonth)
        tvEmptyState = findViewById(R.id.tvEmptyState)
        tvNoBudgets = findViewById(R.id.tvNoBudgets)
        donutChart = findViewById(R.id.donutChart)
        barChart = findViewById(R.id.barChart)

        budgetAdapter = BudgetAdapter { status -> showBudgetAmountDialog(status.category) }
        val rvBudgets = findViewById<RecyclerView>(R.id.rvBudgets)
        rvBudgets.layoutManager = LinearLayoutManager(this)
        rvBudgets.adapter = budgetAdapter
        findViewById<View>(R.id.btnSetBudget).setOnClickListener { showBudgetCategoryPicker() }

        categoryAdapter = CategoryAdapter()
        val rvCategories = findViewById<RecyclerView>(R.id.rvCategories)
        rvCategories.layoutManager = LinearLayoutManager(this)
        rvCategories.adapter = categoryAdapter

        transactionAdapter = TransactionAdapter { tx -> showTransactionOptions(tx) }
        val rvTransactions = findViewById<RecyclerView>(R.id.rvTransactions)
        rvTransactions.layoutManager = LinearLayoutManager(this)
        rvTransactions.adapter = transactionAdapter
        attachSwipeToDelete(rvTransactions)

        tvActiveFilter = findViewById(R.id.tvActiveFilter)
        tvActiveFilter.setOnClickListener {
            filterCategory = null
            filterMin = null
            filterMax = null
            refreshDashboard()
        }
        findViewById<View>(R.id.btnFilter).setOnClickListener { showFilterDialog() }
        findViewById<EditText>(R.id.etSearch).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                searchQuery = s?.toString()?.trim().orEmpty()
                refreshDashboard()
            }
        })

        findViewById<View>(R.id.btnMore).setOnClickListener { anchor -> showMoreMenu(anchor) }

        findViewById<MaterialButton>(R.id.btnScanSms).setOnClickListener {
            checkPermissionAndScan()
        }

        findViewById<MaterialButton>(R.id.btnImportAdd).setOnClickListener {
            showImportOrAddDialog()
        }

        findViewById<ChipGroup>(R.id.chipGroupPeriod).setOnCheckedStateChangeListener { _, checkedIds ->
            selectedPeriod = when (checkedIds.firstOrNull()) {
                R.id.chipWeek -> Period.WEEK
                R.id.chipAll -> Period.ALL
                else -> Period.MONTH
            }
            refreshDashboard()
        }

        handleSharedEmailIntent(intent)
        refreshDashboard()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleSharedEmailIntent(intent)
    }

    private fun handleSharedEmailIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
            val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: "Email Alert"
            val parsed = TransactionParser.parse(
                body = "$subject $sharedText",
                sender = subject,
                timestamp = System.currentTimeMillis(),
                source = "EMAIL"
            )
            if (parsed != null) {
                db.insertIfNotExists(parsed)
                Toast.makeText(
                    this,
                    "Imported ${currencyFormat.format(parsed.amount)} (${parsed.merchant})",
                    Toast.LENGTH_LONG
                ).show()
                refreshDashboard()
            } else {
                Toast.makeText(
                    this,
                    "Could not detect a transaction amount in the shared email.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun checkPermissionAndScan() {
        val readGranted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.READ_SMS
        ) == PackageManager.PERMISSION_GRANTED

        if (readGranted) {
            runSmsScan()
        } else {
            smsPermissionLauncher.launch(
                arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS)
            )
        }
    }

    private fun runSmsScan() {
        Toast.makeText(this, "Scanning last 90 days of SMS...", Toast.LENGTH_SHORT).show()
        thread {
            val added = SmsTransactionReader.scanInbox(this, db, daysBack = 90)
            runOnUiThread {
                Toast.makeText(
                    this,
                    if (added > 0) "Added $added new transactions from SMS" else "Up to date (no new bank SMS found)",
                    Toast.LENGTH_LONG
                ).show()
                refreshDashboard()
            }
        }
    }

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
        val totalDebit = totals.spent
        val totalCredit = totals.moneyIn

        val weekSpent = db.getTotalsBetween(weekStart).spent
        val monthSpent = db.getTotalsBetween(monthStart).spent

        tvPeriodSpentLabel.text = when (selectedPeriod) {
            Period.WEEK -> "Total Spent • This Week"
            Period.MONTH -> "Total Spent • This Month"
            Period.ALL -> "Total Spent • All Time"
        }
        tvPeriodSpent.text = currencyFormat.format(totalDebit)
        tvPeriodCredit.text = currencyFormat.format(totalCredit)
        tvQuickWeek.text = currencyFormat.format(weekSpent)
        tvQuickMonth.text = currencyFormat.format(monthSpent)

        val byCategory = Ledger.spendingByCategory(neighbours, periodStart)
            .map { (cat, sum) ->
                val pct = if (totalDebit > 0.0) ((sum / totalDebit) * 100.0).roundToInt() else 0
                CategorySummary(cat, sum, pct)
            }
            .sortedByDescending { it.totalAmount }

        val monthByCategory = db.getSpendingByCategorySince(monthStart)
        val budgetStatuses = db.getBudgets().map { (category, limit) ->
            BudgetStatus(category, monthByCategory[category] ?: 0.0, limit)
        }.sortedByDescending { it.fraction }
        budgetAdapter.submitList(budgetStatuses)
        tvNoBudgets.visibility = if (budgetStatuses.isEmpty()) View.VISIBLE else View.GONE

        donutChart.setData(byCategory.map { it.category to it.totalAmount })
        barChart.setData(lastSixMonths())

        categoryAdapter.submitList(byCategory)
        val shown = applySearchAndFilter(transactions.filter { showHidden || it.kind != TxKind.IGNORED })
        transactionAdapter.submitList(shown)
        tvEmptyState.setText(if (transactions.isEmpty()) R.string.no_transactions else R.string.no_matches)
        tvEmptyState.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        updateActiveFilterLabel()
        SpendWidgetProvider.refreshAll(this)
    }

    private fun showImportOrAddDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_paste_or_add, null)
        val etRaw = view.findViewById<EditText>(R.id.etRawMessage)
        val etMerchant = view.findViewById<EditText>(R.id.etManualMerchant)
        val etAmount = view.findViewById<EditText>(R.id.etManualAmount)

        AlertDialog.Builder(this)
            .setTitle("Import Alert or Add Expense")
            .setView(view)
            .setPositiveButton("Save") { _, _ ->
                val rawText = etRaw.text.toString().trim()
                if (rawText.isNotEmpty()) {
                    val parsed = TransactionParser.parse(
                        body = rawText,
                        sender = "Pasted Alert",
                        timestamp = System.currentTimeMillis(),
                        source = "EMAIL"
                    )
                    if (parsed != null) {
                        db.insertIfNotExists(parsed)
                        Toast.makeText(this, "Parsed & saved: ${parsed.merchant}", Toast.LENGTH_SHORT).show()
                        refreshDashboard()
                    } else {
                        Toast.makeText(this, "Couldn't detect an amount & debit/credit keyword.", Toast.LENGTH_LONG).show()
                    }
                } else {
                    val merchant = etMerchant.text.toString().trim().ifEmpty { "Cash Expense" }
                    val amount = etAmount.text.toString().trim().toDoubleOrNull()
                    if (amount != null && amount > 0.0) {
                        val now = System.currentTimeMillis()
                        val tx = Transaction(
                            amount = amount,
                            type = "DEBIT",
                            merchant = merchant,
                            category = TransactionParser.categorize(merchant),
                            source = "MANUAL",
                            sender = "Manual",
                            timestamp = now,
                            rawBody = "Manual entry: $merchant",
                            uniqueHash = TransactionParser.buildHash(now, amount, "DEBIT", merchant)
                        )
                        db.insertIfNotExists(tx)
                        refreshDashboard()
                    } else {
                        Toast.makeText(this, "Enter a valid amount or paste an alert.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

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
            min != null && max != null -> parts.add("${currencyFormat.format(min)} to ${currencyFormat.format(max)}")
            min != null -> parts.add("From ${currencyFormat.format(min)}")
            max != null -> parts.add("Up to ${currencyFormat.format(max)}")
        }
        if (parts.isEmpty()) {
            tvActiveFilter.visibility = View.GONE
        } else {
            tvActiveFilter.text = parts.joinToString("  ·  ") + "  ·  Clear"
            tvActiveFilter.visibility = View.VISIBLE
        }
    }

    private fun showFilterDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_filter, null)
        val spinner = view.findViewById<Spinner>(R.id.spinnerCategory)
        val etMin = view.findViewById<EditText>(R.id.etMinAmount)
        val etMax = view.findViewById<EditText>(R.id.etMaxAmount)

        val options = listOf("All categories") + TransactionParser.ALL_CATEGORIES
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, options)
        spinner.setSelection(filterCategory?.let { options.indexOf(it).coerceAtLeast(0) } ?: 0)
        filterMin?.let { etMin.setText(String.format(Locale.US, "%.0f", it)) }
        filterMax?.let { etMax.setText(String.format(Locale.US, "%.0f", it)) }

        AlertDialog.Builder(this)
            .setTitle("Filter transactions")
            .setView(view)
            .setPositiveButton("Apply") { _, _ ->
                val picked = spinner.selectedItemPosition
                filterCategory = if (picked <= 0) null else options[picked]
                filterMin = etMin.text.toString().trim().toDoubleOrNull()
                filterMax = etMax.text.toString().trim().toDoubleOrNull()
                refreshDashboard()
            }
            .setNeutralButton("Clear") { _, _ ->
                filterCategory = null
                filterMin = null
                filterMax = null
                refreshDashboard()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun attachSwipeToDelete(recyclerView: RecyclerView) {
        val background = Paint().apply {
            color = ContextCompat.getColor(this@MainActivity, R.color.claude_orange_soft)
        }
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(this@MainActivity, R.color.debit_coral)
            textSize = 14f * resources.displayMetrics.scaledDensity
            isFakeBoldText = true
        }
        val callback = object : ItemTouchHelper.SimpleCallback(
            0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
        ) {
            override fun onMove(
                rv: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean = false

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val tx = transactionAdapter.itemAt(viewHolder.bindingAdapterPosition)
                if (tx == null) {
                    refreshDashboard()
                } else {
                    deleteWithUndo(tx)
                }
            }

            override fun onChildDraw(
                c: Canvas,
                rv: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean
            ) {
                val item = viewHolder.itemView
                if (dX != 0f) {
                    val left = if (dX > 0) item.left.toFloat() else item.right + dX
                    val right = if (dX > 0) item.left + dX else item.right.toFloat()
                    c.drawRect(left, item.top.toFloat(), right, item.bottom - 8f * resources.displayMetrics.density, background)
                    val text = "Delete"
                    val textWidth = label.measureText(text)
                    val y = item.top + (item.height - 8f * resources.displayMetrics.density) / 2f + label.textSize / 3f
                    val x = if (dX > 0) item.left + 24f * resources.displayMetrics.density
                    else item.right - 24f * resources.displayMetrics.density - textWidth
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
        Snackbar.make(
            findViewById(android.R.id.content),
            "Deleted ${tx.merchant} (${currencyFormat.format(tx.amount)})",
            Snackbar.LENGTH_LONG
        ).setAction("Undo") {
            db.restore(tx)
            refreshDashboard()
        }.setActionTextColor(ContextCompat.getColor(this, R.color.claude_orange)).show()
    }

    private fun showMoreMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, MENU_EXPORT_CSV, 0, "Export CSV")
        popup.menu.add(0, MENU_DAILY_ALERT, 1, "Daily spent-today alert").apply {
            isCheckable = true
            isChecked = DailySpendNotifier.isEnabled(this@MainActivity)
        }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_EXPORT_CSV -> {
                    exportCsv()
                    true
                }
                MENU_DAILY_ALERT -> {
                    toggleDailyAlert()
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun toggleDailyAlert() {
        if (DailySpendNotifier.isEnabled(this)) {
            DailySpendNotifier.setEnabled(this, false)
            Toast.makeText(this, "Daily alert turned off.", Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            enableDailyAlert()
        }
    }

    private fun enableDailyAlert() {
        DailySpendNotifier.setEnabled(this, true)
        Toast.makeText(
            this,
            "You'll get a spent-today note around 9 pm each day.",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun exportCsv() {
        val all = db.getTransactionsSince(0L)
        if (all.isEmpty()) {
            Toast.makeText(this, "Nothing to export yet.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(CsvExporter.buildShareIntent(this, all))
        } catch (e: Exception) {
            Toast.makeText(this, "Couldn't create the CSV file.", Toast.LENGTH_LONG).show()
        }
    }

    private fun showBudgetCategoryPicker() {
        val categories = TransactionParser.ALL_CATEGORIES
            .filter { it != "Income & Refunds" }
            .toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Budget for which category?")
            .setItems(categories) { _, index -> showBudgetAmountDialog(categories[index]) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showBudgetAmountDialog(category: String) {
        val current = db.getBudgets()[category]
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            hint = "Monthly limit in ₹"
            if (current != null) setText(String.format(Locale.US, "%.0f", current))
        }
        val padding = (20 * resources.displayMetrics.density).roundToInt()
        val container = android.widget.FrameLayout(this).apply {
            setPadding(padding, padding / 2, padding, 0)
            addView(input)
        }
        val builder = AlertDialog.Builder(this)
            .setTitle("Monthly budget: $category")
            .setMessage("You'll see a warning at 80% and when you go over.")
            .setView(container)
            .setPositiveButton("Save") { _, _ ->
                val amount = input.text.toString().trim().toDoubleOrNull()
                if (amount != null && amount > 0.0) {
                    db.setBudget(category, amount)
                    refreshDashboard()
                } else {
                    Toast.makeText(this, "Enter an amount above zero.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
        if (current != null) {
            builder.setNeutralButton("Remove") { _, _ ->
                db.setBudget(category, 0.0)
                refreshDashboard()
            }
        }
        builder.show()
    }

    private fun showTransactionOptions(tx: Transaction) {
        val categories = TransactionParser.ALL_CATEGORIES.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("${tx.merchant} (${currencyFormat.format(tx.amount)})")
            .setItems(arrayOf("Change Category", "View Raw Message", "Delete Transaction")) { _, which ->
                when (which) {
                    0 -> {
                        AlertDialog.Builder(this)
                            .setTitle("Select Category")
                            .setItems(categories) { _, catIdx ->
                                val newCategory = categories[catIdx]
                                db.updateCategory(tx.id, newCategory)
                                if (tx.type == "DEBIT") {
                                    db.saveMerchantRule(tx.merchant, newCategory)
                                    Toast.makeText(
                                        this,
                                        "Later payments to ${tx.merchant} will go under $newCategory.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                                refreshDashboard()
                            }
                            .show()
                    }
                    1 -> {
                        AlertDialog.Builder(this)
                            .setTitle("Original Alert")
                            .setMessage(tx.rawBody)
                            .setPositiveButton("OK", null)
                            .show()
                    }
                    2 -> deleteWithUndo(tx)
                }
            }
            .show()
    }

    /** Spending for the current month and the five before it, oldest first. */
    private fun lastSixMonths(): List<Pair<String, Double>> {
        val monthLabel = java.text.SimpleDateFormat("MMM", Locale.UK)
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

    companion object {
        private const val MENU_EXPORT_CSV = 1
        private const val MENU_DAILY_ALERT = 2
    }
}
