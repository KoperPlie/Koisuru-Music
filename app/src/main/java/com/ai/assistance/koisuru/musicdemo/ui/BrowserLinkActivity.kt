package com.ai.assistance.koisuru.musicdemo.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle

/** Routes QQ Music callbacks and renders regular web links inside the app browser surface. */
class BrowserLinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val address = intent.data
        if (address == null || !isWebAddress(address)) {
            finish()
            return
        }

        if (address.host.equals("ssl.ptlogin2.qq.com", ignoreCase = true) && address.path == "/jump") {
            QqOAuthActivity.createPtloginContinuationIntent(this, address)?.let(::startActivity)
            finish()
            return
        }

        if (address.host.equals("y.qq.com", ignoreCase = true) &&
            address.path == "/portal/wx_redirect.html") {
            startActivity(
                Intent(this, QqOAuthActivity::class.java)
                    .setAction(Intent.ACTION_VIEW)
                    .setData(address)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
            )
            finish()
            return
        }

        finish()
    }

    private fun isWebAddress(address: Uri): Boolean =
        address.scheme.equals("http", ignoreCase = true) ||
            address.scheme.equals("https", ignoreCase = true)

}
