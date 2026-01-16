package com.example.momoguard

import android.os.Bundle
import android.provider.ContactsContract
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class CallPopupActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_call_popup)

        val phoneNumber = intent.getStringExtra("phone_number") ?: "Unknown"
        val mode = intent.getStringExtra("mode") ?: "real"

        val tvTitle = findViewById<TextView>(R.id.tvTitle)
        val tvNumber = findViewById<TextView>(R.id.tvNumber)
        val btnActivate = findViewById<Button>(R.id.btnActivate)
        val btnIgnore = findViewById<Button>(R.id.btnIgnore)

        tvNumber.text = phoneNumber

        val isKnown = when (mode) {
            "demo_known" -> true
            "demo_unknown" -> false
            else -> isNumberInContacts(phoneNumber)
        }

        if (!isKnown) {
            // Unknown number
            tvTitle.text = "Unknown caller detected"
            btnActivate.text = "Activating MoMoGuard..."
            btnIgnore.text = "Close"
        } else {
            // Known contact
            tvTitle.text = "Known contact"
            btnActivate.text = "Activate MoMoGuard"
            btnIgnore.text = "Skip for this call"
        }

        btnActivate.setOnClickListener {
            // TODO: real fraud checks later
            finish()
        }

        btnIgnore.setOnClickListener {
            finish()
        }
    }

    private fun isNumberInContacts(number: String): Boolean {
        if (number.isBlank()) return false

        val uri = android.net.Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            android.net.Uri.encode(number)
        )

        val projection = arrayOf(ContactsContract.PhoneLookup._ID)

        contentResolver.query(uri, projection, null, null, null).use { cursor ->
            if (cursor != null && cursor.moveToFirst()) {
                return true
            }
        }
        return false
    }
}
