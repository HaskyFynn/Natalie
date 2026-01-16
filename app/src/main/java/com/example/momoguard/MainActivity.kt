package com.example.momoguard

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private val PERMISSION_REQUEST_CODE = 1001

    private val permissions = arrayOf(
        Manifest.permission.READ_PHONE_STATE,
        Manifest.permission.READ_CONTACTS
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val tvStatus = findViewById<TextView>(R.id.tvStatus)
        val etNumber = findViewById<EditText>(R.id.etDemoNumber)
        val btnDemoUnknown = findViewById<Button>(R.id.btnDemoUnknown)
        val btnDemoKnown = findViewById<Button>(R.id.btnDemoKnown)

        tvStatus.text =
            "MoMoGuard: open this app once, grant permissions, then you can test real calls or demos."

        checkAndRequestPermissions()

        // Demo: simulate unknown caller
        btnDemoUnknown.setOnClickListener {
            val number = etNumber.text.toString().ifBlank { "0550000000" }
            openPopup(number, mode = "demo_unknown")
        }

        // Demo: simulate known caller
        btnDemoKnown.setOnClickListener {
            val number = etNumber.text.toString().ifBlank { "0551111111" }
            openPopup(number, mode = "demo_known")
        }
    }

    private fun openPopup(number: String, mode: String) {
        val intent = Intent(this, CallPopupActivity::class.java).apply {
            putExtra("phone_number", number)
            putExtra("mode", mode) // "demo_unknown" or "demo_known"
        }
        startActivity(intent)
    }

    private fun checkAndRequestPermissions() {
        val toRequest = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }.toTypedArray()

        if (toRequest.isNotEmpty()) {
            ActivityCompat.requestPermissions(
                this,
                toRequest,
                PERMISSION_REQUEST_CODE
            )
        } else {
            findViewById<TextView>(R.id.tvStatus).text =
                "MoMoGuard ready. Real calls + demo both use same popup."
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)

        if (requestCode == PERMISSION_REQUEST_CODE) {
            if (grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                findViewById<TextView>(R.id.tvStatus).text =
                    "MoMoGuard ready. Real calls + demo both use same popup."
            } else {
                Toast.makeText(
                    this,
                    "MoMoGuard needs phone and contacts permissions.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
}
