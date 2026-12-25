package dev.droidive.testapps.acceptance

import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity

/**
 * Previously unseen synthetic interface with deliberately different terminology and navigation.
 * Fixture only: DroiDive production code receives no selectors or prompts for this application.
 */
class AcceptanceActivity : ComponentActivity() {
    private lateinit var root: LinearLayout
    private var menuOpen = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 28, 28, 28)
        }
        setContentView(root)
        showHome()
    }

    private fun showHome() {
        root.removeAllViews()
        root.addView(TextView(this).apply { text = "Postbox fixture"; textSize = 24f })
        root.addView(Button(this).apply {
            text = "Open menu"
            setOnClickListener {
                menuOpen = !menuOpen
                showHome()
            }
        })
        if (menuOpen) {
            root.addView(EditText(this).apply { hint = "Find recipient" })
            root.addView(Button(this).apply {
                text = "Show matching people"
                setOnClickListener { showPeople() }
            })
        } else {
            root.addView(TextView(this).apply { text = "Choose a conversation from the menu." })
        }
    }

    private fun showPeople() {
        root.removeAllViews()
        root.addView(TextView(this).apply { text = "Matching people"; textSize = 22f })
        listOf("Morgan Example", "Taylor Fixture").forEach { person ->
            root.addView(Button(this).apply {
                text = person
                contentDescription = "Choose $person"
                setOnClickListener { compose(person) }
            })
        }
        root.addView(Button(this).apply {
            text = "Return"
            setOnClickListener { showHome() }
        })
    }

    private fun compose(recipient: String) {
        root.removeAllViews()
        root.addView(TextView(this).apply {
            text = recipient
            textSize = 22f
        })
        val field = EditText(this).apply { hint = "Compose note" }
        root.addView(field)
        val status = TextView(this).apply { text = "" }
        root.addView(status)
        root.addView(Button(this).apply {
            text = "Share with recipient"
            setOnClickListener {
                val content = field.text.toString().trim()
                if (content.isNotEmpty()) {
                    status.text = content
                    root.addView(TextView(this@AcceptanceActivity).apply {
                        text = content
                        contentDescription = "Shared note $content"
                    })
                    root.addView(TextView(this@AcceptanceActivity).apply {
                        text = "Delivered"
                        contentDescription = "Delivery status Delivered"
                    })
                    field.setText("")
                }
            }
        })
        root.addView(Button(this).apply {
            text = "Back to menu"
            setOnClickListener { showHome() }
        })
    }
}
