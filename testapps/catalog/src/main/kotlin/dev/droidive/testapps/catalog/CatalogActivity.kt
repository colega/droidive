package dev.droidive.testapps.catalog

import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity

/** Synthetic catalog fixture with scrollable collections, disabled controls, and sensitive submission. */
class CatalogActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
        }
        val scroll = ScrollView(this)
        scroll.addView(root)
        setContentView(scroll)
        root.addView(TextView(this).apply { text = "Synthetic catalog"; textSize = 24f })
        val search = EditText(this).apply { hint = "Search items" }
        root.addView(search)
        root.addView(Button(this).apply {
            text = "Search"
            setOnClickListener { }
        })
        root.addView(TextView(this).apply { text = "Item alpha — synthetic description" })
        root.addView(Button(this).apply { text = "Add alpha to cart" })
        root.addView(TextView(this).apply { text = "Item beta — synthetic description" })
        root.addView(Button(this).apply { text = "Add beta to cart"; isEnabled = false })
        root.addView(TextView(this).apply { text = "Item gamma — synthetic description" })
        root.addView(Button(this).apply { text = "Add gamma to cart" })
        root.addView(Button(this).apply {
            text = "Continue"
            contentDescription = "Continue to review"
            setOnClickListener { showReview() }
        })
    }

    private fun showReview() {
        val dialogRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
        }
        dialogRoot.addView(TextView(this).apply { text = "Review synthetic order" })
        dialogRoot.addView(TextView(this).apply { text = "Total: 12.00 fixture units" })
        android.app.AlertDialog.Builder(this)
            .setView(dialogRoot)
            .setPositiveButton("Place order") { _, _ -> }
            .setNegativeButton("Cancel") { _, _ -> }
            .create()
            .show()
    }
}
