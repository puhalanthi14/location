package com.puhalanthi.locateguard.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import com.puhalanthi.locateguard.data.ApiClient
import com.puhalanthi.locateguard.data.PrefsManager
import com.puhalanthi.locateguard.databinding.ActivityLoginBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding
    private lateinit var prefs: PrefsManager
    private lateinit var api: ApiClient
    private val uiJob = Job()
    private val scope = CoroutineScope(Dispatchers.Main + uiJob)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = PrefsManager(this)
        if (prefs.isLoggedIn) {
            goToMain()
            return
        }

        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        api = ApiClient(prefs)

        if (prefs.serverUrl.isNotBlank()) {
            binding.etServerUrl.setText(prefs.serverUrl)
        }
        if (prefs.adminUsername.isNotBlank()) {
            binding.etUsername.setText(prefs.adminUsername)
        }

        binding.btnLogin.setOnClickListener { performOnlineLogin() }
        binding.btnOfflineLogin.setOnClickListener { performOfflineLogin() }
    }

    private fun performOnlineLogin() {
        val rawUrl = binding.etServerUrl.text.toString().trim()
        val url = PrefsManager.normalizeServerUrl(rawUrl)
        val user = binding.etUsername.text.toString().trim()
        val pass = binding.etPassword.text.toString()

        if (url.isBlank() || user.isBlank() || pass.isBlank()) {
            showError("Enter your Server URL, Admin Username, and Password")
            return
        }

        binding.etServerUrl.setText(url)
        setLoading(true)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                api.login(url, user, pass)
            }
            setLoading(false)
            result.onSuccess { res ->
                prefs.serverUrl = url
                prefs.authToken = res.token
                prefs.adminUsername = res.username
                if (res.smsPin.isNotBlank()) {
                    prefs.smsPin = res.smsPin
                }
                prefs.saveVerifiedAdminCredentials(user, pass)
                prefs.isOfflineMode = false
                prefs.isLoggedIn = true
                goToMain()
            }.onFailure { err ->
                showError("Server login failed: ${err.message}")
            }
        }
    }

    private fun performOfflineLogin() {
        if (prefs.hasSavedLocalCredentials()) {
            val user = binding.etUsername.text.toString().trim()
            val pass = binding.etPassword.text.toString()
            if (!prefs.verifyOfflineAdmin(user, pass)) {
                showError("Enter the same Admin username & password used with your server")
                return
            }
        }

        prefs.isOfflineMode = true
        prefs.isLoggedIn = true
        goToMain()
    }

    private fun setLoading(loading: Boolean) {
        binding.btnLogin.isEnabled = !loading
        binding.btnOfflineLogin.isEnabled = !loading
        binding.tvLoginStatus.visibility = View.GONE
    }

    private fun showError(msg: String) {
        binding.tvLoginStatus.text = msg
        binding.tvLoginStatus.visibility = View.VISIBLE
    }

    private fun goToMain() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    override fun onDestroy() {
        uiJob.cancel()
        super.onDestroy()
    }
}
