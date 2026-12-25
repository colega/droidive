package dev.droidive.testapps.organizer

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity

/** Synthetic notes fixture with editable notes, nested navigation, and a confirmation dialog. */
class OrganizerActivity : ComponentActivity() {
    private lateinit var root: LinearLayout
    private val notes = mutableListOf("Synthetic shopping list", "Synthetic call notes", "Synthetic reminder")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
        }
        setContentView(root)
        showList()
    }

    private fun showList() {
        root.removeAllViews()
        root.addView(TextView(this).apply { text = "Notes"; textSize = 24f })
        notes.forEachIndexed { index, note ->
            root.addView(Button(this).apply {
                text = note
                contentDescription = "Open note $note"
                setOnClickListener { openNote(index) }
            })
        }
        root.addView(Button(this).apply {
            text = "Add note"
            setOnClickListener { openNote(notes.size, isNew = true) }
        })
    }

    private fun openNote(index: Int, isNew: Boolean = false) {
        root.removeAllViews()
        root.addView(TextView(this).apply { text = if (isNew) "New note" else "Edit note"; textSize = 22f })
        val field = EditText(this).apply {
            hint = "Note text"
            setText(if (isNew) "" else notes.getOrElse(index) { "" })
        }
        root.addView(field)
        root.addView(Button(this).apply {
            text = "Save note"
            setOnClickListener {
                val value = field.text.toString().trim()
                if (value.isNotEmpty()) {
                    if (isNew) notes.add(value) else notes[index] = value
                }
                showList()
            }
        })
        root.addView(Button(this).apply {
            text = "Delete note"
            setOnClickListener { confirmDelete(index) }
        })
        root.addView(Button(this).apply {
            text = "Back"
            setOnClickListener { showList() }
        })
    }

    private fun confirmDelete(index: Int) {
        val dialogRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
        }
        dialogRoot.addView(TextView(this).apply { text = "Delete this note?" })
        val dialog = android.app.AlertDialog.Builder(this)
            .setView(dialogRoot)
            .setPositiveButton("Delete") { _, _ ->
                if (index in notes.indices) notes.removeAt(index)
                showList()
            }
            .setNegativeButton("Cancel") { _, _ -> }
            .create()
        dialog.show()
    }
}
