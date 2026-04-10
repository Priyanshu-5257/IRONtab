package com.irontab.browser.ui.dialog

import android.app.Dialog
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Window
import com.irontab.browser.databinding.DialogProxySettingsBinding

class ProxySettingsDialog(context: Context) : Dialog(context) {

    interface OnProxySettingsListener {
        fun onProxySettingsSaved(host: String, port: Int, username: String?, password: String?, enabled: Boolean)
    }

    private var listener: OnProxySettingsListener? = null
    private lateinit var binding: DialogProxySettingsBinding

    private var currentHost: String = ""
    private var currentPort: Int = 1080
    private var currentUsername: String = ""
    private var currentPassword: String = ""
    private var isEnabled: Boolean = false

    fun setListener(listener: OnProxySettingsListener) {
        this.listener = listener
    }

    fun setCurrentSettings(host: String, port: Int, username: String?, password: String?, enabled: Boolean) {
        currentHost = host
        currentPort = port
        currentUsername = username ?: ""
        currentPassword = password ?: ""
        isEnabled = enabled
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        binding = DialogProxySettingsBinding.inflate(LayoutInflater.from(context))
        setContentView(binding.root)

        binding.proxyHostInput.setText(currentHost)
        binding.proxyPortInput.setText(currentPort.toString())
        binding.proxyUsernameInput.setText(currentUsername)
        binding.proxyPasswordInput.setText(currentPassword)
        binding.proxyEnabledSwitch.isChecked = isEnabled

        binding.cancelButton.setOnClickListener {
            dismiss()
        }

        binding.saveButton.setOnClickListener {
            val host = binding.proxyHostInput.text.toString().trim()
            val port = binding.proxyPortInput.text.toString().toIntOrNull() ?: 1080
            val username = binding.proxyUsernameInput.text.toString().trim().ifEmpty { null }
            val password = binding.proxyPasswordInput.text.toString().ifEmpty { null }
            val enabled = binding.proxyEnabledSwitch.isChecked

            if (host.isNotEmpty()) {
                listener?.onProxySettingsSaved(host, port, username, password, enabled)
                dismiss()
            }
        }
    }
}