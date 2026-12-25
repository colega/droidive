package dev.droidive.testapps.messenger

import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity

/**
 * Synthetic messenger fixture with duplicate contact names, searchable contacts, drafts, send,
 * pending, and failure outcomes. It contains only synthetic data and never imports DroiDive.
 */
class MessengerActivity : ComponentActivity() {
    private lateinit var root: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
        }
        setContentView(root)
        showContacts()
    }

    private fun showContacts() {
        root.removeAllViews()
        root.addView(TextView(this).apply {
            text = "Contacts"
            textSize = 24f
        })
        val search = EditText(this).apply {
            hint = "Search contacts"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        root.addView(search)
        val filter = Button(this).apply { text = "Search" }
        root.addView(filter)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        val contactNames = listOf("Morgan Example" to "Family", "Morgan Example" to "Work", "Taylor Fixture" to "Friend")
        fun render(names: List<Pair<String, String>>) {
            list.removeAllViews()
            names.filter { search.text.isEmpty() || it.first.contains(search.text, ignoreCase = true) }.forEach { (name, label) ->
                list.addView(Button(this).apply {
                    text = name
                    contentDescription = "$name, $label"
                    setOnClickListener { openConversation(name, label) }
                })
            }
        }
        render(contactNames)
        filter.setOnClickListener { render(contactNames) }
    }

    private fun openConversation(recipient: String, label: String) {
        root.removeAllViews()
        root.addView(TextView(this).apply {
            text = recipient
            textSize = 22f
        })
        root.addView(TextView(this).apply { text = "Label: $label" })
        val messageField = EditText(this).apply {
            hint = "Message"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        root.addView(messageField)
        val statusView = TextView(this).apply { text = "" }
        root.addView(statusView)
        val messages = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(messages)
        val send = Button(this).apply { text = "Send"; isEnabled = false }
        messageField.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) {
                send.isEnabled = !s.isNullOrBlank()
            }
        })
        send.setOnClickListener {
            val text = messageField.text.toString()
            if (text.isBlank()) return@setOnClickListener
            FixtureState.sendMode = when (FixtureState.sendMode) {
                "pending" -> "success"
                else -> FixtureState.sendMode
            }
            when (FixtureState.sendMode) {
                "pending" -> {
                    messages.addView(TextView(this).apply { this.text = text; contentDescription = "Outgoing $text" })
                    statusView.text = "Sending"
                    FixtureState.sendCount += 1
                    messageField.setText("")
                }
                "failure" -> {
                    statusView.text = "Failed to send"
                    FixtureState.sendMode = "success"
                }
                else -> {
                    messages.addView(TextView(this).apply { this.text = text; contentDescription = "Outgoing $text" })
                    messages.addView(TextView(this).apply { this.text = "Sent"; contentDescription = "Delivery status Sent" })
                    FixtureState.sendCount += 1
                    messageField.setText("")
                }
            }
        }
        root.addView(send)
        root.addView(Button(this).apply {
            text = "Back"
            setOnClickListener { showContacts() }
        })
    }
}

object FixtureState {
    var sendCount: Int = 0
    var sendMode: String = "success"
}
